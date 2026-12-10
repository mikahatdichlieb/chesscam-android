package io.github.mikahatdichlieb.chesscam.ui

import android.app.Application
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.mikahatdichlieb.chesscam.camera.decodeVideo
import io.github.mikahatdichlieb.chesscam.chess.Game
import io.github.mikahatdichlieb.chesscam.chess.Role
import io.github.mikahatdichlieb.chesscam.chess.makeBoard
import io.github.mikahatdichlieb.chesscam.chess.makeUci
import io.github.mikahatdichlieb.chesscam.chess.newGame
import io.github.mikahatdichlieb.chesscam.chess.newLastMove
import io.github.mikahatdichlieb.chesscam.data.GameStore
import io.github.mikahatdichlieb.chesscam.vision.MODEL_SIZE
import io.github.mikahatdichlieb.chesscam.vision.FrameStats
import io.github.mikahatdichlieb.chesscam.vision.ModelOutputs
import io.github.mikahatdichlieb.chesscam.vision.PieceModel
import io.github.mikahatdichlieb.chesscam.vision.Point
import io.github.mikahatdichlieb.chesscam.vision.Recorder
import io.github.mikahatdichlieb.chesscam.vision.Roi
import io.github.mikahatdichlieb.chesscam.vision.YuvFrame
import io.github.mikahatdichlieb.chesscam.vision.sample
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors

private const val TAG = "ChessCam"
// Every STATS_WINDOW frames, a summary of how long reading them took: `adb logcat -s ChessCamStats`
private const val STATS_TAG = "ChessCamStats"

sealed interface Screen {
    data object Record : Screen
    data object Games : Screen
    data class GameDetail(val id: Long) : Screen
    data object Video : Screen
    data object About : Screen
}

sealed interface ModelState {
    data object Loading : ModelState
    data class Ready(val accelerator: String) : ModelState
    data class Failed(val message: String) : ModelState
}

data class RecordState(
    val game: Game = newGame(),
    val provisional: Boolean = false,
    val running: Boolean = false,
    // The board's corners (a8, h8, h1, a1) in the upright frame while it is read, and the frame's size
    val corners: List<Point>? = null,
    val frameWidth: Int = 0,
    val frameHeight: Int = 0,
    // Why the last frame or save failed, until one succeeds
    val error: String? = null,
)

