package org.recompdroid.app

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt

/** One on-screen control: a button (game bit, optional steering), the 8-way pad, or the menu button. */
enum class CtlKind { BUTTON, DPAD, MENU }

class Ctl(
    val id: String, val label: String, val kind: CtlKind, val bit: Int = 0, val steer: Float = 0f,
    val square: Boolean = false, val baseDp: Float, x: Float, y: Float, scale: Float = 1f,
) {
    var x by mutableFloatStateOf(x)          // centre, fraction of the play area width
    var y by mutableFloatStateOf(y)          // centre, fraction of the play area height
    var scale by mutableFloatStateOf(scale)
}

/**
 * Touch layout of one game: positions, sizes and opacity, saved per game in this process's own preferences
 * ("touch_<id>"; only the game process reads them, so no cross-process cache issue).
 */
class TouchLayout(private val ctx: Context, private val gameId: String, private val dpad: Boolean, val portrait: Boolean = false) {
    val ctls = mutableStateListOf<Ctl>()
    var opacity by mutableFloatStateOf(1f)

    private fun prefs() = ctx.getSharedPreferences(if (portrait) "touch_${gameId}_portrait" else "touch_$gameId", Context.MODE_PRIVATE)

    private fun defaults(): List<Ctl> = if (portrait) portraitDefaults() else landscapeDefaults()

    /** Phone held upright (RD_FLAG_ROTATE games): the picture sits at the top, the controls share the bottom part. */
    private fun portraitDefaults(): List<Ctl> {
        val coin = ctx.getString(R.string.coin); val start = ctx.getString(R.string.start)
        val common = listOf(
            Ctl("menu", "☰", CtlKind.MENU, square = true, baseDp = 44f, x = 0.07f, y = 0.65f),
            Ctl("coin", coin, CtlKind.BUTTON, NativeHost.BTN_COIN, square = true, baseDp = 56f, x = 0.40f, y = 0.65f),
            Ctl("start", start, CtlKind.BUTTON, NativeHost.BTN_START, square = true, baseDp = 56f, x = 0.60f, y = 0.65f),
        )
        return common + if (dpad) listOf(
            Ctl("dpad", "✚", CtlKind.DPAD, baseDp = 180f, x = 0.25f, y = 0.84f),
            Ctl("x", "X", CtlKind.BUTTON, NativeHost.BTN_X, baseDp = 60f, x = 0.68f, y = 0.75f),
            Ctl("y", "Y", CtlKind.BUTTON, NativeHost.BTN_Y, baseDp = 60f, x = 0.88f, y = 0.75f),
            Ctl("b", "B", CtlKind.BUTTON, NativeHost.BTN_B, baseDp = 72f, x = 0.66f, y = 0.90f),
            Ctl("a", "A", CtlKind.BUTTON, NativeHost.BTN_A, baseDp = 88f, x = 0.86f, y = 0.89f),
        ) else listOf(
            Ctl("left", "◀", CtlKind.BUTTON, NativeHost.BTN_LEFT, steer = -1f, baseDp = 80f, x = 0.12f, y = 0.88f),
            Ctl("right", "▶", CtlKind.BUTTON, NativeHost.BTN_RIGHT, steer = 1f, baseDp = 80f, x = 0.33f, y = 0.88f),
            Ctl("l", "L", CtlKind.BUTTON, NativeHost.BTN_L, square = true, baseDp = 52f, x = 0.12f, y = 0.75f),
            Ctl("r", "R", CtlKind.BUTTON, NativeHost.BTN_R, square = true, baseDp = 52f, x = 0.30f, y = 0.75f),
            Ctl("x", "X", CtlKind.BUTTON, NativeHost.BTN_X, baseDp = 56f, x = 0.68f, y = 0.75f),
            Ctl("y", "Y", CtlKind.BUTTON, NativeHost.BTN_Y, baseDp = 56f, x = 0.88f, y = 0.75f),
            Ctl("b", "B", CtlKind.BUTTON, NativeHost.BTN_B, baseDp = 72f, x = 0.66f, y = 0.90f),
            Ctl("a", "A", CtlKind.BUTTON, NativeHost.BTN_A, baseDp = 88f, x = 0.86f, y = 0.89f),
        )
    }

