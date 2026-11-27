package org.recompdroid.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Original hardware family of a game, from the module's `system` string (rd_module_info.system).
 * Icons are original drawings of the kind of hardware (cabinet, console, handheld) with the maker's colours and a
 * short board code; no maker logo is reproduced.
 */
enum class Glyph { CABINET, CABINET_WIDE, CONSOLE, HANDHELD, TOOL }

data class SystemInfo(
    val name: String,        // full name shown in group headers ("Sega Model 3")
    val short: String,       // board code drawn in the icon ("M3")
    val maker: String,       // sort key: groups of the same maker stay together
    val glyph: Glyph,
    val colors: List<Color>, // icon background, top -> bottom
    val order: Int = 0,      // within a maker (older boards first)
)

private val SEGA = listOf(Color(0xFF1E5BD8), Color(0xFF0B2A72))
private val SNK = listOf(Color(0xFFD23030), Color(0xFF5A0E12))
private val NAMCO = listOf(Color(0xFFE0A020), Color(0xFF7A3E00))
private val CAPCOM = listOf(Color(0xFFE8C020), Color(0xFF3050A0))
private val SONY = listOf(Color(0xFF6A6F7A), Color(0xFF23262D))
private val MS = listOf(Color(0xFF3FA535), Color(0xFF14461A))
private val TOOLS = listOf(Color(0xFF7A7F8A), Color(0xFF30333A))

/** Known systems, matched by keywords (lower case, all must be present). First match wins. */
private val KNOWN: List<Pair<List<String>, SystemInfo>> = listOf(
    listOf("model 1") to SystemInfo("Sega Model 1", "M1", "sega", Glyph.CABINET, SEGA, 10),
    listOf("model 2") to SystemInfo("Sega Model 2", "M2", "sega", Glyph.CABINET, SEGA, 20),
    listOf("model 3") to SystemInfo("Sega Model 3", "M3", "sega", Glyph.CABINET, SEGA, 30),
    listOf("naomi") to SystemInfo("Sega NAOMI", "NAOMI", "sega", Glyph.CABINET, SEGA, 40),
    listOf("lindbergh") to SystemInfo("Sega Lindbergh", "LBG", "sega", Glyph.CABINET_WIDE, SEGA, 60),
    listOf("alls") to SystemInfo("Sega ALLS", "ALLS", "sega", Glyph.CABINET_WIDE, SEGA, 70),
    listOf("saturn") to SystemInfo("Sega Saturn", "SAT", "sega", Glyph.CONSOLE, SEGA, 35),
    listOf("dreamcast") to SystemInfo("Sega Dreamcast", "DC", "sega", Glyph.CONSOLE, SEGA, 45),
    listOf("hyper neo geo") to SystemInfo("SNK Hyper Neo Geo 64", "HNG64", "snk", Glyph.CABINET, SNK, 20),
    listOf("hng64") to SystemInfo("SNK Hyper Neo Geo 64", "HNG64", "snk", Glyph.CABINET, SNK, 20),
    listOf("neo geo") to SystemInfo("SNK Neo Geo", "MVS", "snk", Glyph.CABINET, SNK, 10),
    listOf("system 22") to SystemInfo("Namco System 22", "S22", "namco", Glyph.CABINET, NAMCO, 22),
    listOf("system 12") to SystemInfo("Namco System 12", "S12", "namco", Glyph.CABINET, NAMCO, 12),
    listOf("system 246") to SystemInfo("Namco System 246", "S246", "namco", Glyph.CABINET, NAMCO, 46),
    listOf("cps3") to SystemInfo("Capcom CPS-3", "CPS3", "capcom", Glyph.CABINET, CAPCOM, 30),
    listOf("cps-3") to SystemInfo("Capcom CPS-3", "CPS3", "capcom", Glyph.CABINET, CAPCOM, 30),
    listOf("psp") to SystemInfo("PlayStation Portable", "PSP", "sony", Glyph.HANDHELD, SONY, 30),
    listOf("playstation 2") to SystemInfo("PlayStation 2", "PS2", "sony", Glyph.CONSOLE, SONY, 20),
    listOf("playstation") to SystemInfo("PlayStation", "PS1", "sony", Glyph.CONSOLE, SONY, 10),
    listOf("psx") to SystemInfo("PlayStation", "PS1", "sony", Glyph.CONSOLE, SONY, 10),
    listOf("xbox 360") to SystemInfo("Xbox 360", "X360", "microsoft", Glyph.CONSOLE, MS, 20),
    listOf("recompdroid") to SystemInfo("RecompDroid", "RD", "~tools", Glyph.TOOL, TOOLS, 0),
)

