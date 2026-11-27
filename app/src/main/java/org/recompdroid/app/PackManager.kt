package org.recompdroid.app

import android.content.Context
import android.net.Uri
import java.io.File
import java.util.zip.ZipInputStream

/**
 * Game packs (.rdpack): one file made by a game's PC launcher ("Generate the Android version"), holding everything
 * the phone needs. It is a zip (stored) with:
 *   manifest.ini   [pack] format=1, id, name, version, abi (module ABI), lib, thumb (optional), image (optional),
 *                  min_host (optional: lowest RecompDroid version the module needs, e.g. 0.10.0)
 *   <lib>          the game module, librd_<id>.so (arm64-v8a)
 *   <thumb>        animated WebP for the gallery card
 *   <system_icon>  optional icon of the game's system (PNG/WebP/JPG) for the gallery groups
 *   <image>        the game image (e.g. scud.zip), copied as is: the game reads it in place
 * Installed under files/packs/<id>/; the module is loaded from there (made read-only first).
 */
object PackManager {
    const val FORMAT = 1
    const val ABI = 2

    data class Pack(val dir: File, val id: String, val name: String, val version: String,
                    val lib: File, val thumb: File?, val image: File?, val systemIcon: File? = null)

    fun packsDir(c: Context) = File(c.filesDir, "packs").apply { mkdirs() }

    private fun readManifest(f: File): Map<String, String> =
        f.readLines().mapNotNull { l ->
            val i = l.indexOf('='); if (i <= 0 || l.startsWith("[") || l.startsWith(";")) null
            else l.substring(0, i).trim() to l.substring(i + 1).trim()
        }.toMap()

    private fun safeName(n: String) = n.isNotEmpty() && !n.contains("..") && !n.startsWith("/") && !n.contains('\\')

    fun installed(c: Context): List<Pack> = packsDir(c).listFiles { f -> f.isDirectory && !f.name.startsWith(".") }
        ?.mapNotNull { d -> load(d) } ?: emptyList()

    private fun load(d: File): Pack? {
        val mf = File(d, "manifest.ini"); if (!mf.exists()) return null
        val m = readManifest(mf)
        if (listOf("lib", "thumb", "image", "system_icon").any { k -> m[k]?.let { !safeName(it) || it.contains('/') } == true }) return null
        val lib = File(d, m["lib"] ?: return null); if (!lib.exists()) return null
        return Pack(d, m["id"] ?: d.name, m["name"] ?: d.name, m["version"] ?: "?", lib,
            m["thumb"]?.let { File(d, it) }?.takeIf { it.exists() },
            m["image"]?.let { File(d, it) }?.takeIf { it.exists() },
            m["system_icon"]?.let { File(d, it) }?.takeIf { it.exists() })
    }

    class InstallError(msg: String) : Exception(msg)

    /** Compares "MAJ.MIN.PAT" versions (missing or non-numeric parts count as 0). */
    fun versionCompare(a: String, b: String): Int {
        val x = a.split('.', '+', '-').map { it.toIntOrNull() ?: 0 }; val y = b.split('.', '+', '-').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) { val d = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 }); if (d != 0) return d }
        return 0
    }

    /** Installs a pack from a picked file. progress(bytes copied). Returns the pack, or throws InstallError. */
    fun install(c: Context, uri: Uri, progress: (Long) -> Unit): Pack =
        (c.contentResolver.openInputStream(uri) ?: throw InstallError("cannot read the file")).use { install(c, it, progress) }

    /** Installs a pack read from a stream (file, or sent by the PC launcher over Wi-Fi), unpacked as it arrives. */
    fun install(c: Context, raw: java.io.InputStream, progress: (Long) -> Unit): Pack = installTree(c) { tmp ->
            var copied = 0L
            run {
                ZipInputStream(raw.buffered(1 shl 20)).let { zin ->
                    val buf = ByteArray(1 shl 20)
                    while (true) {
                        val e = zin.nextEntry ?: break
                        if (e.isDirectory) continue
                        if (!safeName(e.name)) throw InstallError("bad entry ${e.name}")
                        val out = File(tmp, e.name).apply { parentFile?.mkdirs() }
                        out.outputStream().use { o ->
                            while (true) {
                                val n = zin.read(buf); if (n < 0) break
                                o.write(buf, 0, n); copied += n; progress(copied)
                            }
                        }
                    }
                }
            }
    }

    /** Installs the pack files that [fill] writes into an empty folder (zip stream, or sent by another phone). */
    @Synchronized
    fun installTree(c: Context, fill: (File) -> Unit): Pack {
        val root = packsDir(c)
        val tmp = File(root, ".install").apply { deleteRecursively(); mkdirs() }
        try {
            fill(tmp)
            val mf = File(tmp, "manifest.ini")
            if (!mf.exists()) throw InstallError("not a RecompDroid pack (no manifest.ini)")
            val m = readManifest(mf)
            if ((m["format"]?.toIntOrNull() ?: 0) != FORMAT) throw InstallError("pack format ${m["format"]}, expected $FORMAT")
            if ((m["abi"]?.toIntOrNull() ?: 0) != ABI) throw InstallError("module ABI ${m["abi"]}, this RecompDroid needs $ABI: update ${if ((m["abi"]?.toIntOrNull() ?: 0) > ABI) "RecompDroid" else "the game"}")
            m["min_host"]?.trim()?.takeIf { it.isNotEmpty() }?.let { need ->
                val have = runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull() ?: "0"
                if (versionCompare(have, need) < 0) throw InstallError("this game needs RecompDroid $need or newer (this one is $have): install the new RecompDroid first")
            }
            for (k in listOf("lib", "thumb", "image", "system_icon"))         // names in the manifest stay in the pack
                m[k]?.let { if (!safeName(it) || it.contains('/')) throw InstallError("bad $k name $it") }
            val id = m["id"]?.takeIf { it.matches(Regex("[a-z0-9_]+")) } ?: throw InstallError("bad id ${m["id"]}")
            val lib = File(tmp, m["lib"] ?: throw InstallError("no lib in manifest"))
            if (!lib.exists()) throw InstallError("missing ${m["lib"]}")
            lib.setWritable(false, false)      // dynamically loaded code must be read-only (Android 14+)
            val dest = File(root, id)
            dest.deleteRecursively()
            if (!tmp.renameTo(dest)) throw InstallError("cannot move the pack into place")
            return load(dest) ?: throw InstallError("pack unreadable after install")
        } finally {
            tmp.deleteRecursively()
        }
    }

    fun uninstall(p: Pack) { p.dir.deleteRecursively() }

    /** Guest packs: received from another phone for a link session (Gameshare), removed when the game ends. */
    fun isGuest(p: Pack) = File(p.dir, ".guest").exists()
    fun markGuest(p: Pack) { File(p.dir, ".guest").writeText("1") }
    /** Removes the guest packs; returns true if there were any. */
    fun removeGuests(c: Context): Boolean = installed(c).filter { isGuest(it) }.onEach { uninstall(it) }.isNotEmpty()
}
