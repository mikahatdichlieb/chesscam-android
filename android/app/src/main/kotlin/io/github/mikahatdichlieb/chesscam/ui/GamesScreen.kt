package io.github.mikahatdichlieb.chesscam.ui

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.mikahatdichlieb.chesscam.R
import io.github.mikahatdichlieb.chesscam.data.SavedGame
import io.github.mikahatdichlieb.chesscam.data.importToLichess
import java.util.Date

@Composable
fun GamesScreen(vm: AppViewModel) {
    val games by produceState<List<SavedGame>?>(null) { value = withContext(Dispatchers.IO) { vm.store.list() } }
    val list = games ?: return
    if (list.isEmpty()) {
        Text(stringResource(R.string.games_empty), Modifier.padding(16.dp))
        return
    }
    val context = LocalContext.current
    LazyColumn(Modifier.fillMaxSize()) {
        items(list, key = { it.id }) { game ->
            val result = game.tags["Result"] ?: "*"
            ListItem(
                headlineContent = {
                    Text("${DateFormat.getMediumDateFormat(context).format(Date(game.id))} " +
                        DateFormat.getTimeFormat(context).format(Date(game.id)))
                },
                supportingContent = {
                    Text(pluralStringResource(R.plurals.moves, game.moveCount, game.moveCount) +
                        if (result == "*") "" else " · $result")
                },
                modifier = Modifier.clickable { vm.screen = Screen.GameDetail(game.id) },
            )
            HorizontalDivider()
        }
    }
}

// One saved game: its PGN, and the ways to export it or carry on recording it
@Composable
fun GameScreen(vm: AppViewModel, id: Long) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pgn by produceState<String?>(null, id) {
        value = withContext(Dispatchers.IO) { runCatching { vm.store.pgn(id) }.getOrNull() }
    }
    var message by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    val savedText = stringResource(R.string.saved_file)
    val sendingText = stringResource(R.string.lichess_sending)
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-chess-pgn")) { uri ->
        val text = pgn ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            message = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } }
                    .fold({ savedText }, { it.message })
            }
        }
    }
    val text = pgn ?: return

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", vm.store.file(id))
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, text)
                    putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = ClipData.newRawUri(null, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(send, null))
            }) { Text(stringResource(R.string.share)) }
            OutlinedButton({ save.launch("chesscam-$id.pgn") }) { Text(stringResource(R.string.save_file)) }
            OutlinedButton({
                message = sendingText
                scope.launch {
                    val result = withContext(Dispatchers.IO) { runCatching { importToLichess(text) } }
                    result.onSuccess { url ->
                        message = null
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    }
                    result.onFailure { message = context.getString(R.string.lichess_failed, it.message) }
                }
            }) { Text(stringResource(R.string.open_lichess)) }
        }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ vm.continueGame(id) }) { Text(stringResource(R.string.continue_recording)) }
            TextButton({ confirmDelete = true }) { Text(stringResource(R.string.delete)) }
        }
        message?.let { Text(it, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium) }
        SelectionContainer(Modifier.padding(top = 16.dp).verticalScroll(rememberScrollState())) {
            Text(text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            confirmButton = {
                TextButton({
                    confirmDelete = false
                    vm.delete(id)
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton({ confirmDelete = false }) { Text(stringResource(R.string.back)) } },
            text = { Text(stringResource(R.string.delete_confirm)) },
        )
    }
}