private val cache = HashMap<String, SystemInfo>()

fun systemInfo(system: String): SystemInfo = cache.getOrPut(system) {
    val s = system.lowercase()
    KNOWN.firstOrNull { (keys, _) -> keys.all { it in s } }?.second?.let { k ->
        // keep the module's own wording when it adds details (e.g. "Sega ALLS (APM3)")
        if (system.isNotBlank() && system.length > k.name.length && system.startsWith(k.name.substringBefore(' '))) k.copy(name = system) else k
    } ?: run {
        val name = system.ifBlank { "?" }
        val short = name.split(' ', '-').filter { it.isNotEmpty() }.let { w ->
            if (w.size == 1) w[0].take(4).uppercase() else w.drop(1).joinToString("") { it.take(2) }.take(5).uppercase()
        }
        SystemInfo(name, short, "~" + name.substringBefore(' ').lowercase(), Glyph.CABINET, systemColorsOf(name), 0)
    }
}

/** Groups games by system: makers alphabetically (tools last), boards by age, games by name. */
fun groupBySystem(modules: List<GameModule>): List<Pair<SystemInfo, List<GameModule>>> =
    modules.groupBy { systemInfo(it.system).name }
        .map { (_, games) -> systemInfo(games[0].system) to games.sortedBy { it.name.lowercase() } }
        .sortedWith(compareBy({ it.first.maker }, { it.first.order }, { it.first.name }))

/** System icon: a rounded tile in the maker's colours with the hardware drawn in white and the board code. */
@Composable
fun SystemIcon(info: SystemInfo, size: Dp = 40.dp, modifier: Modifier = Modifier, custom: ImageBitmap? = null) {
    if (custom != null) {
        Image(custom, info.name, contentScale = ContentScale.Fit,
            modifier = modifier.size(size).clip(RoundedCornerShape(size * 0.22f)))
        return
    }
    Box(modifier.size(size), contentAlignment = Alignment.BottomCenter) {
        Canvas(Modifier.size(size)) {
            drawRoundRect(Brush.verticalGradient(info.colors), cornerRadius = CornerRadius(this.size.width * 0.22f))
            drawGlyph(info.glyph)
        }
        Text(info.short, color = Color.White, fontWeight = FontWeight.Black,
            fontSize = (size.value * (if (info.short.length > 3) 0.17f else 0.22f)).sp, lineHeight = (size.value * 0.24f).sp,
            maxLines = 1, modifier = Modifier.align(Alignment.BottomCenter))
    }
}

