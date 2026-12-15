package io.github.madtreasures.slicy.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.madtreasures.slicy.BuildConfig
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.DocumentBlock
import io.github.madtreasures.slicy.core.Documents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A text that comes with the app: the licence, the list of the parts it is made of. */
private class Document(val titleRes: Int, val asset: String)

@Composable
fun AboutScreen(engineVersion: String, onBack: () -> Unit) {
    var document by remember { mutableStateOf<Document?>(null) }
    val shown = document
    if (shown != null) {
        BackHandler { document = null }
        DocumentScreen(stringResource(shown.titleRes), shown.asset, onBack = { document = null })
        return
    }

    SubScreen(title = stringResource(R.string.about_title), onBack = onBack) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall)
            Text(
                stringResource(R.string.about_version, BuildConfig.VERSION_NAME),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.about_summary), style = MaterialTheme.typography.bodyMedium)
        }

        SectionTitle(stringResource(R.string.about_privacy_title))
        Paragraph(stringResource(R.string.about_privacy_text))

        SectionTitle(stringResource(R.string.about_engine_title))
        Paragraph(stringResource(R.string.about_engine_text, engineVersion.ifBlank { "?" }))

        SectionTitle(stringResource(R.string.about_license_title))
        Paragraph(stringResource(R.string.about_license_text))
        ValueRow(stringResource(R.string.about_source), stringResource(R.string.about_source_location))
        ValueRow(stringResource(R.string.about_license_show), "", onClick = { document = Document(R.string.about_license_show, "legal/LICENSE.txt") })
        ValueRow(stringResource(R.string.about_notices_show), "", onClick = { document = Document(R.string.about_notices_show, "legal/NOTICES.txt") })

        SectionTitle(stringResource(R.string.about_disclaimer_title))
        Paragraph(stringResource(R.string.about_disclaimer_text))
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun Paragraph(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

@Composable
private fun DocumentScreen(title: String, asset: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val blocks by produceState(initialValue = emptyList<DocumentBlock>(), asset) {
        value = withContext(Dispatchers.IO) {
            Documents.layout(runCatching { context.assets.open(asset).bufferedReader().use { it.readText() } }.getOrDefault(""))
        }
    }
    SubScreen(title = title, onBack = onBack, scrollable = false) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
            items(blocks) { block ->
                when (block.kind) {
                    DocumentBlock.Kind.HEADING -> Text(
                        block.text,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 12.dp, bottom = 8.dp),
                    )
                    DocumentBlock.Kind.CENTERED -> Text(
                        block.text,
                        style = MaterialTheme.typography.titleSmall,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp),
                    )
                    DocumentBlock.Kind.TEXT -> Text(
                        block.text,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(start = (block.indent * 3).dp, bottom = 12.dp),
                    )
                }
            }
        }
    }
}
