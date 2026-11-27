package org.recompdroid.app

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.*

/**
 * Gameshare: phone A opens a link session of one of its games; other phones, even without the game, find the session,
 * join it, get the game from A when they do not have that version, and all start linked: A is cabinet 1 (master),
 * the guests 2, 3... in the order they joined, up to the number of cabinets the game supports ("#link|N" in the
 * module's spec, else 2). Works on any network the phones share: the home Wi-Fi, or a Wi-Fi Direct group (DirectLink).
 *
 * Discovery (UDP port 47821): a guest sends `RDGAME?`; A answers
 * `RDGAME! <tcp port> <id> <version> <phone>\t<name>\t<system>\t<players>/<max>\t<phone id>` (phone id: random,
 * made once per install). A guest that has to receive the game (it holds code that will run) asks its user first,
 * unless it was told to always accept games from that phone (trusted phone ids, 0.13.2).
 * Join (TCP, one connection per guest, kept until the start): guest `RDJOIN1 <version it has, or ->\t<phone>`;
 * A `FULL`, or `NOPACK` (same version), or `PACK <files> <bytes>` then per file `F <size> <path>` and its bytes (A's
 * installed pack as is); the guest installs it and sends `READY` (or `ERR <message>`). When A starts (its Start
 * button, or once the session is full): `START <cabinet> <cabinets> <next cabinet address, @ = A>`, then `S key=value`
 * lines (A's game and link settings, so that every cabinet runs the same race), then `GO`.
 * Each game gets the host settings rd.link=direct, rd.link.id, rd.link.count, rd.link.next (ring order), and for
 * two-phone modules rd.link.owner / rd.link.peer. A pack received this way is a guest pack: removed when the game
 * ends, unless the guest chose to keep it.
 */
object GameShare {
    const val PORT = 47821

    data class Session(val ip: String, val port: Int, val id: String, val version: String, val host: String,
                       val name: String, val system: String, val players: String = "", val hostId: String = "")

    /** This phone's id for Gameshare (random, made once) and the phones whose games are accepted without asking. */
    fun phoneId(c: Context): String { val p = c.getSharedPreferences("gameshare", Context.MODE_PRIVATE)
        return p.getString("id", null) ?: java.util.UUID.randomUUID().toString().also { p.edit().putString("id", it).apply() } }
    fun trusted(c: Context, id: String) = id.isNotEmpty() && c.getSharedPreferences("gameshare", Context.MODE_PRIVATE)
        .getStringSet("trusted", emptySet())!!.contains(id)
    fun trust(c: Context, id: String) { if (id.isEmpty()) return; val p = c.getSharedPreferences("gameshare", Context.MODE_PRIVATE)
        p.edit().putStringSet("trusted", p.getStringSet("trusted", emptySet())!! + id).apply() }

    fun phoneName(): String = DirectLink.myName.value.ifEmpty { Build.MODEL ?: "Android" }

    /** What a session start gives a phone: its cabinet, the ring and the settings to run with. */
    data class Start(val id: Int, val count: Int, val next: String, val master: String, val overrides: List<String>)

    /** Host settings for a game started by a session (then the host's own settings for the guests). */
    fun linkSettings(st: Start) = (listOf("rd.link=direct", "rd.link.id=${st.id}", "rd.link.count=${st.count}",
        "rd.link.next=${st.next}", "rd.link.owner=${if (st.id == 1) 1 else 0}", "rd.link.peer=${if (st.id == 1) st.next else st.master}")
        + st.overrides).joinToString("\n")

    /** The game can be offered: link play declared by its module, and a pack to send. */
    fun shareable(m: GameModule) = m.link && m.pack != null && !m.needsImage && m.loadError == null

    private fun readLine(i: InputStream): String {
        val b = java.io.ByteArrayOutputStream()
        while (b.size() < 4096) { val c = i.read(); if (c < 0) throw java.io.EOFException(); if (c == '\n'.code) break; b.write(c) }
        return b.toString("UTF-8").trimEnd('\r')
    }
    private fun say(o: OutputStream, t: String) { o.write((t + "\n").toByteArray()); o.flush() }

