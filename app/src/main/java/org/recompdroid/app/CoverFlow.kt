package org.recompdroid.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.view.KeyEvent
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

/** Cover picture + its mirror image fading into the background, drawn by one view (one drawable callback, so an
 *  animated thumbnail keeps animating). */
class CoverView(ctx: Context) : View(ctx) {
    var drawable: Drawable? = null
        set(v) { if (field !== v) { field?.callback = null; field = v; v?.callback = this; invalidate() } }
    var bg: Int = 0xFF000000.toInt()
        set(v) { field = v; shader = null; invalidate() }
    var reflection = 0.35f                                  // reflection height, fraction of the picture's
    private val fade = Paint()
    private var shader: Shader? = null
    override fun verifyDrawable(who: Drawable) = who === drawable || super.verifyDrawable(who)
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { shader = null }
    override fun onDraw(c: Canvas) {
        val d = drawable ?: return
        val w = width; val ih = (height / (1f + reflection)).toInt()
        d.setBounds(0, 0, w, ih)
        d.draw(c)
        c.save()
        c.clipRect(0, ih, w, height)
        c.translate(0f, 2f * ih); c.scale(1f, -1f)               // mirror below the picture
        d.draw(c)
        c.restore()
        if (shader == null) {
            val a = android.graphics.Color.argb(150, android.graphics.Color.red(bg), android.graphics.Color.green(bg), android.graphics.Color.blue(bg))
            shader = LinearGradient(0f, ih.toFloat(), 0f, height.toFloat(), a, bg, Shader.TileMode.CLAMP)
            fade.shader = shader
        }
        c.drawRect(0f, ih.toFloat(), w.toFloat(), height.toFloat(), fade)
    }
}

/** Loads the game's thumbnail (pack, else app assets), null if none or Android < 9. */
@Composable
fun rememberThumb(m: GameModule): Drawable? {
    val ctx = LocalContext.current
    return remember(m.id, m.pack?.thumb) {
        if (Build.VERSION.SDK_INT < 28) null else runCatching {
            val src = m.pack?.thumb?.let { android.graphics.ImageDecoder.createSource(it) }
                ?: android.graphics.ImageDecoder.createSource(ctx.assets, "thumbs/${m.id}.webp")
            android.graphics.ImageDecoder.decodeDrawable(src)
        }.getOrNull()
    }
}

/**
 * Cover Flow: the chosen game faces the player in the middle; the others stand turned on each side, packed and
 * overlapping, with mirror images on the floor. Only the middle cover is animated. Swipe or fling, tap a side cover
 * to bring it in, tap the middle one (or "Play") to play. Gamepad / keyboard: left / right or L / R, A / Enter / Start
 * to play, Y / Menu for the settings.
 */
