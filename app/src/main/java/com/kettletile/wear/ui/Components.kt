package com.kettletile.wear.ui

import android.content.Context
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import com.kettletile.wear.kettle.KettlePrefs
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

object C {
    val acc = Color(0xFFF0B565)
    val accInk = Color(0xFF2A1904)
    val fg = Color(0xFFF2EBE1)
    val dim = Color(0xFFA59C92)
    val card = Color(0xFF1E1B18)
    val card2 = Color(0xFF2C2723)
    val teal = Color(0xFF6FD6C8)
    val green = Color(0xFF8FD99B)
    val red = Color(0xFFFF8A7A)
    val stopBg = Color(0xFF5A231D)
    val track = Color(0xFF2C2723)
}

val KettleColors = ColorScheme(
    primary = C.acc,
    onPrimary = C.accInk,
    primaryContainer = Color(0xFF4A3418),
    onPrimaryContainer = C.fg,
    surfaceContainer = C.card,
    surfaceContainerLow = C.card,
    surfaceContainerHigh = C.card2,
    onSurface = C.fg,
    onSurfaceVariant = C.dim,
    background = Color.Black,
    onBackground = C.fg,
)

@Composable
fun KettleTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = KettleColors, content = content)

/** Haptic ticks for crown editing: light per step, firmer on presets. */
object Haptics {
    private fun vib(ctx: Context) = ctx.getSystemService(Vibrator::class.java)
    private fun play(ctx: Context, vararg prims: Pair<Int, Float>) {
        if (!KettlePrefs.current.haptics) return
        val v = vib(ctx) ?: return
        val ids = prims.map { it.first }.toIntArray()
        if (v.areAllPrimitivesSupported(*ids)) {
            val comp = VibrationEffect.startComposition()
            prims.forEachIndexed { i, (id, scale) -> comp.addPrimitive(id, scale, if (i == 0) 0 else 60) }
            v.vibrate(comp.compose())
        } else {
            v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
        }
    }

    fun tick(ctx: Context) = play(ctx, VibrationEffect.Composition.PRIMITIVE_TICK to 0.6f)
    fun major(ctx: Context) = play(ctx, VibrationEffect.Composition.PRIMITIVE_CLICK to 0.8f)
}

/** Heating colour scale: green → yellow → warm yellow → orange → red. */
private val STOPS = listOf(
    0.0 to Color(0xFF4FCB6B),
    4.5 to Color(0xFFF2D44A),
    6.0 to Color(0xFFF7B23B),
    7.5 to Color(0xFFF47F37),
    9.0 to Color(0xFFEF4136),
)

fun barColor(bar: Double): Color {
    if (bar <= STOPS.first().first) return STOPS.first().second
    for (i in 1 until STOPS.size) {
        val (b, cb) = STOPS[i]
        if (bar <= b) {
            val (a, ca) = STOPS[i - 1]
            val t = ((bar - a) / (b - a)).toFloat()
            return Color(ca.red + (cb.red - ca.red) * t, ca.green + (cb.green - ca.green) * t, ca.blue + (cb.blue - ca.blue) * t)
        }
    }
    return STOPS.last().second
}

/**
 * 250° gauge. Track and fill share one arc; the fill is drawn in short segments so it shifts colour
 * along its length, and a white tick marks the current reading.
 */