    private fun multicastLock(c: Context) = c.applicationContext.getSystemService(WifiManager::class.java)
        ?.createMulticastLock("recompdroid-gameshare")?.apply { setReferenceCounted(false); runCatching { acquire() } }

    /** Every IPv4 broadcast address of this phone's networks, 255.255.255.255 and the Wi-Fi Direct ones. */
    private fun targets(): Set<InetAddress> {
        val t = mutableSetOf<InetAddress>(InetAddress.getByName("255.255.255.255"), InetAddress.getByName("192.168.49.255"))
        runCatching {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
                .flatMap { it.interfaceAddresses }.mapNotNull { it.broadcast }.forEach { t.add(it) }
        }
        DirectLink.ownerAddress.value.takeIf { it.isNotEmpty() && DirectLink.phase.value == DirectLink.Phase.CONNECTED && !DirectLink.owner.value }
            ?.let { runCatching { t.add(InetAddress.getByName(it)) } }
        return t
    }

    // ---- host (phone A) ----

    /** A guest of the session, as the host's dialog shows it. */
    data class Player(val name: String, val ready: Boolean, val done: Long = 0, val total: Long = 0)

    private class Guest(val sock: Socket, val out: OutputStream, val name: String) {
        @Volatile var ready = false; @Volatile var done = 0L; @Volatile var total = 0L
    }

    /** Announces [m] and serves guests until [start] completes (Start button) or the session is full; then sends
     *  everyone its cabinet and returns the host's own start. [shared]: the host's game settings, given to all. */
    suspend fun host(c: Context, m: GameModule, shared: List<String>, start: CompletableDeferred<Unit>,
                     onPlayers: (List<Player>) -> Unit): Start = withContext(Dispatchers.IO) { coroutineScope {
        // all of it on IO: the start is awaited here and then written to the guests' sockets (not on the UI thread)
        val p = m.pack ?: throw IOException("not a pack")
        val max = m.linkMax.coerceIn(2, 8)
        val lock = multicastLock(c)
        val server = ServerSocket(0)
        val udp = DatagramSocket(null).apply { reuseAddress = true; broadcast = true; bind(InetSocketAddress(PORT)) }
        val guests = java.util.Collections.synchronizedList(mutableListOf<Guest>())
        fun publish() { onPlayers(synchronized(guests) { guests.map { Player(it.name, it.ready, it.done, it.total) } }) }
        val jobs = mutableListOf<Job>()
        jobs += launch(Dispatchers.IO) {                                          // discovery answers
            val buf = ByteArray(256)
            while (isActive) {
                val q = DatagramPacket(buf, buf.size)
                runCatching { udp.receive(q) }.onFailure { return@launch }
                if (String(q.data, 0, q.length).startsWith("RDGAME?")) {
                    val a = "RDGAME! ${server.localPort} ${m.id} ${m.version} ${phoneName().replace(' ', '_')}\t${m.name}\t${m.system}\t${guests.size + 1}/$max\t${phoneId(c)}\n".toByteArray()
                    runCatching { udp.send(DatagramPacket(a, a.size, q.address, q.port)) }
                }
            }
        }
        jobs += launch(Dispatchers.IO) {                                          // guests
            while (isActive) {
                val s = try { server.accept() } catch (e: IOException) { break }
                launch(Dispatchers.IO) {
                    var g: Guest? = null
                    try {
                        val inp = s.getInputStream().buffered(1 shl 16); val out = s.getOutputStream().buffered(1 shl 20)
                        val h = Regex("""RDJOIN1 (\S+)\t(.*)""").matchEntire(readLine(inp)) ?: throw IOException("bad request")
                        if (guests.size + 1 >= max || start.isCompleted) { say(out, "FULL"); throw IOException("full") }
                        g = Guest(s, out, h.groupValues[2]); guests += g; publish()
                        if (h.groupValues[1] == m.version) say(out, "NOPACK")
                        else {
                            val files = p.dir.walkTopDown().filter { it.isFile && !it.name.startsWith(".") }.toList()
                            g.total = files.sumOf { it.length() }
                            say(out, "PACK ${files.size} ${g.total}")
                            val buf = ByteArray(1 shl 20); var shown = 0L
                            for (f in files) {
                                say(out, "F ${f.length()} ${f.relativeTo(p.dir).invariantSeparatorsPath}")
                                f.inputStream().use { i -> while (true) { val n = i.read(buf); if (n < 0) break; out.write(buf, 0, n); g.done += n
                                    if (g.done - shown > (4 shl 20)) { shown = g.done; publish() } } }
                            }
                            out.flush()
                        }
                        val r = readLine(inp)
                        if (r != "READY") throw IOException(r.removePrefix("ERR "))
                        g.ready = true; publish()
                        if (guests.count { it.ready } + 1 >= max) start.complete(Unit)     // full: start now
                    } catch (e: CancellationException) { throw e
                    } catch (e: Exception) {
                        g?.let { guests -= it }; runCatching { s.close() }; publish()
                    }
                }
            }
        }
        try {
            start.await()
            runCatching { server.close() }; runCatching { udp.close() }
            val ready = synchronized(guests) { guests.filter { it.ready } }
            synchronized(guests) { guests.filter { !it.ready }.forEach { runCatching { it.sock.close() } } }
            if (ready.isEmpty()) throw IOException("no player")
            val count = ready.size + 1
            ready.forEachIndexed { k, g ->                                       // ring: 1 -> 2 -> ... -> count -> 1
                val next = if (k + 1 < ready.size) ready[k + 1].sock.inetAddress.hostAddress else "@"
                say(g.out, "START ${k + 2} $count $next")
                shared.forEach { say(g.out, "S $it") }
                say(g.out, "GO")
            }
            ready.forEach { runCatching { it.sock.close() } }
            val first = ready[0].sock.inetAddress.hostAddress ?: ""
            Start(1, count, first, "", emptyList())
        } finally {
            runCatching { server.close() }; runCatching { udp.close() }; runCatching { lock?.release() }
            synchronized(guests) { guests.forEach { runCatching { it.sock.close() } } }
            jobs.forEach { it.cancel() }
        }
    } }