private fun DrawScope.drawGlyph(g: Glyph) {
    val w = size.width; val h = size.height
    val ink = Color.White
    val dim = Color.White.copy(alpha = 0.35f)
    val line = Stroke(width = w * 0.05f)
    // glyph area: top 72 % of the tile (the board code sits below)
    fun r(x: Float, y: Float, ww: Float, hh: Float, c: Color = ink, fill: Boolean = true) =
        if (fill) drawRoundRect(c, Offset(w * x, h * y), Size(w * ww, h * hh), CornerRadius(w * 0.03f))
        else drawRoundRect(c, Offset(w * x, h * y), Size(w * ww, h * hh), CornerRadius(w * 0.03f), style = line)
    when (g) {
        Glyph.CABINET, Glyph.CABINET_WIDE -> {
            val wide = g == Glyph.CABINET_WIDE
            val x0 = if (wide) 0.24f else 0.30f; val cw = 1f - 2 * x0
            // body with a slanted marquee top
            val p = Path().apply {
                moveTo(w * x0, h * 0.70f); lineTo(w * x0, h * 0.16f); lineTo(w * (x0 + cw), h * 0.10f)
                lineTo(w * (x0 + cw), h * 0.70f); close()
            }
            drawPath(p, ink, style = line)
            r(x0 + 0.04f, 0.15f, cw - 0.08f, 0.06f, dim)                 // marquee
            r(x0 + 0.05f, 0.25f, cw - 0.10f, if (wide) 0.20f else 0.22f, ink) // screen
            r(x0, 0.50f, cw, 0.05f, ink)                                  // control panel
            drawCircle(dim, w * 0.03f, Offset(w * (x0 + cw * 0.3f), h * 0.47f))  // stick
        }
        Glyph.CONSOLE -> {
            r(0.18f, 0.30f, 0.64f, 0.26f, ink, fill = false)
            r(0.26f, 0.38f, 0.22f, 0.04f, dim)
            drawCircle(ink, w * 0.04f, Offset(w * 0.68f, h * 0.43f))
        }
        Glyph.HANDHELD -> {
            r(0.12f, 0.28f, 0.76f, 0.30f, ink, fill = false)
            r(0.32f, 0.33f, 0.36f, 0.20f, ink)
            drawCircle(dim, w * 0.035f, Offset(w * 0.21f, h * 0.43f))
            drawCircle(dim, w * 0.035f, Offset(w * 0.79f, h * 0.43f))
        }
        Glyph.TOOL -> {
            // test card: colour bars in a frame
            val bars = listOf(Color.White, Color(0xFFFFE04A), Color(0xFF4AE0E0), Color(0xFF4AE04A), Color(0xFFE04AE0), Color(0xFFE04A4A))
            bars.forEachIndexed { i, c -> drawRect(c, Offset(w * (0.2f + i * 0.1f), h * 0.2f), Size(w * 0.1f, h * 0.34f)) }
            r(0.2f, 0.2f, 0.6f, 0.34f, ink, fill = false)
        }
    }
}

/**
 * Custom system icons. Priority: the icon picked on the phone (long press on a system header or chip), stored in
 * files/system_icons/<system>.img; else the first icon brought by a pack of that system (manifest `system_icon`);
 * else the drawn icon.
 */
object SystemIcons {
    private fun dir(c: android.content.Context) = java.io.File(c.filesDir, "system_icons").apply { mkdirs() }
    private fun key(sys: SystemInfo) = sys.name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "unknown" }
    fun userFile(c: android.content.Context, sys: SystemInfo) = java.io.File(dir(c), key(sys) + ".img")
    fun hasUser(c: android.content.Context, sys: SystemInfo) = userFile(c, sys).exists()
    fun set(c: android.content.Context, sys: SystemInfo, uri: android.net.Uri): Boolean = runCatching {
        val tmp = java.io.File(dir(c), ".tmp")
        c.contentResolver.openInputStream(uri)!!.use { i -> tmp.outputStream().use { i.copyTo(it) } }
        if (decode(tmp) == null) { tmp.delete(); return false }                    // not an image Android can read
        tmp.renameTo(userFile(c, sys))
    }.getOrDefault(false)
    fun clear(c: android.content.Context, sys: SystemInfo) { userFile(c, sys).delete() }
    fun load(c: android.content.Context, sys: SystemInfo, games: List<GameModule>): androidx.compose.ui.graphics.ImageBitmap? =
        (userFile(c, sys).takeIf { it.exists() } ?: games.firstNotNullOfOrNull { it.pack?.systemIcon })?.let(::decode)

    private fun decode(f: java.io.File): androidx.compose.ui.graphics.ImageBitmap? = runCatching {
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(f.path, o)
        if (o.outWidth <= 0) return null
        var s = 1; while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= 192) s *= 2   // icons are shown <= ~50 dp
        android.graphics.BitmapFactory.decodeFile(f.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = s })
            ?.asImageBitmap()
    }.getOrNull()
}