@Composable
fun Gauge(
    fraction: Float,
    colorOf: (Float) -> Color,
    modifier: Modifier = Modifier,
    stroke: Float = 9f,
    target: Float? = null,
) {
    // A ring around the edge of the round screen, concentric with it. It opens at the bottom just
    // wide enough for the bottom button: from 145° (lower left) clockwise 250° to 35° (lower right).
    val start = 145f
    val sweep = 250f
    Canvas(modifier.fillMaxSize()) {
        val sw = stroke.dp.toPx()
        val inset = sw / 2 + 2.dp.toPx()
        val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
        val tl = Offset(inset, inset)
        drawArc(C.track, start, sweep, false, tl, arcSize, style = Stroke(sw, cap = StrokeCap.Round))
        val f = fraction.coerceIn(0f, 1f)
        val seg = 4f
        var a = 0f
        while (a < sweep * f - 0.01f) {
            val e = minOf(a + seg, sweep * f)
            drawArc(colorOf(((a + e) / 2f) / sweep), start + a, e - a + 0.4f, false, tl, arcSize, style = Stroke(sw))
            a = e
        }
        val r = arcSize.width / 2
        val c = Offset(size.width / 2, size.height / 2)
        fun at(rad: Float, ang: Double) = Offset(c.x + rad * cos(ang).toFloat(), c.y + rad * sin(ang).toFloat())
        target?.let { tf ->
            val ta = Math.toRadians((start + sweep * tf.coerceIn(0f, 1f)).toDouble())
            val inner = r - sw / 2 - 9.dp.toPx()
            drawLine(Color(0xFFD8CFC4), at(r + sw / 2 - 1.dp.toPx(), ta), at(inner, ta), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
            drawCircle(Color(0xFFD8CFC4), radius = 3.5.dp.toPx(), center = at(inner, ta))
        }
        // Current reading: a white tick across the ring, kept inside the screen edge.
        val ang = Math.toRadians((start + sweep * f).toDouble())
        drawLine(C.fg, at(r - sw / 2 - 4.dp.toPx(), ang), at(r + sw / 2 - 1.dp.toPx(), ang), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
    }
}

/**
 * Crown editor. One step per detent of rotation; [onStep] gets +1/-1.
 */
fun Modifier.crown(focus: FocusRequester, onStep: (Int) -> Unit): Modifier {
    var acc = 0f
    return this
        .onRotaryScrollEvent { e ->
            acc += e.verticalScrollPixels
            val threshold = 28f
            while (abs(acc) >= threshold) {
                onStep(if (acc > 0) 1 else -1)
                acc -= if (acc > 0) threshold else -threshold
            }
            true
        }
        .focusRequester(focus)
        .focusable()
}

@Composable
fun rememberFocus(): FocusRequester {
    val fr = remember { FocusRequester() }
    LaunchedEffect(Unit) { try { fr.requestFocus() } catch (_: Exception) { } }
    return fr
}

private data class DomePalette(val top: Color, val mid: Color, val bottom: Color, val edge: Color, val lip: Color, val ink: Color)
private val AmberDome = DomePalette(Color(0xFFFFD597), C.acc, Color(0xFFC98E3E), Color(0xFF9A6A28), Color(0xFFFFE3B8), C.accInk)
private val StopDome = DomePalette(Color(0xFF7A3128), C.stopBg, Color(0xFF3E1712), Color(0xFF2C0F0B), Color(0xFF9A4A3E), C.red)
private val GreyDome = DomePalette(Color(0xFF4A433C), C.card2, Color(0xFF1E1B18), Color(0xFF141210), Color(0xFF6A625A), C.fg)

/**
 * Bottom button, style "F + D raised dome": one evenly rounded top flowing into sides that bevel
 * out to the screen's edge, shaded like a physical key (light lip on the curve, darker side faces).
 * Geometry is in units of a 456-wide screen and scales to the watch.
 */
@Composable
fun BoxScope.BottomButton(label: String, onClick: () -> Unit, stop: Boolean = false, secondary: Boolean = false) {
    val pal = when {
        stop -> StopDome
        secondary -> GreyDome
        else -> AmberDome
    }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(BOTTOM_BAND)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val u = size.width / 456f
            val cx = size.width / 2
            val hw = 128f * u
            val capH = 40f * u
            val dx = (size.height - capH) * 0.62f
            val dome = Path().apply {
                moveTo(cx - hw - dx, size.height + 2)
                lineTo(cx - hw, capH)
                arcTo(Rect(cx - hw, 0f, cx + hw, capH * 2), 180f, 180f, false)
                lineTo(cx + hw + dx, size.height + 2)
                close()
            }
            val brush = Brush.verticalGradient(
                *(if (pressed) arrayOf(0f to pal.mid, 1f to pal.bottom)
                else arrayOf(0f to pal.top, 0.18f to pal.mid, 1f to pal.bottom)),
                startY = 0f,
                endY = size.height,
            )
            drawPath(dome, brush)
            drawPath(dome, pal.edge.copy(alpha = 0.55f), style = Stroke(10f * u))
            if (!pressed) {
                val i = 7f * u
                val lip = Path().apply {
                    arcTo(Rect(cx - hw + i, 4f * u, cx + hw - i, 4f * u + 2 * (capH - 4f * u)), 180f, 180f, true)
                }
                drawPath(lip, pal.lip, style = Stroke(3f * u, cap = StrokeCap.Round))
            }
        }
        Text(
            label,
            color = pal.ink,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.align(Alignment.Center).padding(top = 6.dp),
        )
    }
}