    // ---- guest (phone B) ----

    /** One discovery round (about 1.2 s): the sessions that answered. */
    suspend fun discover(c: Context): List<Session> = withContext(Dispatchers.IO) {
        val lock = multicastLock(c)
        val found = linkedMapOf<String, Session>()
        DatagramSocket().use { u ->
            u.broadcast = true; u.soTimeout = 300
            val q = "RDGAME?\n".toByteArray()
            val end = System.currentTimeMillis() + 1200
            var next = 0L
            val buf = ByteArray(512)
            while (System.currentTimeMillis() < end && isActive) {
                if (System.currentTimeMillis() >= next) {
                    targets().forEach { a -> runCatching { u.send(DatagramPacket(q, q.size, a, PORT)) } }
                    next = System.currentTimeMillis() + 400
                }
                val r = DatagramPacket(buf, buf.size)
                try { u.receive(r) } catch (e: SocketTimeoutException) { continue }
                val t = String(r.data, 0, r.length, Charsets.UTF_8).trimEnd('\n')
                val m = Regex("""RDGAME! (\d+) (\S+) (\S+) (\S+)\t([^\t]*)\t?([^\t]*)\t?([^\t]*)\t?(.*)""").matchEntire(t) ?: continue
                val ip = r.address.hostAddress ?: continue
                if (NetworkInterface.getByInetAddress(r.address) != null) continue     // our own answer
                found[ip + m.groupValues[2]] = Session(ip, m.groupValues[1].toInt(), m.groupValues[2], m.groupValues[3],
                    m.groupValues[4].replace('_', ' '), m.groupValues[5], m.groupValues[6], m.groupValues[7], m.groupValues[8])
            }
        }
        runCatching { lock?.release() }
        found.values.toList()
    }

