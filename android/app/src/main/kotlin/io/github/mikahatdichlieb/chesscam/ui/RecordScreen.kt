package io.github.mikahatdichlieb.chesscam.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.mikahatdichlieb.chesscam.R
import io.github.mikahatdichlieb.chesscam.camera.CameraPreview
import io.github.mikahatdichlieb.chesscam.chess.Role
import kotlin.math.min

private val PROMOTIONS = listOf(Role.QUEEN to "♕", Role.ROOK to "♖", Role.BISHOP to "♗", Role.KNIGHT to "♘")
private val CORNER_NAMES = listOf("a8", "h8", "h1", "a1")

@Composable
fun RecordScreen(vm: AppViewModel) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED)
    }
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    val state by vm.record.collectAsState()
    val model by vm.model.collectAsState()
    // The camera stops when the app goes to the background or another screen opens, so recording pauses too, rather
    // than counting the time away as time the board showed no move
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.pause() }
    DisposableEffect(Unit) { onDispose { vm.pause() } }

    Column(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black), contentAlignment = Alignment.Center) {
            if (granted) {
                CameraPreview(vm.analyzer, vm.visionExecutor, Modifier.fillMaxSize())
                BoardOverlay(state, Modifier.fillMaxSize())
                if (vm.showStats) StatsOverlay(vm, Modifier.align(Alignment.TopStart))
            } else {
                Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.camera_needed), color = Color.White)
                    Button({ askCamera.launch(Manifest.permission.CAMERA) }, Modifier.padding(top = 16.dp)) {
                        Text(stringResource(R.string.camera_allow))
                    }
                }
            }
        }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(
                state.error ?: when (val m = model) {
                    ModelState.Loading -> stringResource(R.string.model_loading)
                    is ModelState.Failed -> stringResource(R.string.model_failed, m.message)
                    is ModelState.Ready -> when {
                        !state.running -> stringResource(R.string.status_paused)
                        state.corners == null -> stringResource(R.string.status_looking)
                        else -> stringResource(R.string.status_reading, m.accelerator)
                    }
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (state.error != null || model is ModelState.Failed) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MoveList(state)
            val lastSan = state.game.moves.substringAfterLast(' ')
            if (!state.provisional && '=' in lastSan) PromotionChooser(lastSan, vm::promote)
            val hasMoves = state.game.moves.isNotEmpty()
            val small = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.running) {
                    Button(vm::pause, Modifier.weight(1f), contentPadding = small) { Text(stringResource(R.string.pause)) }
                } else {
                    Button(vm::start, Modifier.weight(1f), enabled = granted && model is ModelState.Ready,
                        contentPadding = small) { Text(stringResource(R.string.start)) }
                }
                OutlinedButton(vm::undo, Modifier.weight(1f), enabled = hasMoves, contentPadding = small) {
                    Text(stringResource(R.string.undo))
                }
                OutlinedButton(vm::findBoard, Modifier.weight(1f), contentPadding = small) {
                    Text(stringResource(R.string.find_board))
                }
                Button(vm::finish, Modifier.weight(1f), enabled = hasMoves, contentPadding = small) {
                    Text(stringResource(R.string.finish))
                }
            }
        }
    }
}

// The moves so far, the provisional one greyed, scrolled to the latest
@Composable
private fun MoveList(state: RecordState) {
    val scroll = rememberScrollState()
    val moves = state.game.moves
    LaunchedEffect(moves) { scroll.animateScrollTo(scroll.maxValue) }
    val text = if (moves.isEmpty()) {
        buildAnnotatedString { append(stringResource(R.string.no_moves)) }
    } else {
        val split = if (state.provisional) moves.lastIndexOf(' ') + 1 else moves.length
        buildAnnotatedString {
            append(moves.substring(0, split))
            withStyle(SpanStyle(fontStyle = FontStyle.Italic, color = Color.Gray)) { append(moves.substring(split)) }
        }
    }
    Text(text, Modifier.fillMaxWidth().heightIn(max = 96.dp).verticalScroll(scroll).padding(vertical = 4.dp),
        style = MaterialTheme.typography.bodyLarge)
    if (state.provisional) {
        Text(stringResource(R.string.provisional), style = MaterialTheme.typography.bodySmall, color = Color.Gray)
    }
}

// How long each step of reading a frame takes (see FrameStats), switched on in About
@Composable
private fun StatsOverlay(vm: AppViewModel, modifier: Modifier) {
    val lines by vm.stats.collectAsState()
    Text(lines.joinToString("\n").ifEmpty { stringResource(R.string.stats_waiting) },
        modifier.background(Color.Black.copy(alpha = 0.6f)).padding(6.dp), color = Color.White,
        fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 12.sp)
}

// The piece the last move promoted to, which can be changed when the board was read wrong
@Composable
private fun PromotionChooser(lastSan: String, onChoose: (Role) -> Unit) {
    val current = lastSan.substringAfter('=').firstOrNull()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.promoted_to))
        for ((role, symbol) in PROMOTIONS) {
            FilterChip(selected = role.letter.firstOrNull() == current, onClick = { onChoose(role) },
                label = { Text(symbol, fontSize = 20.sp) })
        }
    }
}

// The board found, outlined over the preview with its corners named. The preview shows the whole frame letterboxed
// (as CameraPreview sets it), so a point in the frame maps to the view by one scale and offset.
@Composable
private fun BoardOverlay(state: RecordState, modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    val color = MaterialTheme.colorScheme.primary
    Canvas(modifier) {
        val corners = state.corners ?: return@Canvas
        if (state.frameWidth == 0 || state.frameHeight == 0) return@Canvas
        val scale = min(size.width / state.frameWidth, size.height / state.frameHeight)
        val left = (size.width - state.frameWidth * scale) / 2
        val top = (size.height - state.frameHeight * scale) / 2
        val points = corners.map { Offset(left + it.x.toFloat() * scale, top + it.y.toFloat() * scale) }
        val path = Path().apply {
            moveTo(points[0].x, points[0].y)
            for (point in points.drop(1)) lineTo(point.x, point.y)
            close()
        }
        drawPath(path, color, style = Stroke(width = 3.dp.toPx()))
        val label = TextStyle(color = Color.White, fontSize = 14.sp, background = color)
        points.forEachIndexed { i, point -> drawText(measurer, CORNER_NAMES[i], point, label) }
    }
}
