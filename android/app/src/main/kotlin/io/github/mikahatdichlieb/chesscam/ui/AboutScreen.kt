package io.github.mikahatdichlieb.chesscam.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import io.github.mikahatdichlieb.chesscam.R

private const val SOURCE_URL = "https://github.com/mikahatdichlieb/chesscam-android"

// Credits, the source code's address (as the AGPL asks of anyone passing the app on) and every licence in full, and
// the switch for the debug overlay
@Composable
fun AboutScreen(showStats: Boolean, onShowStats: (Boolean) -> Unit) {
    val context = LocalContext.current
    val assets = remember {
        listOf("model/LICENSE", "model/NOTICE", "licenses/THIRD_PARTY_NOTICES.txt", "licenses/AGPL-3.0.txt")
            .associateWith { path -> runCatching { context.assets.open(path).bufferedReader().use { it.readText() } }.getOrDefault("") }
    }
    val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
    val link = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
        Text("${stringResource(R.string.app_name)} $version", style = MaterialTheme.typography.titleLarge)
        Paragraph(stringResource(R.string.about_app))
        Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.about_stats), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Switch(showStats, onShowStats)
        }
        Paragraph(stringResource(R.string.about_credits))
        Text(buildAnnotatedString { withLink(LinkAnnotation.Url(SOURCE_URL, link)) { append(SOURCE_URL) } })
        Paragraph(stringResource(R.string.about_model))
        Licence(assets.getValue("model/NOTICE"))
        Licence(assets.getValue("model/LICENSE"))
        Paragraph(stringResource(R.string.about_notices))
        Licence(assets.getValue("licenses/THIRD_PARTY_NOTICES.txt"))
        Licence(assets.getValue("licenses/AGPL-3.0.txt"))
    }
}

@Composable
private fun Paragraph(text: String) = Text(text, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.bodyMedium)

@Composable
private fun Licence(text: String) =
    Text(text, Modifier.padding(top = 8.dp), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