    /** Joins [s]: gets the game when needed, then waits for the host's start (as long as the host's lobby lasts). */
    suspend fun join(c: Context, s: Session, keep: Boolean, progress: (Long, Long) -> Unit, confirm: suspend (Long) -> Boolean,
                     onReady: () -> Unit): Start = withContext(Dispatchers.IO) {
        val mine = PackManager.installed(c).firstOrNull { it.id == s.id }
        Socket().use { sock ->
            sock.connect(InetSocketAddress(s.ip, s.port), 5000)
            val inp = sock.getInputStream().buffered(1 shl 20); val out = sock.getOutputStream()
            say(out, "RDJOIN1 ${mine?.version ?: "-"}\t${phoneName()}")
            sock.soTimeout = 60000
            val r = readLine(inp)
            if (r == "FULL") throw IOException("FULL")
            if (r.startsWith("PACK ")) {
                val (n, total) = r.split(' ').let { it[1].toInt() to it[2].toLong() }
                if (!trusted(c, s.hostId) && !confirm(total)) throw IOException("REFUSED")   // the host waits meanwhile
                var done = 0L
                val wasOwn = mine != null && !PackManager.isGuest(mine)
                try {
                    val p = PackManager.installTree(c) { tmp ->
                        val buf = ByteArray(1 shl 20)
                        repeat(n) {
                            val f = Regex("""F (\d+) (.+)""").matchEntire(readLine(inp)) ?: throw IOException("bad file header")
                            var left = f.groupValues[1].toLong(); val name = f.groupValues[2]
                            if (name.contains("..") || name.startsWith("/")) throw IOException("bad file name $name")
                            File(tmp, name).apply { parentFile?.mkdirs() }.outputStream().use { o ->
                                while (left > 0) {
                                    val k = inp.read(buf, 0, minOf(buf.size.toLong(), left).toInt()); if (k < 0) throw java.io.EOFException()
                                    o.write(buf, 0, k); left -= k; done += k; progress(done, total)
                                }
                            }
                        }
                    }
                    if (!keep && !wasOwn) PackManager.markGuest(p)                // a game B already owned stays
                } catch (e: Exception) { runCatching { say(out, "ERR ${e.message}") }; throw e }
            } else if (r != "NOPACK") throw IOException(r)
            say(out, "READY")
            onReady()
            sock.soTimeout = 0                                              // the host's lobby: until it starts or leaves
            val st = Regex("""START (\d+) (\d+) (\S+)""").matchEntire(readLine(inp)) ?: throw IOException("the host did not start")
            val over = mutableListOf<String>()
            while (true) { val l = readLine(inp); if (l == "GO") break; if (l.startsWith("S ")) over += l.substring(2) }
            val next = st.groupValues[3].let { if (it == "@") s.ip else it }
            Start(st.groupValues[1].toInt(), st.groupValues[2].toInt(), next, s.ip, over)
        }
    }
}

/** Phone A: session open for [m]: the players who join, then Start (or automatic once full) -> [onStart]. */
@Composable
fun HostDialog(m: GameModule, onStart: (String) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    DisposableEffect(Unit) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    var players by remember { mutableStateOf<List<GameShare.Player>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    val start = remember { CompletableDeferred<Unit>() }
    val max = m.linkMax.coerceIn(2, 8)
    LaunchedEffect(Unit) {
        val shared = GamePrefs.settingsString(ctx, m).lines().filter { it.startsWith("game/") || it.startsWith("net/") }
        runCatching { GameShare.host(ctx, m, shared, start) { players = it } }
            .onSuccess { st -> onStart(GameShare.linkSettings(st)) }
            .onFailure { if (it !is CancellationException) error = it.message ?: it.toString() }
    }
    AlertDialog(onDismissRequest = {},
        title = { Text(stringResource(R.string.gs_host_title, m.name)) },
        text = { Column {
            Text(stringResource(R.string.gs_players, players.size + 1, max), fontWeight = FontWeight.Bold)
            Text("1. " + GameShare.phoneName() + " (" + stringResource(R.string.gs_master) + ")", modifier = Modifier.padding(top = 6.dp))
            players.forEachIndexed { i, p ->
                Text("${i + 2}. ${p.name} — " + when {
                    p.ready -> stringResource(R.string.gs_ready)
                    p.total > 0 -> stringResource(R.string.gs_sending_mb, "%.0f".format(p.done / 1048576.0), "%.0f".format(p.total / 1048576.0))
                    else -> stringResource(R.string.gs_joining_short)
                })
            }
            if (players.isEmpty()) { Text(stringResource(R.string.gs_waiting, GameShare.phoneName()), modifier = Modifier.padding(top = 8.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp)) }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
        } },
        confirmButton = {
            val ready = players.count { it.ready }
            TextButton(onClick = { start.complete(Unit) }, enabled = ready > 0 && players.all { it.ready }) {
                Text(stringResource(R.string.gs_start, ready + 1)) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(android.R.string.cancel)) } })
}

