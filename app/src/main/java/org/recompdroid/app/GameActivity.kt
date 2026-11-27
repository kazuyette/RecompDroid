package org.recompdroid.app

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.focus.focusRequester
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File
import kotlin.math.abs

class GameActivity : ComponentActivity(), SurfaceHolder.Callback {
    companion object {
        const val EXTRA_LIB = "lib"
        const val EXTRA_ID = "id"
        const val EXTRA_URI = "uri"
        const val EXTRA_SETTINGS = "settings"
        const val EXTRA_DPAD = "dpad"
        const val EXTRA_ROTATE = "rotate"
        const val EXTRA_POINTER = "pointer"
        const val EXTRA_NAME = "name"
        const val EXTRA_SPEC = "spec"
        const val RESULT_CHANGES = "changes"   // "key=value" lines changed in the in-game menu
        const val RESULT_RESTART = "restart"   // relaunch the same game
    }

    private var pfd: ParcelFileDescriptor? = null
    // Wi-Fi drivers drop broadcast / multicast packets unless an app holds this lock: needed by the modules'
    // link play (cabinet discovery on the local network). Held only while a game runs.
    private var multicastLock: android.net.wifi.WifiManager.MulticastLock? = null
    @Volatile private var started = false
    private var holder: SurfaceHolder? = null
    private var resumed = false
    private val loading = mutableStateOf(true)
    private val perfLine = mutableStateOf("")

    // Touch and gamepad states are kept apart and merged on every change.
    private var touchButtons = 0
    private var touchSteer = 0f
    private var padButtons = 0
    private var padSteer = 0f
    private var padAccel = 0f
    private var padBrake = 0f
    private val overlayVisible = mutableStateOf(true)
    private var pointerMode = false          // RD_FLAG_POINTER: touches on the picture go to rd_pointer
    private var dpadMode = false             // RD_FLAG_DPAD: 8-way pad (shoot'em up) instead of steering

