package io.github.madtreasures.slicy.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.madtreasures.slicy.BuildConfig
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.DocumentBlock
import io.github.madtreasures.slicy.core.Documents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The app's icon at the top of the page, for the tests. */
const val APP_ICON_TAG = "app-icon"

/** A text that comes with the app: the licence, the list of the parts it is made of. */
private class Document(val titleRes: Int, val asset: String)

/** The icon in front of a row of a list. */
@Composable
fun RowIcon(icon: ImageVector) {
    Icon(icon, contentDescription = null, tint = SlicyColors.Cyan, modifier = Modifier.size(26.dp))
}

/**
 * What the app is, what it does with the data, what it is made of and under which licence. Each
 * of these is one row; what there is to say about it waits behind the ⓘ of the row.
 */
@Composable
fun AboutScreen(engineVersion: String, onBack: () -> Unit) {
    var document by remember { mutableStateOf<Document?>(null) }
    val shown = document
    if (shown != null) {
        BackHandler { document = null }
        DocumentScreen(stringResource(shown.titleRes), shown.asset, onBack = { document = null })
        return
    }

    val version = engineVersion.ifBlank { "?" }
    SubScreen(title = stringResource(R.string.about_title), onBack = onBack) {
        Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            val shape = RoundedCornerShape(18.dp)
            // the app's icon as a launcher shows it: the whole picture, cut to a rounded square
            Image(
                painterResource(R.drawable.app_icon_picture),
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier
                    .size(64.dp)
                    .glow(SlicyColors.Blue, shape, radius = 22.dp, alpha = 0.4f)
                    .clip(shape)
                    .border(1.dp, SlicyColors.Outline, shape)
                    .testTag(APP_ICON_TAG),
            )
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall, color = SlicyColors.Text)
                Text(
                    stringResource(R.string.about_version, BuildConfig.VERSION_NAME),
                    style = MaterialTheme.typography.bodyMedium,
                    color = SlicyColors.TextSecondary,
                )
            }
            InfoButton(stringResource(R.string.app_name), stringResource(R.string.about_summary_info))
        }
        Hairline()

        ValueRow(
            label = stringResource(R.string.about_privacy_title),
            value = "",
            leading = { RowIcon(SlicyIcons.Shield) },
            info = stringResource(R.string.about_privacy_info),
        )
        ValueRow(
            label = stringResource(R.string.about_engine_title),
            value = stringResource(R.string.about_engine_name, version),
            leading = { RowIcon(SlicyIcons.Cube) },
            info = stringResource(R.string.about_engine_info, version),
        )
        ValueRow(
            label = stringResource(R.string.about_license_title),
            value = stringResource(R.string.about_license_name),
            leading = { RowIcon(SlicyIcons.Document) },
            info = stringResource(R.string.about_license_info),
        )
        ValueRow(
            label = stringResource(R.string.about_source),
            value = stringResource(R.string.about_source_location),
            leading = { RowIcon(SlicyIcons.Code) },
        )
        ValueRow(
            label = stringResource(R.string.about_disclaimer_title),
            value = "",
            leading = { RowIcon(SlicyIcons.Info) },
            info = stringResource(R.string.about_disclaimer_info),
        )
        Hairline(Modifier.padding(vertical = 8.dp))
        ValueRow(
            label = stringResource(R.string.about_license_show),
            value = "",
            chevron = true,
            onClick = { document = Document(R.string.about_license_show, "legal/LICENSE.txt") },
        )
        ValueRow(
            label = stringResource(R.string.about_notices_show),
            value = "",
            chevron = true,
            onClick = { document = Document(R.string.about_notices_show, "legal/NOTICES.txt") },
        )
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun DocumentScreen(title: String, asset: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val blocks by produceState(initialValue = emptyList<DocumentBlock>(), asset) {
        onMain {
            value = withContext(Dispatchers.IO) {
                Documents.layout(runCatching { context.assets.open(asset).bufferedReader().use { it.readText() } }.getOrDefault(""))
            }
        }
    }
    SubScreen(title = title, onBack = onBack, scrollable = false) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp)) {
            items(blocks) { block ->
                when (block.kind) {
                    DocumentBlock.Kind.HEADING -> Text(
                        block.text,
                        style = MaterialTheme.typography.titleSmall,
                        color = SlicyColors.Cyan,
                        modifier = Modifier.padding(top = 12.dp, bottom = 8.dp),
                    )
                    DocumentBlock.Kind.CENTERED -> Text(
                        block.text,
                        style = MaterialTheme.typography.titleSmall,
                        color = SlicyColors.Text,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp, bottom = 12.dp),
                    )
                    DocumentBlock.Kind.TEXT -> Text(
                        block.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = SlicyColors.Text,
                        modifier = Modifier.padding(start = (block.indent * 3).dp, bottom = 12.dp),
                    )
                }
            }
        }
    }
}