/** Phone B: the sessions nearby; joining one gets the game if needed, then [onStart] (game id, link settings). */
@Composable
fun JoinDialog(onStart: (String, String) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    DisposableEffect(Unit) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    val scope = rememberCoroutineScope()
    var sessions by remember { mutableStateOf<List<GameShare.Session>>(emptyList()) }
    var joining by remember { mutableStateOf<GameShare.Session?>(null) }
    var progress by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var keep by remember { mutableStateOf(false) }
    var waiting by remember { mutableStateOf(false) }                    // in the host's lobby
    var ask by remember { mutableStateOf<Triple<GameShare.Session, Long, CompletableDeferred<Boolean>>?>(null) }
    var remember_ by remember { mutableStateOf(true) }
    ask?.let { (s, size, d) ->
        AlertDialog(onDismissRequest = {},
            title = { Text(stringResource(R.string.gs_ask_title, s.name)) },
            text = { Column {
                Text(stringResource(R.string.gs_ask_text, s.host, "%.0f".format(size / 1048576.0)))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                    Checkbox(checked = remember_, onCheckedChange = { remember_ = it })
                    Text(stringResource(R.string.gs_ask_trust, s.host))
                }
            } },
            confirmButton = { TextButton(onClick = { if (remember_) GameShare.trust(ctx, s.hostId); ask = null; d.complete(true) }) {
                Text(stringResource(R.string.recv_accept)) } },
            dismissButton = { TextButton(onClick = { ask = null; d.complete(false) }) { Text(stringResource(R.string.recv_refuse)) } })
    }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(joining) {
        while (joining == null) { sessions = runCatching { GameShare.discover(ctx) }.getOrDefault(sessions); delay(600) }
    }
    AlertDialog(onDismissRequest = {},
        title = { Text(stringResource(R.string.gs_join_title)) },
        text = { Column {
            val j = joining
            if (j != null) {
                val pr = progress
                if (pr != null) {
                    if (waiting) Text(stringResource(R.string.gs_lobby, j.host))
                    else Text(stringResource(R.string.gs_receiving, j.name, "%.0f".format(pr.first / 1048576.0), "%.0f".format(pr.second / 1048576.0)))
                    LinearProgressIndicator(progress = { if (pr.second > 0) pr.first.toFloat() / pr.second else 0f }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                } else { Text(stringResource(if (waiting) R.string.gs_lobby else R.string.gs_joining, j.host)); LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp)) }
            } else {
                if (sessions.isEmpty()) { Text(stringResource(R.string.gs_none)); LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp)) }
                sessions.forEach { s ->
                    Row(Modifier.fillMaxWidth().clickable {
                        joining = s; error = null; progress = null; waiting = false
                        scope.launch {
                            runCatching { GameShare.join(ctx, s, keep, { d, t -> if (d == t || d - (progress?.first ?: 0) > (2 shl 20)) progress = d to t },
                                { size -> val d = CompletableDeferred<Boolean>(); withContext(Dispatchers.Main) { ask = Triple(s, size, d) }; d.await() }) { waiting = true } }
                                .onSuccess { st -> onStart(s.id, GameShare.linkSettings(st)) }
                                .onFailure { if (it !is CancellationException) { error = when (it.message) { "FULL" -> ctx.getString(R.string.gs_full); "REFUSED" -> null; else -> it.message ?: it.toString() }; joining = null; waiting = false } }
                        }
                    }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        SystemIcon(systemInfo(s.system), 36.dp)
                        Column(Modifier.padding(start = 10.dp)) {
                            Text(s.name, fontWeight = FontWeight.Bold)
                            Text("📱 " + s.host + (if (GameShare.trusted(ctx, s.hostId)) "  ✓" else ""), color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold)
                            Text("v${s.version}" + (if (s.players.isNotEmpty()) " · " + s.players else ""), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                    Checkbox(checked = keep, onCheckedChange = { keep = it })
                    Text(stringResource(R.string.gs_keep))
                }
            }
            error?.let { Text(stringResource(R.string.pack_error) + " : " + it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
        } },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(android.R.string.cancel)) } })
}
