package org.recompdroid.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

/**
 * Link play between two phones without a Wi-Fi network: Wi-Fi Direct (the successor of ad hoc Wi-Fi).
 *
 * One phone hosts ([host]: autonomous group owner, always 192.168.49.1 on Android), the other one joins ([join] a peer
 * found by [discover]). The group is held by this (main) process; games started while it is formed get three host
 * settings (see `rd_module.h`, "Host settings"):
 *   rd.link=direct     link play over Wi-Fi Direct
 *   rd.link.owner=1|0  this phone hosts the group (cabinet 1 / master) or joined it (cabinet 2 / slave)
 *   rd.link.peer=IP    the host's address (192.168.49.1), what the guest connects to
 * so the module needs neither a role setting nor LAN discovery (broadcasts do not reliably leave by the P2P interface).
 */
object DirectLink {
    enum class Phase { IDLE, HOSTING, SEARCHING, CONNECTING, CONNECTED }

    val phase = mutableStateOf(Phase.IDLE)
    val peers = mutableStateListOf<WifiP2pDevice>()
    val owner = mutableStateOf(false)               // this phone is the group owner (host)
    val ownerAddress = mutableStateOf("")           // group owner's IP when connected
    val peerName = mutableStateOf("")               // the other phone, when known
    val error = mutableStateOf<String?>(null)
    val myName = mutableStateOf("")

    private var mgr: WifiP2pManager? = null
    private var ch: WifiP2pManager.Channel? = null
    private var app: Context? = null

    fun permissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    fun granted(c: Context) = permissions().all { ContextCompat.checkSelfPermission(c, it) == PackageManager.PERMISSION_GRANTED }

    /** Host settings for a game started now ("" when no group). */
    fun settings(): String =
        if (phase.value == Phase.CONNECTED && ownerAddress.value.isNotEmpty())
            "rd.link=direct\nrd.link.owner=${if (owner.value) 1 else 0}\nrd.link.peer=${ownerAddress.value}"
        else ""

    private val receiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> if (granted(c)) mgr?.requestPeers(ch) { list ->
                    peers.clear(); peers.addAll(list.deviceList.sortedBy { it.deviceName })
                    if (owner.value) list.deviceList.firstOrNull { it.status == WifiP2pDevice.CONNECTED }?.let { peerName.value = it.deviceName }
                }
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> refresh()
                WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION -> {
                    @Suppress("DEPRECATION")
                    (i.getParcelableExtra<WifiP2pDevice>(WifiP2pManager.EXTRA_WIFI_P2P_DEVICE))?.let { myName.value = it.deviceName }
                }
            }
        }
    }

    /** Once, from the main activity (application context). */
    fun init(c: Context) {
        if (mgr != null) return
        app = c.applicationContext
        mgr = app!!.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager ?: return
        ch = mgr!!.initialize(app, Looper.getMainLooper()) { ch = null; phase.value = Phase.IDLE }
        val f = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
        }
        ContextCompat.registerReceiver(app!!, receiver, f, ContextCompat.RECEIVER_NOT_EXPORTED)
        refresh()
    }

    private fun fail(why: Int) {
        error.value = app?.getString(when (why) {
            WifiP2pManager.P2P_UNSUPPORTED -> R.string.link_unsupported
            WifiP2pManager.BUSY -> R.string.link_busy
            else -> R.string.link_error
        })
    }
    private fun cb(onOk: () -> Unit = {}) = object : WifiP2pManager.ActionListener {
        override fun onSuccess() = onOk()
        override fun onFailure(reason: Int) { fail(reason); if (phase.value != Phase.CONNECTED) phase.value = Phase.IDLE }
    }

    /** Group state from the framework (also after the app was restarted while a group was up). */
    @SuppressLint("MissingPermission")
    fun refresh() {
        val m = mgr ?: return
        m.requestConnectionInfo(ch) { info ->
            if (info != null && info.groupFormed) {
                owner.value = info.isGroupOwner
                ownerAddress.value = info.groupOwnerAddress?.hostAddress ?: "192.168.49.1"
                if (!granted(app!!)) { phase.value = Phase.CONNECTED; return@requestConnectionInfo }
                m.requestGroupInfo(ch) { g ->
                    val others = g?.clientList?.toList().orEmpty()
                    if (info.isGroupOwner) {
                        peerName.value = others.firstOrNull()?.deviceName ?: ""
                        // a hosted group without guest yet is "hosting", not "connected"
                        phase.value = if (others.isEmpty()) Phase.HOSTING else Phase.CONNECTED
                    } else {
                        peerName.value = g?.owner?.deviceName ?: peerName.value
                        phase.value = Phase.CONNECTED
                    }
                }
            } else if (phase.value == Phase.CONNECTED || phase.value == Phase.HOSTING) {
                phase.value = Phase.IDLE; ownerAddress.value = ""; peerName.value = ""
            }
        }
    }

    /** This phone hosts: an autonomous group, discoverable by the other phone. */
    @SuppressLint("MissingPermission")
    fun host() {
        val m = mgr ?: return fail(WifiP2pManager.P2P_UNSUPPORTED)
        error.value = null
        m.removeGroup(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() = create()
            override fun onFailure(reason: Int) = create()
        })
    }
    @SuppressLint("MissingPermission")
    private fun create() {
        val m = mgr ?: return
        m.createGroup(ch, cb {
            owner.value = true; phase.value = Phase.HOSTING
            m.discoverPeers(ch, cb())            // a group owner is easier to find while it is discovering too
        })
    }

    /** This phone joins: looks for the other one. */
    @SuppressLint("MissingPermission")
    fun discover() {
        val m = mgr ?: return fail(WifiP2pManager.P2P_UNSUPPORTED)
        error.value = null; peers.clear()
        phase.value = Phase.SEARCHING
        m.discoverPeers(ch, cb())
    }

    @SuppressLint("MissingPermission")
    fun join(d: WifiP2pDevice) {
        val m = mgr ?: return
        error.value = null
        val cfg = WifiP2pConfig().apply {
            deviceAddress = d.deviceAddress
            wps.setup = WpsInfo.PBC
            groupOwnerIntent = 0                 // the other phone stays the host
        }
        peerName.value = d.deviceName; owner.value = false
        phase.value = Phase.CONNECTING
        m.connect(ch, cfg, cb())
    }

    fun stop() {
        val m = mgr ?: return
        m.stopPeerDiscovery(ch, null)
        m.cancelConnect(ch, null)
        m.removeGroup(ch, null)
        phase.value = Phase.IDLE; ownerAddress.value = ""; peerName.value = ""; peers.clear(); error.value = null
    }
}