    private fun landscapeDefaults(): List<Ctl> {
        val coin = ctx.getString(R.string.coin); val start = ctx.getString(R.string.start)
        val common = listOf(
            Ctl("menu", "☰", CtlKind.MENU, square = true, baseDp = 44f, x = 0.04f, y = 0.08f),
            Ctl("coin", coin, CtlKind.BUTTON, NativeHost.BTN_COIN, square = true, baseDp = 64f, x = 0.43f, y = 0.10f),
            Ctl("start", start, CtlKind.BUTTON, NativeHost.BTN_START, square = true, baseDp = 64f, x = 0.57f, y = 0.10f),
        )
        return common + if (dpad) listOf(
            Ctl("dpad", "✚", CtlKind.DPAD, baseDp = 200f, x = 0.14f, y = 0.72f),
            Ctl("x", "X", CtlKind.BUTTON, NativeHost.BTN_X, baseDp = 64f, x = 0.83f, y = 0.55f),
            Ctl("y", "Y", CtlKind.BUTTON, NativeHost.BTN_Y, baseDp = 64f, x = 0.93f, y = 0.55f),
            Ctl("b", "B", CtlKind.BUTTON, NativeHost.BTN_B, baseDp = 72f, x = 0.81f, y = 0.80f),
            Ctl("a", "A", CtlKind.BUTTON, NativeHost.BTN_A, baseDp = 96f, x = 0.93f, y = 0.80f),
        ) else listOf(
            Ctl("left", "◀", CtlKind.BUTTON, NativeHost.BTN_LEFT, steer = -1f, baseDp = 88f, x = 0.08f, y = 0.82f),
            Ctl("right", "▶", CtlKind.BUTTON, NativeHost.BTN_RIGHT, steer = 1f, baseDp = 88f, x = 0.20f, y = 0.82f),
            Ctl("b", "B", CtlKind.BUTTON, NativeHost.BTN_B, baseDp = 80f, x = 0.81f, y = 0.82f),
            Ctl("a", "A", CtlKind.BUTTON, NativeHost.BTN_A, baseDp = 96f, x = 0.93f, y = 0.80f),
            Ctl("x", "X", CtlKind.BUTTON, NativeHost.BTN_X, baseDp = 56f, x = 0.86f, y = 0.50f),
            Ctl("y", "Y", CtlKind.BUTTON, NativeHost.BTN_Y, baseDp = 56f, x = 0.94f, y = 0.50f),
            Ctl("l", "L", CtlKind.BUTTON, NativeHost.BTN_L, square = true, baseDp = 56f, x = 0.06f, y = 0.50f),
            Ctl("r", "R", CtlKind.BUTTON, NativeHost.BTN_R, square = true, baseDp = 56f, x = 0.14f, y = 0.50f),
        )
    }

    fun load() {
        ctls.clear(); ctls.addAll(defaults())
        val p = prefs()
        opacity = p.getFloat("opacity", 1f)
        ctls.forEach { c ->
            p.getString("ctl.${c.id}", null)?.split(':')?.mapNotNull { it.toFloatOrNull() }?.takeIf { it.size == 3 }?.let {
                c.x = it[0]; c.y = it[1]; c.scale = it[2]
            }
        }
    }

    fun save() {
        val e = prefs().edit().clear().putFloat("opacity", opacity)
        ctls.forEach { c -> e.putString("ctl.${c.id}", "${c.x}:${c.y}:${c.scale}") }
        e.apply()
    }

    fun reset() { prefs().edit().clear().apply(); load() }
}

/**
 * The touch controls. Playing: buttons send their bit (and steering), the pad its directions, ☰ opens the menu.
 * Editing: drag a control to move it, tap to select it; the bar at the bottom sets the selected control's size
 * (or every control's when none is selected) and the opacity, resets, or ends the editing.
 */
@Composable
fun TouchControls(
    layout: TouchLayout, editing: Boolean,
    onButton: (bit: Int, steer: Float, down: Boolean) -> Unit, onDpad: (bits: Int) -> Unit,
    onMenu: () -> Unit, onDoneEditing: () -> Unit,
) {
    var area by remember { mutableStateOf(IntSize(1, 1)) }
    var selected by remember { mutableStateOf<String?>(null) }
    val density = LocalDensity.current
    Box(Modifier.fillMaxSize().safeDrawingPadding().onSizeChanged { area = it }) {
        layout.ctls.forEach { c ->
            val sizePx = with(density) { (c.baseDp * c.scale).dp.toPx() }
            val ox = (c.x * area.width - sizePx / 2).roundToInt()
            val oy = (c.y * area.height - sizePx / 2).roundToInt()
            val shape = if (c.square) RoundedCornerShape(12.dp) else CircleShape
            key(c.id) {
                Box(
                    Modifier.offset { IntOffset(ox, oy) }.size((c.baseDp * c.scale).dp)
                        .then(if (editing) Modifier
                            .border(2.dp, if (selected == c.id) Color.Yellow else Color.White.copy(alpha = 0.6f), shape)
                            .pointerInput(c.id) {
                                detectDragGestures(onDragStart = { selected = c.id }) { ch, d ->
                                    ch.consume()
                                    c.x = ((c.x * area.width + d.x) / area.width).coerceIn(0.02f, 0.98f)
                                    c.y = ((c.y * area.height + d.y) / area.height).coerceIn(0.03f, 0.97f)
                                }
                            }
                            .pointerInput("tap" + c.id) { detectTapGestures { selected = if (selected == c.id) null else c.id } }
                        else Modifier)
                ) {
                    when (c.kind) {
                        CtlKind.DPAD -> DPadControl(c, layout.opacity, editing, onDpad)
                        CtlKind.MENU -> ButtonControl(c, layout.opacity, editing, shape) { down -> if (down) onMenu() }
                        CtlKind.BUTTON -> ButtonControl(c, layout.opacity, editing, shape) { down -> onButton(c.bit, c.steer, down) }
                    }
                }
            }
        }
        if (editing) EditBar(layout, selected, Modifier.align(Alignment.BottomCenter)) { selected = null; onDoneEditing() }
    }
}