data class VideoState(
    val running: Boolean = false,
    val progress: Float = 0f,
    val moves: String = "",
    val error: String? = null,
    val done: Boolean = false,
    // The game saved from the video, if it had moves
    val savedId: Long? = null,
)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    // Every model run, recorder frame and video frame happens on this one thread, in turn, so none needs a lock. The
    // camera's analyzer runs on it too.
    private val visionThread = Executors.newSingleThreadExecutor { Thread(it, "vision") }
    val visionExecutor: Executor get() = visionThread
    private val vision = visionThread.asCoroutineDispatcher()

    val store = GameStore(File(app.filesDir, "games"))

    var screen by mutableStateOf<Screen>(Screen.Record)

    private val modelState = MutableStateFlow<ModelState>(ModelState.Loading)
    val model: StateFlow<ModelState> = modelState
    private var pieceModel: PieceModel? = null
    private val pixels = ByteArray(MODEL_SIZE * MODEL_SIZE * 4)

    private val recorder = Recorder()
    // The saved game being recorded: when it started, in ms since the epoch. Null until its first move.
    private var gameId: Long? = null
    private val recordState = MutableStateFlow(RecordState())
    val record: StateFlow<RecordState> = recordState

    // The debug overlay: how long each step of reading a frame takes, shown over the camera while showStats is on
    private val frameStats = FrameStats(app.getSystemService(PowerManager::class.java))
    var showStats by mutableStateOf(false)
    private val statsState = MutableStateFlow<List<String>>(emptyList())
    val stats: StateFlow<List<String>> = statsState

    // The phone's own tones for a check and a mate, on the media volume: no sound files to ship. Null if the phone
    // can't make them.
    private val tones = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 80) }.getOrNull()

    private val videoState = MutableStateFlow(VideoState())
    val video: StateFlow<VideoState> = videoState
    private var videoJob: Job? = null

    init {
        viewModelScope.launch(vision) {
            modelState.value = try {
                val model = PieceModel.load(app)
                pieceModel = model
                ModelState.Ready(model.accelerator)
            } catch (error: Exception) {
                Log.e(TAG, "Unable to load the model", error)
                ModelState.Failed(error.message ?: error.toString())
            }
        }
    }

    // CameraX calls it on the vision thread with each camera frame; at most MAX_FPS a second are read
    val analyzer = ImageAnalysis.Analyzer { image ->
        image.use {
            val model = pieceModel ?: return@use
            val now = SystemClock.elapsedRealtimeNanos() / 1e6
            if (!recorder.due(now)) return@use
            try {
                val frame = YuvFrame.of(image)
                val before = recorder.game.moves
                val result = timed(recorder, model, now) {
                    recorder.frame(now, frame.width, frame.height) { roi -> read(model, frame, roi) }
                }
                val saved = if (result.changed) save() else null
                publish(if (result.used) result.board?.corners else null, frame.width, frame.height, saved)
                if (result.changed) announce(before)
            } catch (error: Exception) {
                // As the web app, a failed frame is reported and the next one read
                Log.e(TAG, "Unable to read a frame", error)
                publish(null, error = error.message ?: error.toString())
            }
        }
    }

    private fun read(model: PieceModel, frame: YuvFrame, roi: Roi?): ModelOutputs {
        val start = System.nanoTime()
        sample(frame, roi, pixels)
        val sampled = System.nanoTime()
        return model.run(pixels).also {
            frameStats.sampleNanos += sampled - start
            frameStats.modelNanos += System.nanoTime() - sampled
            frameStats.frameReads += 1
        }
    }

    // Reads a frame with `recorder` and times it: shown on the debug overlay while it is on, and logged every
    // STATS_WINDOW frames. `now` is the phone's clock in ms, so a video's frames are timed as they are read.
    private fun <T> timed(recorder: Recorder, model: PieceModel, now: Double, read: () -> T): T {
        val start = System.nanoTime()
        return read().also {
            val due = frameStats.add(now, recorder.fitNanos, recorder.trackNanos, System.nanoTime() - start)
            if (!due && !showStats) return@also
            val lines = frameStats.summary(model.accelerator, recorder.historyCount)
            if (showStats) statsState.value = lines
            if (due) Log.i(STATS_TAG, lines.joinToString(" | "))
        }
    }

    // Sounds a check or mate the board has just shown, and ends the game at a mate, as nothing is left to record. The
    // tracker plays a mate for good at once (nothing can confirm it), so it is never provisional.
    private fun announce(before: String) {
        val move = newLastMove(before, recorder.game.moves) ?: return
        if (move.endsWith('#')) {
            tones?.startTone(ToneGenerator.TONE_CDMA_CONFIRM, 600)
            finish()
        } else if (move.endsWith('+')) {
            tones?.startTone(ToneGenerator.TONE_PROP_PROMPT, 200)
        }
    }

    // Shows the recorder's state. On the vision thread.
    private fun publish(
        corners: List<Point>? = recordState.value.corners,
        width: Int = recordState.value.frameWidth,
        height: Int = recordState.value.frameHeight,
        error: String? = null,
    ) {
        recordState.value = RecordState(recorder.game, recorder.provisional, recorder.running, corners, width, height, error)
    }

    // Saves the game being recorded, once it has a move, and returns why it couldn't, if it couldn't. On the vision
    // thread.
    private fun save(): String? {
        val game = recorder.game
        val id = gameId ?: if (game.moves.isEmpty()) return null else System.currentTimeMillis().also { gameId = it }
        return try {
            store.save(id, game)
            null
        } catch (error: Exception) {
            Log.e(TAG, "Unable to save the game", error)
            error.message ?: error.toString()
        }
    }

    // Runs an action on the recorder, on the vision thread, then shows the result
    private fun onVision(action: () -> Unit) = viewModelScope.launch(vision) {
        action()
        publish()
    }

    fun start() = onVision { recorder.start() }

    fun pause() = onVision { recorder.pause() }

    fun undo() = onVision {
        recorder.undo()
        publish(error = save())
    }

    fun findBoard() = onVision {
        recorder.recalibrate()
        publish(corners = null)
    }

    // Replaces the last move, a promotion, with the same move promoting to `role`
    fun promote(role: Role) = onVision {
        val board = makeBoard(recorder.game.moves, recorder.game.start)
        val last = board.history.lastOrNull()?.move ?: return@onVision
        board.undo()
        board.playUci(makeUci(last.copy(promotion = role))) ?: return@onVision
        recorder.setGame(board.moves)
        publish(error = save())
    }

    // Ends the game being recorded and opens it; the recorder starts a new game
    fun finish() {
        viewModelScope.launch {
            val id = withContext(vision) {
                recorder.pause()
                val error = save()
                val id = gameId
                if (error == null) {
                    recorder.load(newGame())
                    gameId = null
                }
                publish(corners = null, error = error)
                if (error == null) id else null
            }
            if (id != null) screen = Screen.GameDetail(id)
        }
    }

    // Carries on recording a saved game
    fun continueGame(id: Long) {
        viewModelScope.launch {
            val loaded = withContext(vision) {
                val saved = store.load(id) ?: return@withContext false
                recorder.pause()
                recorder.load(saved.game)
                gameId = id
                publish(corners = null)
                true
            }
            if (loaded) screen = Screen.Record
        }
    }

    fun delete(id: Long) {
        viewModelScope.launch {
            withContext(vision) {
                store.delete(id)
                if (gameId == id) {
                    recorder.pause()
                    recorder.load(newGame())
                    gameId = null
                    publish(corners = null)
                }
            }
            screen = Screen.Games
        }
    }

    // Reads the moves off a video file, then saves them as a game
    fun readVideo(uri: Uri) {
        videoJob?.cancel()
        videoJob = viewModelScope.launch(vision) {
            val model = pieceModel ?: return@launch
            val videoRecorder = Recorder().apply { start() }
            videoState.value = VideoState(running = true)
            try {
                decodeVideo(getApplication(), uri, active = { isActive }, due = videoRecorder::due) { frame, time, duration ->
                    timed(videoRecorder, model, SystemClock.elapsedRealtimeNanos() / 1e6) {
                        videoRecorder.frame(time, frame.width, frame.height) { roi -> read(model, frame, roi) }
                    }
                    val progress = (time / duration).toFloat().takeIf { it.isFinite() } ?: 0f
                    videoState.value = VideoState(running = true, progress = progress, moves = videoRecorder.game.moves)
                }
                ensureActive()
                val game = videoRecorder.game
                val id = if (game.moves.isEmpty()) null else System.currentTimeMillis().also { store.save(it, game) }
                videoState.value = VideoState(moves = game.moves, done = true, savedId = id)
            } catch (error: CancellationException) {
                videoState.value = VideoState()
                throw error
            } catch (error: Exception) {
                Log.e(TAG, "Unable to read the video", error)
                videoState.value = VideoState(error = error.message ?: error.toString())
            }
        }
    }

    fun cancelVideo() {
        videoJob?.cancel()
    }

    override fun onCleared() {
        tones?.release()
        visionThread.execute { pieceModel?.close() }
        visionThread.shutdown()
    }
}