@Composable
fun CoverFlow(
    modules: List<GameModule>, imageOf: @Composable (GameModule) -> Uri?,
    onPlay: (GameModule) -> Unit, onLongClick: (GameModule) -> Unit, onSettings: (GameModule) -> Unit,
    modifier: Modifier, iconOf: (GameModule) -> androidx.compose.ui.graphics.ImageBitmap? = { null }
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val last = remember { modules.indexOfFirst { it.id == GamePrefs.lastGame(ctx) }.coerceAtLeast(0) }
    val pos = remember { Animatable(last.toFloat()) }                 // index of the game in the middle (continuous)
    val current = pos.value.roundToInt().coerceIn(0, modules.size - 1)
    LaunchedEffect(current) { modules.getOrNull(current)?.let { GamePrefs.setLastGame(ctx, it.id) } }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val bg = MaterialTheme.colorScheme.background
    fun go(to: Int) { scope.launch { pos.animateTo(to.coerceIn(0, modules.size - 1).toFloat(), spring(stiffness = Spring.StiffnessLow)) } }

    BoxWithConstraints(modifier
        .focusRequester(focus).focusable()
        .onPreviewKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when (e.nativeKeyEvent.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_BUTTON_L1 -> { go(current - 1); true }
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_BUTTON_R1 -> { go(current + 1); true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_START ->
                    { modules.getOrNull(current)?.let(onPlay); true }
                KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_MENU -> { modules.getOrNull(current)?.let(onSettings); true }
                else -> false
            }
        }
    ) {
        val density = LocalDensity.current
        val coverW = minOf(maxWidth * 0.5f, (maxHeight - 170.dp) / (0.75f * 1.35f)).coerceAtLeast(140.dp)
        val coverH = coverW * 0.75f
        val wPx = with(density) { coverW.toPx() }
        val first = wPx * 0.62f                                  // centre -> first side cover
        val step = wPx * 0.22f                                   // side covers packed behind
        val dragState = rememberDraggableState { dx -> scope.launch { pos.snapTo((pos.value - dx / first).coerceIn(-0.4f, modules.size - 0.6f)) } }

        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Box(
                Modifier.fillMaxWidth().height(coverH * 1.35f)
                    .draggable(dragState, Orientation.Horizontal, onDragStopped = { v ->
                        go((pos.value - v / first * 0.25f).roundToInt())
                    }),
                contentAlignment = Alignment.Center
            ) {
                modules.forEachIndexed { i, m ->
                    // far covers are skipped here, outside key(): a return from inside the composable key() block
                    // makes the Kotlin 2.1.21 compiler emit a marker class R8 cannot dex (build broke in 0.6.2)
                    if (abs(i - pos.value) > 7f) return@forEachIndexed
                    key(m.id) {
                    val d = i - pos.value
                    val ad = abs(d)
                    val c = d.coerceIn(-1f, 1f)
                    val x = if (ad <= 1f) d * first else sign(d) * (first + (ad - 1f) * step)
                    val drawable = rememberThumb(m)
                    val centre = ad < 0.5f
                    LaunchedEffect(drawable, centre) {
                        if (Build.VERSION.SDK_INT >= 28) (drawable as? AnimatedImageDrawable)?.let { if (centre) it.start() else it.stop() }
                    }
                    Box(
                        Modifier.size(coverW, coverH * 1.35f).zIndex(-ad)
                            .graphicsLayer {
                                translationX = x
                                rotationY = -60f * c
                                cameraDistance = 12f                         // default 8: a little less distortion
                                val s = 1f - 0.18f * minOf(ad, 1f); scaleX = s; scaleY = s
                                alpha = if (ad > 5f) (7f - ad) / 2f else 1f
                            }
                            .pointerInput(i) {
                                detectTapGestures(
                                    onTap = { if (i == current) onPlay(m) else go(i) },
                                    onLongPress = { if (i == current) onLongClick(m) }
                                )
                            }
                    ) {
                        if (drawable != null) AndroidView(
                            factory = { CoverView(it) },
                            update = { v -> v.drawable = drawable; v.bg = bg.toArgb() },
                            modifier = Modifier.fillMaxSize()
                        ) else Box(                                   // no thumbnail: coloured cover with initials
                            Modifier.fillMaxWidth().height(coverH).clip(RoundedCornerShape(6.dp))
                                .background(Brush.verticalGradient(systemInfo(m.system).colors)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(m.name.split(' ').mapNotNull { it.firstOrNull()?.uppercase() }.take(3).joinToString(""),
                                fontSize = 40.sp, fontWeight = FontWeight.Black, color = Color.White.copy(alpha = 0.9f))
                        }
                    }
                } }
            }
            // the middle game's name, details and actions
            modules.getOrNull(current)?.let { m ->
                val image = imageOf(m)
                Text(m.name, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val sys = systemInfo(m.system)
                    SystemIcon(sys, 22.dp, custom = iconOf(m))
                    Text("  ${sys.name}  ·  v${m.version}", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(statusText(m, image), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { onPlay(m) }) { Text(stringResource(R.string.play)) }
                    if (m.settings.isNotEmpty() || m.pack != null) OutlinedButton(onClick = { onSettings(m) }) { Text("⚙") }
                }
            }
        }
    }
}

fun systemColorsOf(system: String): List<Color> {
    val h = (system.hashCode() and 0x7fffffff) % 360
    return listOf(Color.hsv(h.toFloat(), 0.65f, 0.55f), Color.hsv(((h + 40) % 360).toFloat(), 0.75f, 0.25f))
}

@Composable
fun statusText(m: GameModule, image: Uri?): String = when {
    m.loadError != null -> stringResource(R.string.module_error)
    m.pack != null && !m.needsImage -> stringResource(R.string.from_pack)
    !m.needsImage -> stringResource(R.string.no_image_needed)
    image == null -> stringResource(R.string.pick_image, m.imageHint ?: "")
    else -> stringResource(R.string.image_ok)
}