@Composable
private fun ButtonControl(c: Ctl, opacity: Float, editing: Boolean, shape: androidx.compose.ui.graphics.Shape, onPress: (Boolean) -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    Box(
        Modifier.fillMaxSize().clip(shape)
            .background(Color.White.copy(alpha = ((if (pressed) 0.45f else 0.18f) * opacity).coerceIn(0f, 1f)))
            .then(if (editing) Modifier else Modifier.pointerInput(c.id) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    pressed = true; onPress(true)
                    do { val e = awaitPointerEvent() } while (e.changes.any { it.pressed })
                    pressed = false; onPress(false)
                }
            }),
        contentAlignment = Alignment.Center
    ) { Text(c.label, color = Color.White.copy(alpha = (0.85f * opacity).coerceIn(0f, 1f)), fontSize = (14 * c.scale).coerceIn(10f, 28f).sp) }
}

/** 8-way pad: the finger's direction from the centre (dead zone in the middle), followed while it slides. */
@Composable
private fun DPadControl(c: Ctl, opacity: Float, editing: Boolean, onDpad: (Int) -> Unit) {
    var bits by remember { mutableIntStateOf(0) }
    Box(
        Modifier.fillMaxSize().clip(CircleShape).background(Color.White.copy(alpha = ((if (bits != 0) 0.30f else 0.15f) * opacity).coerceIn(0f, 1f)))
            .then(if (editing) Modifier else Modifier.pointerInput(c.id) {
                fun dirs(x: Float, y: Float): Int {
                    val r = size.width / 2f; val dx = (x - r) / r; val dy = (y - size.height / 2f) / r
                    if (dx * dx + dy * dy < 0.08f) return 0
                    val ax = abs(dx); val ay = abs(dy)
                    var b = 0                                       // diagonal when the two axes are close (22.5 degrees)
                    if (ax > ay * 0.41f) b = b or (if (dx < 0) NativeHost.BTN_LEFT else NativeHost.BTN_RIGHT)
                    if (ay > ax * 0.41f) b = b or (if (dy < 0) NativeHost.BTN_UP else NativeHost.BTN_DOWN)
                    return b
                }
                awaitEachGesture {
                    val d = awaitFirstDown(requireUnconsumed = false)
                    bits = dirs(d.position.x, d.position.y); onDpad(bits)
                    while (true) {
                        val e = awaitPointerEvent(); val p = e.changes.firstOrNull { it.pressed } ?: break
                        bits = dirs(p.position.x, p.position.y); onDpad(bits)
                    }
                    bits = 0; onDpad(0)
                }
            }),
        contentAlignment = Alignment.Center
    ) { Text(c.label, color = Color.White.copy(alpha = (0.5f * opacity).coerceIn(0f, 1f)), fontSize = (36 * c.scale).coerceIn(16f, 60f).sp) }
}

@Composable
private fun EditBar(layout: TouchLayout, selected: String?, modifier: Modifier, onDone: () -> Unit) {
    fun resize(f: Float) {
        layout.ctls.filter { selected == null || it.id == selected }.forEach { it.scale = (it.scale * f).coerceIn(0.5f, 2.5f) }
    }
    Surface(modifier.padding(8.dp), shape = RoundedCornerShape(14.dp), color = Color.Black.copy(alpha = 0.75f)) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(if (selected == null) R.string.edit_size_all else R.string.edit_size), color = Color.White, fontSize = 13.sp)
            TextButton(onClick = { resize(1f / 1.12f) }) { Text("−", fontSize = 20.sp) }
            TextButton(onClick = { resize(1.12f) }) { Text("+", fontSize = 20.sp) }
            Text(stringResource(R.string.edit_opacity), color = Color.White, fontSize = 13.sp)
            TextButton(onClick = { layout.opacity = (layout.opacity - 0.15f).coerceAtLeast(0.2f) }) { Text("−", fontSize = 20.sp) }
            TextButton(onClick = { layout.opacity = (layout.opacity + 0.15f).coerceAtMost(1.6f) }) { Text("+", fontSize = 20.sp) }
            TextButton(onClick = { layout.reset() }) { Text(stringResource(R.string.edit_reset)) }
            Button(onClick = { layout.save(); onDone() }) { Text(stringResource(R.string.edit_done)) }
        }
    }
}
