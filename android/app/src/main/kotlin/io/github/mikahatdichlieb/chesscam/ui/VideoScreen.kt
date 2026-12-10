package io.github.mikahatdichlieb.chesscam.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.mikahatdichlieb.chesscam.R

// Reads a game off a video file, as the web app's upload mode does
@Composable
fun VideoScreen(vm: AppViewModel) {
    val state by vm.video.collectAsState()
    val model by vm.model.collectAsState()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let(vm::readVideo)
    }
    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
        Text(stringResource(R.string.video_hint))
        if (state.running) {
            LinearProgressIndicator({ state.progress }, Modifier.fillMaxWidth().padding(top = 16.dp))
            Text(stringResource(R.string.video_progress, (state.progress * 100).toInt()), Modifier.padding(top = 8.dp))
            OutlinedButton(vm::cancelVideo, Modifier.padding(top = 8.dp)) { Text(stringResource(R.string.video_cancel)) }
        } else {
            Button({ pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) },
                Modifier.padding(top = 16.dp), enabled = model is ModelState.Ready) {
                Text(stringResource(R.string.video_choose))
            }
        }
        if (state.moves.isNotEmpty()) {
            Text(state.moves, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.bodyLarge)
        }
        state.error?.let {
            Text(stringResource(R.string.video_failed, it), Modifier.padding(top = 16.dp),
                color = MaterialTheme.colorScheme.error)
        }
        if (state.done) {
            val id = state.savedId
            if (id == null) {
                Text(stringResource(R.string.video_no_moves), Modifier.padding(top = 16.dp))
            } else {
                Button({ vm.screen = Screen.GameDetail(id) }, Modifier.padding(top = 16.dp)) {
                    Text(stringResource(R.string.video_open))
                }
            }
        }
    }
}
