package io.github.madtreasures.slicy.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.madtreasures.slicy.R
import io.github.madtreasures.slicy.core.EngineRepository
import io.github.madtreasures.slicy.engine.EngineSession
import io.github.madtreasures.slicy.engine.SceneObject
import io.github.madtreasures.slicy.engine.SupportEnforcers

internal val SceneObject.needsPaintSupports: Boolean
    get() = supportEnforcers == SupportEnforcers.SUPPORTS_OFF

/** Offer the project-wide change after Done. Cancelling paint must also leave the profile intact. */
@Composable
internal fun EnablePaintSupports(engine: EngineRepository, enabled: Boolean, room: PanelRoom) {
    StatusLine(
        text = stringResource(R.string.paint_enable_support),
        modifier = Modifier
            .wholeIn(room)
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clickable(enabled = enabled, role = Role.Button) { engine.enablePaintSupports() },
        kind = StatusKind.WARNING,
        info = stringResource(R.string.paint_enable_support_info),
        action = {
            Icon(SlicyIcons.ChevronRight, contentDescription = null, tint = SlicyColors.Amber, modifier = Modifier.size(22.dp))
        },
    )
}

/** The profile and the language can both change while a painted project is open. */
@Composable
internal fun PaintedSeamPosition(engine: EngineRepository, version: Int, room: PanelRoom) {
    val position by produceState("–", engine, version) {
        onMain {
            val setting = engine.describeSettings(EngineSession.SCOPE_PROCESS, listOf("seam_position")).firstOrNull()
            value = setting?.displayValue()?.takeIf { it.isNotBlank() } ?: "–"
        }
    }
    StatusLine(
        text = stringResource(R.string.paint_seam_setting, position),
        modifier = Modifier.wholeIn(room).padding(horizontal = 16.dp, vertical = 4.dp),
        info = stringResource(R.string.paint_seam_setting_info),
    )
}