/** "Link play (no Wi-Fi network)" dialog: host, or find and join the other phone. */
@Composable
fun DirectLinkDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var allowed by remember { mutableStateOf(DirectLink.granted(ctx)) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        allowed = r.values.all { it }
    }
    LaunchedEffect(Unit) { DirectLink.init(ctx); if (!allowed) ask.launch(DirectLink.permissions()) else DirectLink.refresh() }
    val phase = DirectLink.phase.value
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.link_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (!allowed) {
                    Text(stringResource(R.string.link_permission))
                    TextButton(onClick = { ask.launch(DirectLink.permissions()) }) { Text(stringResource(R.string.link_allow)) }
                    return@Column
                }
                when (phase) {
                    DirectLink.Phase.IDLE -> {
                        Text(stringResource(R.string.link_intro))
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = { DirectLink.host() }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.link_host)) }
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(onClick = { DirectLink.discover() }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.link_join)) }
                    }
                    DirectLink.Phase.HOSTING -> {
                        Text(stringResource(R.string.link_hosting, DirectLink.myName.value), fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(R.string.link_hosting_help))
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))
                    }
                    DirectLink.Phase.SEARCHING, DirectLink.Phase.CONNECTING -> {
                        Text(stringResource(if (phase == DirectLink.Phase.CONNECTING) R.string.link_connecting else R.string.link_searching))
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 12.dp))
                        if (phase == DirectLink.Phase.SEARCHING) DirectLink.peers.forEach { d ->
                            Text(d.deviceName.ifEmpty { d.deviceAddress },
                                Modifier.fillMaxWidth().clickable { DirectLink.join(d) }.padding(vertical = 12.dp),
                                style = MaterialTheme.typography.titleMedium)
                        }
                    }
                    DirectLink.Phase.CONNECTED -> {
                        Text(stringResource(if (DirectLink.owner.value) R.string.link_connected_host else R.string.link_connected_guest,
                            DirectLink.peerName.value.ifEmpty { "?" }), fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(R.string.link_connected_help))
                    }
                }
                DirectLink.error.value?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 12.dp)) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.ok)) } },
        dismissButton = if (phase != DirectLink.Phase.IDLE) ({
            TextButton(onClick = { DirectLink.stop() }) { Text(stringResource(R.string.link_stop)) }
        }) else null
    )
}