/** Height of the dome band: 92 of 456 units. */
val BOTTOM_BAND = 54.dp

/** Content area above a bottom button, centred in the dark space. */
@Composable
fun AboveEdge(content: @Composable () -> Unit) {
    Box(
        Modifier.fillMaxSize().padding(top = 18.dp, bottom = BOTTOM_BAND + 12.dp, start = 22.dp, end = 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
fun Label(text: String, color: Color = C.dim) =
    Text(text.uppercase(), fontSize = 10.sp, letterSpacing = 0.8.sp, color = color, textAlign = TextAlign.Center)

@Composable
fun Big(text: String, color: Color = C.fg, size: Int = 44) =
    Text(text, fontSize = size.sp, fontWeight = FontWeight.Light, color = color, textAlign = TextAlign.Center, maxLines = 1)

@Composable
fun SmallPill(text: String, onClick: () -> Unit, primary: Boolean = false) {
    Text(
        text,
        fontSize = 12.sp,
        color = if (primary) C.accInk else C.fg,
        modifier = Modifier
            .background(if (primary) C.acc else C.card2, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    )
}

@Composable
fun ListScreen(
    title: String? = null,
    edgeLabel: String? = null,
    onEdge: () -> Unit = {},
    content: ScalingLazyListScope.() -> Unit,
) {
    val state = rememberScalingLazyListState()
    Box(Modifier.fillMaxSize()) {
        ScreenScaffold(scrollState = state) { padding ->
            ScalingLazyColumn(state = state, contentPadding = padding, modifier = Modifier.fillMaxSize()) {
                if (title != null) item { ListHeader { Text(title, textAlign = TextAlign.Center) } }
                content()
                if (edgeLabel != null) item { Spacer(Modifier.height(BOTTOM_BAND)) }
            }
        }
        if (edgeLabel != null) BottomButton(edgeLabel, onEdge)
    }
}

@Composable
fun RowButton(label: String, secondary: String? = null, primary: Boolean = false, onClick: () -> Unit) {
    val sec: (@Composable RowScope.() -> Unit)? =
        secondary?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } }
    if (primary) {
        Button(
            onClick = onClick,
            modifier = Modifier.fillMaxWidth(),
            secondaryLabel = sec,
            label = { Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        )
    } else {
        FilledTonalButton(
            onClick = onClick,
            modifier = Modifier.fillMaxWidth(),
            secondaryLabel = sec,
            label = { Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        )
    }
}

@Composable
fun Toggle(label: String, checked: Boolean, secondary: String? = null, onChange: (Boolean) -> Unit) {
    SwitchButton(
        checked = checked,
        onCheckedChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label, maxLines = 2) },
        secondaryLabel = secondary?.let { { Text(it, maxLines = 1) } },
    )
}
