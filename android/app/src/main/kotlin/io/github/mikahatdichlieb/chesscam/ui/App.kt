package io.github.mikahatdichlieb.chesscam.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.mikahatdichlieb.chesscam.R

private val TABS = listOf(Screen.Record to R.string.nav_record, Screen.Games to R.string.nav_games,
    Screen.Video to R.string.nav_video, Screen.About to R.string.nav_about)

@Composable
fun App(vm: AppViewModel) {
    val screen = vm.screen
    BackHandler(screen != Screen.Record) { vm.screen = if (screen is Screen.GameDetail) Screen.Games else Screen.Record }
    Scaffold(topBar = {
        Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
            Row(Modifier.fillMaxWidth().statusBarsPadding().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.app_name), Modifier.padding(8.dp), style = MaterialTheme.typography.titleMedium)
                for ((tab, label) in TABS) {
                    val current = tab == screen || (tab == Screen.Games && screen is Screen.GameDetail)
                    TextButton({ vm.screen = tab }) {
                        Text(stringResource(label), fontWeight = if (current) FontWeight.Bold else FontWeight.Normal)
                    }
                }
            }
        }
    }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (screen) {
                Screen.Record -> RecordScreen(vm)
                Screen.Games -> GamesScreen(vm)
                is Screen.GameDetail -> GameScreen(vm, screen.id)
                Screen.Video -> VideoScreen(vm)
                Screen.About -> AboutScreen(vm.showStats) { vm.showStats = it }
            }
        }
    }
}
