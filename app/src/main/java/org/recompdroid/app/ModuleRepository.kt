package org.recompdroid.app

import android.content.Context
import android.net.Uri
import java.io.File
import java.util.Locale

/** One choice list setting of a game (module spec line, see rd_module.h). */
data class GameSetting(val key: String, val default: String, val label: String, val options: List<Pair<String, String>>) {
    /** tab = key prefix before '/' ("video/crt" -> "video"); app settings use "rd" */
    val tab: String get() = if (key.startsWith("rd.")) "rd" else key.substringBefore('/', "")
}
/** Settings tab: key prefix and its label ("#tab|prefix|English|French" spec lines; "rd" = the app's own tab). */
data class SettingsTab(val prefix: String, val label: String)

/** Settings of the app itself, offered for every game. */
fun appSettings(fr: Boolean) = listOf(
    GameSetting("rd.touch", "1", if (fr) "Commandes tactiles" else "Touch controls",
        listOf((if (fr) "Masquées" else "Hidden") to "0", (if (fr) "Affichées" else "Shown") to "1")),
    GameSetting("rd.perf", "0", if (fr) "Mesures (en jeu)" else "Timings (in game)",
        listOf((if (fr) "Masquées" else "Hidden") to "0", (if (fr) "Affichées" else "Shown") to "1")),
)

fun parseTabs(spec: String): List<SettingsTab> {
    val fr = Locale.getDefault().language == "fr"
    return spec.lines().filter { it.startsWith("#tab|") }.mapNotNull { l ->
        val f = l.split('|'); if (f.size < 3) null else SettingsTab(f[1], if (fr && f.size > 3 && f[3].isNotBlank()) f[3] else f[2])
    } + SettingsTab("rd", if (fr) "Application" else "App")
}

fun parseSpec(spec: String): List<GameSetting> {
    val fr = Locale.getDefault().language == "fr"
    return spec.lines().filterNot { it.startsWith("#") }.mapNotNull { line ->
        val f = line.split('|')
        if (f.size < 5 || f[0].isBlank()) return@mapNotNull null
        val label = if (fr && f.size > 3 && f[3].isNotBlank()) f[3] else f[2]
        val choices = if (fr && f.size > 5 && f[5].isNotBlank()) f[5] else f[4]
        val opts = choices.split(',').mapNotNull { c ->
            val i = c.lastIndexOf('='); if (i <= 0) null else c.substring(0, i) to c.substring(i + 1)
        }
        GameSetting(f[0], f[1], label, opts)
    } + appSettings(fr)
}

data class GameModule(
    val libPath: String,
    val id: String,
    val name: String,
    val system: String,
    val version: String,
    val imageHint: String?,
    val aspect: Float,
    val settings: List<GameSetting> = emptyList(),
    val tabs: List<SettingsTab> = emptyList(),
    val pack: PackManager.Pack? = null,      // installed from a .rdpack (else built into the app)
    val dpad: Boolean = false,               // RD_FLAG_DPAD: 8-way touch pad
    val rotate: Boolean = false,             // RD_FLAG_ROTATE: follows the phone's orientation
    val pointer: Boolean = false,            // RD_FLAG_POINTER: touch on the picture = light gun
    val link: Boolean = false,               // RD_FLAG_LINK (or a "net/" setting): link play, offered by Gameshare
    val linkMax: Int = 2,                    // cabinets per link session: "#link|N" spec line (default 2)
    val loadError: String? = null,           // pack whose module could not be loaded
    val spec: String = "",                   // raw settings spec (handed to the in-game menu)
) {
    /** image picked by the user, unless the pack brings it */
    val needsImage get() = imageHint != null && pack?.image == null
}

/** Built-in modules (librd_*.so in the app) and installed packs; the host probes each one for its info. */
object ModuleRepository {
    /** Module info cache: probing loads the whole library (up to ~30 MB of game code), so the answer is kept per
     *  library file (path, size, date) and per host version; a new or changed module is probed again. */
    private const val SEP = "\u0001"
    private fun cacheKey(f: java.io.File) = "${f.length()}:${f.lastModified()}:${NativeHost.hostVersion()}"
    private fun cachedProbe(c: Context, path: String): Array<String>? {
        val f = java.io.File(path); val p = c.getSharedPreferences("probe", Context.MODE_PRIVATE)
        val key = cacheKey(f)
        p.getString(path, null)?.split(SEP)?.let { v -> if (v.size == 11 && v[0] == key) return v.drop(1).toTypedArray() }
        val a = NativeHost.probe(path) ?: return null
        if (a.size == 10) p.edit().putString(path, (listOf(key) + a.map { it ?: "" }).joinToString(SEP)).apply()
        return a
    }

