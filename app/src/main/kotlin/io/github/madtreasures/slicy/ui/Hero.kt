package io.github.madtreasures.slicy.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import io.github.madtreasures.slicy.R
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** What the large picture of the printer's page shows. */
enum class HeroMode {
    /** the model that is printed, in 3D */
    MODEL,

    /** the picture of the printer's camera */
    LIVE,
}

/** The switch between the model and the camera. */
@Composable
fun HeroToggle(mode: HeroMode, onMode: (HeroMode) -> Unit, modifier: Modifier = Modifier) {
    PillToggle(
        options = listOf(
            ToggleOption(HeroMode.MODEL, stringResource(R.string.hero_3d), SlicyIcons.Cube),
            ToggleOption(HeroMode.LIVE, stringResource(R.string.hero_live), SlicyIcons.Camera),
        ),
        selected = mode,
        onSelect = onMode,
        modifier = modifier,
    )
}

/**
 * The large picture of the printer's page. What is drawn comes from outside: [hero3d] for the
 * model and [heroLive] for the camera each fill the space they are given.
 *
 * @param onFullScreen asks for the picture to fill the screen; null where it already does
 */
@Composable
fun Hero(
    mode: HeroMode,
    hero3d: @Composable () -> Unit,
    heroLive: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onFullScreen: (() -> Unit)? = null,
) {
    Box(modifier) {
        when (mode) {
            HeroMode.MODEL -> hero3d()
            HeroMode.LIVE -> heroLive()
        }
        if (onFullScreen != null) {
            RoundIconButton(
                SlicyIcons.Expand,
                stringResource(R.string.hero_fullscreen),
                onFullScreen,
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 10.dp, bottom = 2.dp),
            )
        }
    }
}

/** Either picture fills the screen. Both modes share controls and the current printer readings. */
@Composable
fun HeroFullScreen(
    mode: HeroMode,
    onMode: (HeroMode) -> Unit,
    onClose: () -> Unit,
    hero3d: @Composable () -> Unit,
    heroLive: @Composable () -> Unit,
    model: DashboardModel? = null,
) {
    if (mode == HeroMode.LIVE) ImmersiveCamera()
    Box(Modifier.fillMaxSize().background(SlicyColors.Background)) {
        // clear of the bars of the system and of the camera of the phone
        val clear = Modifier
            .fillMaxSize()
            .displayCutoutPadding()
            .statusBarsPadding()
            .navigationBarsPadding()
        // The picture of the camera has the whole screen, to its very edges; what it writes
        // over the picture keeps clear of them itself.
        when (mode) {
            HeroMode.MODEL -> Box(clear) { hero3d() }
            HeroMode.LIVE -> heroLive()
        }
        // Without pointer input of its own: gestures reach the picture between the controls.
        Box(clear) {
            if (model != null) {
                HeroStatus(
                    model,
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 12.dp, vertical = 14.dp),
                )
            }
            HeroToggle(
                mode,
                onMode,
                Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 6.dp),
            )
            RoundIconButton(
                SlicyIcons.Close,
                stringResource(R.string.hero_fullscreen_close),
                onClose,
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 6.dp, end = 10.dp),
            )
        }
    }
}

/** Let Android follow rotation. Swiping from an edge still reveals the bars temporarily. */
@Composable
private fun ImmersiveCamera() {
    val window = LocalActivity.current?.window ?: return
    val view = LocalView.current
    DisposableEffect(window, view) {
        val bars = WindowCompat.getInsetsController(window, view)
        val behavior = bars.systemBarsBehavior
        val insets = ViewCompat.getRootWindowInsets(view)
        val status = WindowInsetsCompat.Type.statusBars()
        val navigation = WindowInsetsCompat.Type.navigationBars()
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(status or navigation)
        onDispose {
            bars.systemBarsBehavior = behavior
            if (insets?.isVisible(status) != false) bars.show(status)
            if (insets?.isVisible(navigation) != false) bars.show(navigation)
        }
    }
}

/** The overlay has no pointer input, so gestures reach the 3D view even through the numbers. */
@Composable
private fun HeroStatus(model: DashboardModel, modifier: Modifier = Modifier) {
    if (model.phase == DashboardPhase.OTHER || model.phase == DashboardPhase.LOADING || model.phase == DashboardPhase.NO_PRINTER) return
    val shape = RoundedCornerShape(20.dp)
    val style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = TABULAR_NUMBERS)
    FlowRow(
        modifier = modifier
            .background(SlicyColors.Surface.copy(alpha = 0.92f), shape)
            .border(1.dp, SlicyColors.Outline, shape)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (model.phase != DashboardPhase.PRINTING) {
            val (color, state) = model.phaseDescription()
            Text(state, color = color, style = style, textAlign = TextAlign.Center)
        }
        if (model.showReadings || model.percent != null) {
            Text(
                percentText(model.percent),
                style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = TABULAR_NUMBERS),
                color = SlicyColors.Cyan,
            )
        }
        model.layerText()?.let { Text(it, style = style, color = SlicyColors.Text) }
        if (model.showReadings) {
            Text(model.remainingText(), style = style, color = SlicyColors.TextSecondary)
        }
    }
}

// --- empty states -------------------------------------------------------------------------------

private const val PLATE_TURN = 0.72 // radians: the plate is seen over one of its corners
private const val PLATE_TILT = 0.30f // how flat the plate is seen
private const val GRID_LINES = 10