    // In-game menu and touch layout editing
    private val menuOpen = mutableStateOf(false)
    private val settingsOpen = mutableStateOf(false)
    private val editing = mutableStateOf(false)
    private val showTouch = mutableStateOf(true)
    private val showPerf = mutableStateOf(false)
    private val changes = linkedMapOf<String, String>()
    private var restart = false
    private var nextLaunchToldOnce = false
    private var rotate = false               // RD_FLAG_ROTATE: follows the phone's orientation, one touch layout per orientation
    private val layoutState = mutableStateOf<TouchLayout?>(null)
    private var layout: TouchLayout
        get() = layoutState.value!!
        set(v) { layoutState.value = v }
    private fun portrait(c: Configuration = resources.configuration) = rotate && c.orientation == Configuration.ORIENTATION_PORTRAIT
    private var gameName = ""
    private var spec = ""
    private var gameId = ""

    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        val lib = intent.getStringExtra(EXTRA_LIB)
        val id = intent.getStringExtra(EXTRA_ID)
        dpadMode = intent.getBooleanExtra(EXTRA_DPAD, false)
        pointerMode = intent.getBooleanExtra(EXTRA_POINTER, false)
        if (lib == null || id == null) { finish(); return }
        gameId = id
        gameName = intent.getStringExtra(EXTRA_NAME) ?: id
        spec = intent.getStringExtra(EXTRA_SPEC) ?: ""
        rotate = intent.getBooleanExtra(EXTRA_ROTATE, false)
        if (rotate) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER   // portrait too (rotation lock respected)
        layout = TouchLayout(this, id, dpadMode, portrait()).apply { load() }
        // Back (gesture, key or the pad's B when Android maps it to Back): menu / close menu / end editing
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    loading.value || !started -> finish()
                    editing.value -> { layout.save(); editing.value = false; openMenu() }
                    settingsOpen.value -> settingsOpen.value = false
                    menuOpen.value -> closeMenu()
                    else -> openMenu()
                }
            }
        })

        // The image is read in place through its file descriptor (no copy, no extraction).
        var gamePath: String? = null
        intent.getStringExtra(EXTRA_URI)?.let { s ->
            pfd = runCatching { contentResolver.openFileDescriptor(Uri.parse(s), "r") }.getOrNull()
            gamePath = pfd?.let { "/proc/self/fd/${it.fd}" }
            if (gamePath == null) {
                showError(getString(R.string.image_unreadable), s); return
            }
        }
        val dataDir = File(filesDir, "data/$id").apply { mkdirs() }.absolutePath
        multicastLock = runCatching {
            (applicationContext.getSystemService(android.content.Context.WIFI_SERVICE) as android.net.wifi.WifiManager)
                .createMulticastLock("RecompDroid link").apply { setReferenceCounted(false); acquire() }
        }.getOrNull()

        val reportDir = NativeHost.reportDir(this).absolutePath
        val settings = intent.getStringExtra(EXTRA_SETTINGS) ?: ""
        showTouch.value = !settings.lines().contains("rd.touch=0")
        // Link play: keep the Wi-Fi radio awake. Its power saving holds packets back for up to a few hundred ms
        // (a lag spike for a game that runs in lockstep with the other cabinet). Low-latency mode from Android 10.
        if (settings.lines().any { it.startsWith("rd.link=") }) wifiLock = runCatching {
            @Suppress("DEPRECATION")
            (applicationContext.getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager).createWifiLock(
                if (android.os.Build.VERSION.SDK_INT >= 29) android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                else android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "RecompDroid link").apply { setReferenceCounted(false); acquire() }
        }.getOrNull()
        showPerf.value = settings.lines().contains("rd.perf=1")

        // Loading a ROM set takes a few seconds: start the module off the UI thread.
        Thread {
            val ok = NativeHost.start(lib, gamePath, dataDir, reportDir, settings)
            runOnUiThread {
                if (isDestroyed) { if (ok) NativeHost.stop(); return@runOnUiThread }
                loading.value = false
                if (!ok) { showError(getString(R.string.start_failed), NativeHost.lastLog()); return@runOnUiThread }
                started = true
                holder?.let { if (it.surface.isValid) NativeHost.setSurface(it.surface) }
                NativeHost.setPaused(!resumed)
            }
        }.start()

        setContent {
            Box(
                Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
                    // Any touch brings the on-screen controls back after gamepad use.
                    awaitEachGesture {
                        awaitFirstDown(pass = PointerEventPass.Initial)
                        overlayVisible.value = true
                    }
                }
            ) {
                AndroidView(
                    factory = { ctx -> SurfaceView(ctx).apply { holder.addCallback(this@GameActivity) } },
                    modifier = Modifier.fillMaxSize()
                )
                if (pointerMode) Box(Modifier.fillMaxSize().pointerInput(Unit) {
                    // Light gun (RD_FLAG_POINTER): the first finger on the picture, as a fraction of the surface.
                    // The on-screen controls are drawn above this layer and keep their own touches.
                    awaitPointerEventScope {
                        while (true) {
                            val e = awaitPointerEvent()
                            val c = e.changes.firstOrNull() ?: continue
                            if (started && size.width > 0 && size.height > 0)
                                NativeHost.setPointer(0, c.position.x / size.width, c.position.y / size.height, c.pressed)
                        }
                    }
                })
                if (loading.value) {
                    CircularProgressIndicator(Modifier.align(Alignment.Center))
                } else if (editing.value || (overlayVisible.value && showTouch.value && !menuOpen.value)) {
                    TouchControls(layout, editing.value,
                        onButton = { bit, steer, down -> touch(bit, steer, down) },
                        onDpad = { bits -> touchDpad(bits) },
                        onMenu = { openMenu() },
                        onDoneEditing = { editing.value = false; openMenu() })
                } else if (!menuOpen.value) {
                    // touch controls hidden: a small menu button stays
                    androidx.compose.material3.TextButton(onClick = { openMenu() },
                        modifier = Modifier.align(Alignment.TopStart).safeDrawingPadding()) {
                        Text("☰", color = Color.White.copy(alpha = 0.5f), fontSize = 22.sp)
                    }
                }
                if (menuOpen.value) GameMenu()
                if (settingsOpen.value) {
                    val m = remember { GameModule("", gameId, gameName, "", "", null, 4f / 3f,
                        settings = parseSpec(spec), tabs = parseTabs(spec)) }
                    RecompDroidTheme { SettingsDialog(m, onChanged = { k, v -> settingChanged(k, v) }) { settingsOpen.value = false } }
                }
                // Module timing ("perf:" log lines), refreshed every second (development aid)
                if (showPerf.value) LaunchedEffect(Unit) {
                    while (true) {
                        kotlinx.coroutines.delay(1000)
                        if (started) NativeHost.lastLog().lineSequence().lastOrNull { it.startsWith("perf:") }
                            ?.let { perfLine.value = it.removePrefix("perf: ") }
                    }
                }
                if (showPerf.value && perfLine.value.isNotEmpty()) Text(
                    perfLine.value, color = Color.Yellow, fontSize = 11.sp,
                    modifier = Modifier.align(Alignment.TopStart).background(Color.Black.copy(alpha = 0.5f)).padding(4.dp)
                )
            }
        }
    }

    // ---------------------------------------------------------------- surface

    override fun surfaceCreated(holder: SurfaceHolder) { this.holder = holder }
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val port = portrait(newConfig)
        if (port != layout.portrait) {                 // turned: the other orientation's touch layout
            if (editing.value) layout.save()
            layout = TouchLayout(this, gameId, dpadMode, port).apply { load() }
        }
    }
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        this.holder = holder
        if (started) NativeHost.setSurface(holder.surface)
    }
    override fun surfaceDestroyed(holder: SurfaceHolder) {
        this.holder = null
        if (started) NativeHost.setSurface(null)
    }

    override fun onResume() { super.onResume(); resumed = true; if (started) NativeHost.setPaused(false) }
    override fun onPause() { resumed = false; if (started) NativeHost.setPaused(true); super.onPause() }

    private fun showError(title: String, log: String) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(log.ifBlank { "-" }.takeLast(4000))
            .setPositiveButton(R.string.copy) { _, _ ->
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("RecompDroid", log))
                Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
                finish()
            }
            .setNegativeButton(android.R.string.ok) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }
    override fun onDestroy() {
        val wasStarted = started
        if (started) { NativeHost.stop(); started = false }
        pfd?.close()
        runCatching { multicastLock?.release() }
        runCatching { wifiLock?.release() }
        super.onDestroy()
        // Games run in their own process (":game"): ending it resets every native runtime cleanly
        // (guest memory, game threads), so the next launch starts from scratch.
        if (wasStarted && isFinishing) android.os.Process.killProcess(android.os.Process.myPid())
    }

    // ---------------------------------------------------------------- input

    private fun pushInput() {
        val steer = if (abs(padSteer) > abs(touchSteer)) padSteer else touchSteer
        val buttons = touchButtons or padButtons
        val accel = maxOf(padAccel, if (buttons and NativeHost.BTN_A != 0) 1f else 0f)
        val brake = maxOf(padBrake, if (buttons and NativeHost.BTN_B != 0) 1f else 0f)
        NativeHost.setInput(buttons, steer, accel, brake, 0f)
    }

    private fun keyToButton(code: Int): Int = when (code) {
        KeyEvent.KEYCODE_DPAD_UP -> NativeHost.BTN_UP
        KeyEvent.KEYCODE_DPAD_DOWN -> NativeHost.BTN_DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> NativeHost.BTN_LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> NativeHost.BTN_RIGHT
        KeyEvent.KEYCODE_BUTTON_A -> NativeHost.BTN_A
        KeyEvent.KEYCODE_BUTTON_B -> NativeHost.BTN_B
        KeyEvent.KEYCODE_BUTTON_X -> NativeHost.BTN_X
        KeyEvent.KEYCODE_BUTTON_Y -> NativeHost.BTN_Y
        KeyEvent.KEYCODE_BUTTON_L1 -> NativeHost.BTN_L
        KeyEvent.KEYCODE_BUTTON_R1 -> NativeHost.BTN_R
        KeyEvent.KEYCODE_BUTTON_START -> NativeHost.BTN_START
        KeyEvent.KEYCODE_BUTTON_SELECT -> NativeHost.BTN_COIN
        KeyEvent.KEYCODE_BUTTON_THUMBL -> NativeHost.BTN_SERVICE
        KeyEvent.KEYCODE_BUTTON_THUMBR -> NativeHost.BTN_TEST
        else -> 0
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (menuOpen.value || settingsOpen.value || editing.value) {
            // menus with the pad: A = select, B = back (D-pad moves the focus)
            val mapped = when (event.keyCode) {
                KeyEvent.KEYCODE_BUTTON_A -> KeyEvent.KEYCODE_DPAD_CENTER
                KeyEvent.KEYCODE_BUTTON_B -> KeyEvent.KEYCODE_BACK
                else -> event.keyCode
            }
            return super.dispatchKeyEvent(if (mapped == event.keyCode) event else KeyEvent(event.action, mapped))
        }
        if (event.keyCode == KeyEvent.KEYCODE_BUTTON_MODE || event.keyCode == KeyEvent.KEYCODE_MENU) {
            if (event.action == KeyEvent.ACTION_DOWN) openMenu()
            return true
        }
        val bit = keyToButton(event.keyCode)
        if (bit == 0 || !started) return super.dispatchKeyEvent(event)
        overlayVisible.value = false
        padButtons = when (event.action) {
            KeyEvent.ACTION_DOWN -> padButtons or bit
            KeyEvent.ACTION_UP -> padButtons and bit.inv()
            else -> padButtons
        }
        val both = NativeHost.BTN_COIN or NativeHost.BTN_START     // Select + Start together: menu
        if (padButtons and both == both) { padButtons = 0; pushInput(); openMenu(); return true }
        pushInput()
        return true
    }

    // ---------------------------------------------------------------- in-game menu

    private fun openMenu() {
        if (menuOpen.value || loading.value) return
        touchButtons = 0; padButtons = 0; touchSteer = 0f; if (started) pushInput()
        menuOpen.value = true
        if (started) NativeHost.setPaused(true)
    }

    private fun closeMenu() {
        menuOpen.value = false
        if (started && resumed) NativeHost.setPaused(false)
    }

    private fun updateResult() {
        setResult(RESULT_OK, android.content.Intent()
            .putExtra(RESULT_CHANGES, changes.entries.joinToString("\n") { "${it.key}=${it.value}" })
            .putExtra(RESULT_RESTART, restart))
    }

    private fun settingChanged(key: String, value: String) {
        changes[key] = value; updateResult()
        when (key) {
            "rd.touch" -> showTouch.value = value != "0"
            "rd.perf" -> showPerf.value = value == "1"
            else -> if (!(started && NativeHost.applySetting(key, value)) && !nextLaunchToldOnce) {
                nextLaunchToldOnce = true
                Toast.makeText(this, R.string.next_launch, Toast.LENGTH_LONG).show()
            }
        }
    }

    @Composable
    private fun GameMenu() {
        val first = remember { androidx.compose.ui.focus.FocusRequester() }
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        RecompDroidTheme {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.7f)), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.width(300.dp)) {
                    Text(gameName, color = Color.White, fontSize = 22.sp, modifier = Modifier.padding(bottom = 8.dp))
                    val w = Modifier.fillMaxWidth()
                    androidx.compose.material3.Button(onClick = { closeMenu() }, modifier = w.focusRequester(first)) { Text(stringResource(R.string.menu_resume)) }
                    androidx.compose.material3.OutlinedButton(onClick = { settingsOpen.value = true }, modifier = w) { Text(stringResource(R.string.menu_settings)) }
                    androidx.compose.material3.OutlinedButton(onClick = { menuOpen.value = false; editing.value = true }, modifier = w) { Text(stringResource(R.string.menu_layout)) }
                    androidx.compose.material3.OutlinedButton(onClick = { restart = true; updateResult(); finish() }, modifier = w) { Text(stringResource(R.string.menu_restart)) }
                    androidx.compose.material3.OutlinedButton(onClick = { updateResult(); finish() }, modifier = w) { Text(stringResource(R.string.menu_quit)) }
                }
            }
        }
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        val joystick = event.source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK
        if (!joystick || event.action != MotionEvent.ACTION_MOVE || !started || menuOpen.value || settingsOpen.value || editing.value)
            return super.dispatchGenericMotionEvent(event)
        val x = event.getAxisValue(MotionEvent.AXIS_X)
        padSteer = if (abs(x) < 0.08f) 0f else x
        padAccel = maxOf(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS))
        padBrake = maxOf(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE))
        // Hat switch as D-pad
        val hx = event.getAxisValue(MotionEvent.AXIS_HAT_X)
        val hy = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
        val dpad = NativeHost.BTN_UP or NativeHost.BTN_DOWN or NativeHost.BTN_LEFT or NativeHost.BTN_RIGHT
        padButtons = (padButtons and dpad.inv()) or
            (if (hx < -0.5f) NativeHost.BTN_LEFT else 0) or (if (hx > 0.5f) NativeHost.BTN_RIGHT else 0) or
            (if (hy < -0.5f) NativeHost.BTN_UP else 0) or (if (hy > 0.5f) NativeHost.BTN_DOWN else 0)
        if (abs(x) > 0.2f || padAccel > 0.1f || padBrake > 0.1f) overlayVisible.value = false
        pushInput()
        return true
    }

    // ---------------------------------------------------------------- on-screen controls

    private fun touch(bit: Int, steer: Float, down: Boolean) {
        touchButtons = if (down) touchButtons or bit else touchButtons and bit.inv()
        if (steer != 0f) touchSteer = if (down) steer else 0f
        pushInput()
    }

    private fun touchDpad(bits: Int) {
        val dpad = NativeHost.BTN_UP or NativeHost.BTN_DOWN or NativeHost.BTN_LEFT or NativeHost.BTN_RIGHT
        val next = (touchButtons and dpad.inv()) or bits
        if (next != touchButtons) { touchButtons = next; pushInput() }
    }
}
