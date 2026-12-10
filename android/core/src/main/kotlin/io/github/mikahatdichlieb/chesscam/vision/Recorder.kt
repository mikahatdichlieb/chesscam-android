// Ported from @chesscam/recorder 0.4.2, src/recorder.ts (MIT, © 2026 ChessCam; see THIRD_PARTY_NOTICES.txt): what
// happens to each frame, without the browser's video, worker and timer handling. The board is always found by the
// model (no region given, no play mode), and the camera or video file is the app's.
package io.github.mikahatdichlieb.chesscam.vision

import io.github.mikahatdichlieb.chesscam.chess.Game
import io.github.mikahatdichlieb.chesscam.chess.START_FEN
import io.github.mikahatdichlieb.chesscam.chess.gameOf
import io.github.mikahatdichlieb.chesscam.chess.keptTimes
import io.github.mikahatdichlieb.chesscam.chess.makeBoard
import io.github.mikahatdichlieb.chesscam.chess.newGame
import io.github.mikahatdichlieb.chesscam.chess.updateTimes

// Detections per second, to spare the CPU and battery, as the web app
const val MAX_FPS = 4.0

// What one frame gave: the board fitted to the read that counts (null if none), the crop that read was of (null for
// the whole frame), whether its pieces went to the tracker, and whether the game changed
class FrameResult(val board: BoardFit?, val roi: Roi?, val used: Boolean, val changed: Boolean)

// Reads moves off a board, a frame at a time. Starts paused: call start(). Not thread-safe: the app calls it from one
// thread at a time.
class Recorder(start: String = START_FEN) {
    var game: Game = newGame(start)
        private set

    // Whether the game's last move is shown provisionally, so may still change
    var provisional = false
        private set
    var running = false
        private set

    private val autoCrop = AutoCrop()
    private var tracker = BeamTracker()

    // A clock that stops while detection is paused, in ms. The tracker runs on it, so a pause neither counts as time
    // for its settings nor uses up the time a move can still be corrected in, and moves are timed on it, from where it
    // was when detection last started on a game without moves.
    private var clock = 0.0
    private var lastTick: Double? = null
    private var recordStart = 0.0

    // When the next detection may start, in the frames' time
    private var nextRunTime = 0.0

    val historyCount: Int get() = tracker.historyCount

    // How long the last frame's board fits and tracker update took, in ns, for the debug overlay
    var fitNanos = 0L
        private set
    var trackNanos = 0L
        private set

    // Starts or resumes reading the board. A pause counts as no time at all, for move times or for corrections.
    fun start() {
        if (!running && game.lastMove.isEmpty()) recordStart = clock
        running = true
    }

    fun pause() {
        running = false
        lastTick = null
    }

    // Whether a frame at `now` (ms, any clock that runs while frames come) is due to be read, at most MAX_FPS a second
    fun due(now: Double): Boolean = running && now >= nextRunTime

    // Reads one frame of an image `width` x `height` at time `now` in ms. `read` runs the model on the frame cropped to
    // a region of it, or the whole frame for null; it may be called twice, the second time in a crop proposed from
    // the first read.
    fun frame(now: Double, width: Int, height: Int, read: (Roi?) -> ModelOutputs): FrameResult {
        clock += now - (lastTick ?: now)
        lastTick = now
        // Steps by the interval, so frames do not round the rate down, but catches up by at most half an interval
        // after a slow frame
        val interval = 1000 / MAX_FPS
        nextRunTime = maxOf(nextRunTime + interval, now + interval / 2)

        fitNanos = 0L
        trackNanos = 0L
        val fit = { outputs: ModelOutputs, rect: Roi ->
            val start = System.nanoTime()
            fitBoard(outputs.positions, rect).also { fitNanos += System.nanoTime() - start }
        }
        var roi = autoCrop.roi
        var outputs = read(roi)
        var board = fit(outputs, roi ?: Roi(0.0, 0.0, width.toDouble(), height.toDouble()))
        // While looking for the board, a rough fit of the whole frame proposes a crop to read the frame again in, whose
        // fit decides (see AutoCrop.propose)
        autoCrop.propose(board, width, height)?.let { proposed ->
            roi = proposed
            outputs = read(proposed)
            board = fit(outputs, proposed)
        }
        val update = toUpdate(outputs.probs)
        // A NaN would stay in the tracker for good, and no move scores above 0 against it
        if (!update.all { it.isFinite() }) return FrameResult(board, roi, used = false, changed = false)
        // Only reads of the board's crop with a good fit are used (see AutoCrop.update)
        if (!autoCrop.update(board, width, height, clock)) return FrameResult(board, roi, used = false, changed = false)

        val trackStart = System.nanoTime()
        val shown = tracker.update(update, clock, TrackedGame(game.start, game.moves))
        trackNanos = System.nanoTime() - trackStart
        if (shown == null) return FrameResult(board, roi, used = true, changed = false)
        // A corrected move is timed from when it was played, which may be a few seconds back
        val ago = shown.times.map { time -> time?.let { clock - it } }
        game = gameOf(shown.board, updateTimes(game, shown.board.moves, clock - recordStart, ago))
        provisional = shown.provisional
        return FrameResult(board, roi, used = true, changed = true)
    }

    // Looks for the board afresh, e.g. after the camera moved
    fun recalibrate() = autoCrop.reset()

    // Changes the game other than by the board (a takeback, a different promotion); the tracker starts again from it,
    // with its moves taken as final. The moves the game still has keep their times.
    fun setGame(moves: String) {
        val board = makeBoard(moves, game.start)
        game = gameOf(board, keptTimes(game, board.moves))
        provisional = false
    }

    // Takes back the last move
    fun undo() {
        val board = makeBoard(game.moves, game.start)
        board.undo()
        setGame(board.moves)
    }

    // Starts again from `game`, e.g. a saved game to carry on with; its moves are final, and new moves are timed on
    // from its last
    fun load(game: Game) {
        this.game = game
        provisional = false
        tracker = BeamTracker()
        recordStart = clock - (game.times.lastOrNull() ?: 0.0)
    }
}