/** A point of the plate (-1 to 1 in both directions) on the screen. */
private class PlateProjection(private val center: Offset, private val scale: Float) {
    private val cosTurn = cos(PLATE_TURN).toFloat()
    private val sinTurn = sin(PLATE_TURN).toFloat()

    fun at(x: Float, y: Float, drop: Float = 0f): Offset {
        val across = x * cosTurn - y * sinTurn
        val depth = x * sinTurn + y * cosTurn
        return Offset(center.x + across * scale, center.y + depth * scale * PLATE_TILT + drop)
    }
}

/**
 * An empty build plate in the light of the app. It stands where the model of the running print
 * will be shown, and it is all there is to show while there is none.
 */
@Composable
fun EmptyPlateHero(modifier: Modifier = Modifier) {
    Canvas(modifier) { drawPlate() }
}

private fun DrawScope.drawPlate() {
    // the widest point of the turned plate is 1.41 from its middle
    val scale = min(size.width * 0.46f / 1.41f, size.height * 0.40f / (1.41f * PLATE_TILT + 0.12f))
    val center = Offset(size.width / 2, size.height * 0.60f)
    val view = PlateProjection(center, scale)
    val thickness = scale * 0.07f

    // the light that the plate throws onto what is below it
    drawOval(
        Brush.radialGradient(
            listOf(SlicyColors.Blue.copy(alpha = 0.30f), SlicyColors.Purple.copy(alpha = 0.10f), Color.Transparent),
            center = Offset(center.x, center.y + thickness),
            radius = scale * 1.55f,
        ),
        topLeft = Offset(center.x - scale * 1.55f, center.y + thickness - scale * 0.62f),
        size = Size(scale * 3.1f, scale * 1.24f),
    )

    val corners = listOf(view.at(-1f, -1f), view.at(1f, -1f), view.at(1f, 1f), view.at(-1f, 1f))
    val top = Path().apply {
        moveTo(corners[0].x, corners[0].y)
        for (corner in corners.drop(1)) lineTo(corner.x, corner.y)
        close()
    }
    // the two sides that face the viewer
    val front = Path().apply {
        val left = view.at(-1f, 1f)
        val near = view.at(1f, 1f)
        val right = view.at(1f, -1f)
        moveTo(left.x, left.y)
        lineTo(near.x, near.y)
        lineTo(right.x, right.y)
        lineTo(right.x, right.y + thickness)
        lineTo(near.x, near.y + thickness)
        lineTo(left.x, left.y + thickness)
        close()
    }
    val edge = Brush.linearGradient(
        listOf(SlicyColors.Cyan, SlicyColors.Blue, SlicyColors.Purple),
        start = view.at(-1f, 1f),
        end = view.at(1f, -1f),
    )
    drawPath(front, Brush.verticalGradient(listOf(Color(0xFF16284F), Color(0xFF0A1022)), startY = center.y, endY = center.y + scale * 0.6f))
    drawPath(top, Brush.linearGradient(listOf(Color(0xFF0D1730), Color(0xFF121E40), Color(0xFF1A1B4A)), start = view.at(-1f, 1f), end = view.at(1f, -1f)))

    // the grid of the plate
    val line = 1.dp.toPx()
    for (i in 1 until GRID_LINES) {
        val t = -1f + 2f * i / GRID_LINES
        val color = SlicyColors.Blue.copy(alpha = 0.22f)
        drawLine(color, view.at(t, -1f), view.at(t, 1f), strokeWidth = line)
        drawLine(color, view.at(-1f, t), view.at(1f, t), strokeWidth = line)
    }

    // the edges, lit: wide and faint first, then narrow and bright
    for ((width, alpha) in listOf(9.dp.toPx() to 0.10f, 5.dp.toPx() to 0.18f, 1.6.dp.toPx() to 1f)) {
        drawPath(top, edge, alpha = alpha, style = Stroke(width = width, join = StrokeJoin.Round))
    }
    val lower = Path().apply {
        val left = view.at(-1f, 1f, thickness)
        val near = view.at(1f, 1f, thickness)
        val right = view.at(1f, -1f, thickness)
        moveTo(left.x, left.y)
        lineTo(near.x, near.y)
        lineTo(right.x, right.y)
    }
    for ((width, alpha) in listOf(8.dp.toPx() to 0.12f, 1.4.dp.toPx() to 0.85f)) {
        drawPath(lower, edge, alpha = alpha, style = Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** Stands where the picture of the printer's camera will be shown: there is none to show yet. */
@Composable
fun NoCameraHero(modifier: Modifier = Modifier) {
    // where the picture is short, the camera gives way to the words
    PictureAboveWords(
        picture = {
            Box(
                Modifier
                    .size(88.dp)
                    .background(SlicyColors.Surface, CircleShape)
                    .border(1.dp, SlicyColors.Outline, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(SlicyIcons.Camera, contentDescription = null, tint = SlicyColors.TextSecondary, modifier = Modifier.size(40.dp))
            }
        },
        words = {
            Text(
                stringResource(R.string.hero_no_camera),
                style = MaterialTheme.typography.bodyLarge,
                color = SlicyColors.TextSecondary,
                textAlign = TextAlign.Center,
            )
        },
        modifier = modifier,
    )
}
