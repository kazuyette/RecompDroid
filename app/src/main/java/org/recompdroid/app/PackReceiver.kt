package org.recompdroid.app

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.io.InputStream
import java.net.*

/**
 * Receives game packs sent by the PC launcher ("Send to the phone") over the local network, while the "Receive from
 * the PC" dialog is open.
 *
 * Discovery: the launcher broadcasts `RDPACK?` to UDP port 47820; the phone answers `RDPACK! <tcp port> <name>`.
 * Transfer (TCP, one pack per connection): launcher `RDPACK1 <size> <pc name>\t<pack name>\n`; phone `ASK\n`, then,
 * once the user accepted on the phone, `GO\n` (or `NO\n`); launcher sends the <size> bytes of the .rdpack; the phone
 * unpacks them as they arrive and answers `DONE <game name>\n` or `ERR <message>\n`.
 * Nothing is accepted without a tap on the phone, and only while this dialog is open.
 */
object PackReceiver {
    const val DISCOVERY_PORT = 47820

    class Offer(val from: String, val name: String, val size: Long)

    interface Listener {
        suspend fun offer(o: Offer): Boolean
        fun progress(done: Long, total: Long)
        fun installed(p: PackManager.Pack)
        fun failed(msg: String)
    }

    private fun readLine(i: InputStream): String {
        val b = StringBuilder()
        while (b.length < 2048) { val c = i.read(); if (c < 0) throw java.io.EOFException(); if (c == '\n'.code) break; b.append(c.toChar()) }
        return String(b.toString().toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8).trimEnd('\r')
    }

    /** Stream limited to the announced size, counting the bytes read. */
    private class Limited(val i: InputStream, val size: Long, val onRead: (Long) -> Unit) : InputStream() {
        var done = 0L
        override fun read(): Int { if (done >= size) return -1; val c = i.read(); if (c >= 0) { done++; onRead(done) }; return c }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (done >= size) return -1
            val n = i.read(b, off, minOf(len.toLong(), size - done).toInt()); if (n > 0) { done += n; onRead(done) }; return n
        }
        fun drain() { val b = ByteArray(65536); while (read(b, 0, b.size) > 0) Unit }
    }

    /** Runs until the calling coroutine is cancelled. */
    suspend fun serve(ctx: Context, l: Listener): Unit = coroutineScope {
        val wifi = ctx.applicationContext.getSystemService(WifiManager::class.java)
        val lock = wifi?.createMulticastLock("recompdroid-receive")?.apply { setReferenceCounted(false); runCatching { acquire() } }
        val server = ServerSocket(0)
        val udp = DatagramSocket(null).apply { reuseAddress = true; broadcast = true; bind(InetSocketAddress(DISCOVERY_PORT)) }
        val me = (Build.MODEL ?: "Android").replace(' ', '_')
        launch(Dispatchers.IO) {
            val buf = ByteArray(256)
            while (isActive) {
                val p = DatagramPacket(buf, buf.size)
                runCatching { udp.receive(p) }.onFailure { return@launch }
                if (String(p.data, 0, p.length).startsWith("RDPACK?")) {
                    val r = "RDPACK! ${server.localPort} $me\n".toByteArray()
                    runCatching { udp.send(DatagramPacket(r, r.size, p.address, p.port)) }
                }
            }
        }
        launch(Dispatchers.IO) {
            while (isActive) {
                val s = try { server.accept() } catch (e: java.io.IOException) { break }
                s.use {
                    val inp = s.getInputStream().buffered(1 shl 16); val out = s.getOutputStream()
                    fun say(t: String) = runCatching { out.write((t + "\n").toByteArray()); out.flush() }
                    try {
                        val h = readLine(inp)
                        val m = Regex("""RDPACK1 (\d+) ([^\t]*)\t(.*)""").matchEntire(h) ?: run { say("ERR bad request"); return@use }
                        val o = Offer(m.groupValues[2], m.groupValues[3], m.groupValues[1].toLong())
                        say("ASK")
                        if (!l.offer(o)) { say("NO"); return@use }
                        say("GO")
                        val lim = Limited(inp, o.size) { l.progress(it, o.size) }
                        val p = PackManager.install(ctx, lim) { }
                        lim.drain()
                        say("DONE ${p.name}")
                        l.installed(p)
                    } catch (e: CancellationException) { throw e
                    } catch (e: Exception) {
                        val msg = e.message ?: e.toString()
                        say("ERR $msg"); l.failed(msg)
                    }
                }
            }
        }
        // the loops above block in accept() / receive(): closing the sockets is what stops them
        try { awaitCancellation() } finally { runCatching { server.close() }; runCatching { udp.close() }; runCatching { lock?.release() } }
    }
}

/** "Receive from the PC" dialog: waits for packs sent by a PC launcher, asks before each one, installs it. */
@Composable
fun ReceiveDialog(onInstalled: () -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    DisposableEffect(Unit) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    var offer by remember { mutableStateOf<PackReceiver.Offer?>(null) }
    var answer by remember { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    var progress by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var last by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val installedText = stringResource(R.string.recv_installed)
    LaunchedEffect(Unit) {
        runCatching {
            PackReceiver.serve(ctx, object : PackReceiver.Listener {
                override suspend fun offer(o: PackReceiver.Offer): Boolean {
                    val d = CompletableDeferred<Boolean>()
                    withContext(Dispatchers.Main) { error = null; offer = o; answer = d }
                    return d.await().also { withContext(Dispatchers.Main) { offer = null; answer = null } }
                }
                override fun progress(done: Long, total: Long) {
                    if (done == total || done - (progress?.first ?: 0) > (2 shl 20)) progress = done to total
                }
                override fun installed(p: PackManager.Pack) { progress = null; last = installedText.format(p.name, p.version); onInstalled() }
                override fun failed(msg: String) { progress = null; error = msg }
            })
        }.onFailure { if (it !is CancellationException) error = it.message ?: it.toString() }
    }
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.recv_title)) },
        text = {
            Column {
                val o = offer
                when {
                    o != null -> {
                        Text(stringResource(R.string.recv_offer, o.name, o.from, "%.0f".format(o.size / 1048576.0)))
                    }
                    progress != null -> {
                        val (d, t) = progress!!
                        Text(stringResource(R.string.recv_receiving, "%.0f".format(d / 1048576.0), "%.0f".format(t / 1048576.0)))
                        LinearProgressIndicator(progress = { if (t > 0) d.toFloat() / t else 0f },
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                    }
                    else -> {
                        Text(stringResource(R.string.recv_waiting))
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                    }
                }
                last?.let { Text(it, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 10.dp), color = MaterialTheme.colorScheme.primary) }
                error?.let { Text(stringResource(R.string.pack_error) + " : " + it, modifier = Modifier.padding(top = 10.dp), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (offer != null) TextButton(onClick = { answer?.complete(true) }) { Text(stringResource(R.string.recv_accept)) }
            else TextButton(onClick = onClose, enabled = progress == null) { Text(stringResource(R.string.recv_close)) }
        },
        dismissButton = { if (offer != null) TextButton(onClick = { answer?.complete(false) }) { Text(stringResource(R.string.recv_refuse)) } }
    )
}