    private fun probe(c: Context, path: String, pack: PackManager.Pack?): GameModule? {
        val a = cachedProbe(c, path)
        if (a == null) {
            if (pack == null) return null
            val err = NativeHost.lastLog().lines().lastOrNull { it.contains(path.substringAfterLast('/')) } ?: "?"
            return GameModule(path, pack.id, pack.name, "", pack.version, null, 4f / 3f, pack = pack, loadError = err)
        }
        return GameModule(
            libPath = path, id = a[0], name = a[1], system = a[2], version = a[3],
            imageHint = a[4].ifEmpty { null }, aspect = a[5].toFloatOrNull() ?: (4f / 3f),
            settings = parseSpec(a.getOrElse(8) { "" }), tabs = parseTabs(a.getOrElse(8) { "" }), pack = pack,
            dpad = ((a.getOrNull(9)?.toIntOrNull() ?: 0) and NativeHost.FLAG_DPAD) != 0,
            rotate = ((a.getOrNull(9)?.toIntOrNull() ?: 0) and NativeHost.FLAG_ROTATE) != 0,
            pointer = ((a.getOrNull(9)?.toIntOrNull() ?: 0) and NativeHost.FLAG_POINTER) != 0,
            link = ((a.getOrNull(9)?.toIntOrNull() ?: 0) and NativeHost.FLAG_LINK) != 0 ||
                a.getOrElse(8) { "" }.lines().any { it.startsWith("net/") },     // modules older than the flag
            linkMax = a.getOrElse(8) { "" }.lines().firstOrNull { it.startsWith("#link|") }?.substringAfter('|')?.trim()?.toIntOrNull() ?: 2,
            spec = a.getOrElse(8) { "" },
        )
    }

    fun scan(context: Context): List<GameModule> {
        val dir = File(context.applicationInfo.nativeLibraryDir)
        val builtIn = (dir.listFiles { f -> f.name.startsWith("librd_") && f.name.endsWith(".so") } ?: emptyArray())
            .mapNotNull { probe(context, it.absolutePath, null) }
        val packs = PackManager.installed(context).mapNotNull { probe(context, it.lib.absolutePath, it) }
        val packIds = packs.map { it.id }.toSet()
        return (builtIn.filter { it.id !in packIds } + packs).sortedBy { it.name.lowercase() }
    }
}

/** Remembers the game image picked for each module (no extraction: the image is read in place) and its settings. */
object GamePrefs {
    private fun prefs(c: Context) = c.getSharedPreferences("games", Context.MODE_PRIVATE)
    fun image(c: Context, id: String): Uri? = prefs(c).getString("image.$id", null)?.let(Uri::parse)
    fun setImage(c: Context, id: String, uri: Uri) = prefs(c).edit().putString("image.$id", uri.toString()).apply()
    fun carousel(c: Context) = prefs(c).getBoolean("ui.carousel", true)
    fun setCarousel(c: Context, on: Boolean) = prefs(c).edit().putBoolean("ui.carousel", on).apply()
    fun systemFilter(c: Context) = prefs(c).getString("ui.system", null)
    fun setSystemFilter(c: Context, s: String?) = prefs(c).edit().putString("ui.system", s).apply()
    fun lastGame(c: Context) = prefs(c).getString("ui.last", null)
    fun setLastGame(c: Context, id: String) = prefs(c).edit().putString("ui.last", id).apply()
    fun setting(c: Context, id: String, s: GameSetting): String = prefs(c).getString("set.$id.${s.key}", s.default) ?: s.default
    fun setSetting(c: Context, id: String, key: String, v: String) = prefs(c).edit().putString("set.$id.$key", v).apply()
    /** "key=value" lines handed to the module at start */
    fun settingsString(c: Context, m: GameModule) = m.settings.joinToString("\n") { "${it.key}=${setting(c, m.id, it)}" }
}
