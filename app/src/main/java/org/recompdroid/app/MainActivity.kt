package org.recompdroid.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.launch
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class MainActivity : ComponentActivity() {
    /** .rdpack opened from another app (file manager, Quick Share...): installed by the gallery */
    private val incoming = mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        runCatching { DirectLink.init(this) }        // a Wi-Fi Direct group still up from before is picked up
        if (savedInstanceState == null) takePack(intent)
        if (savedInstanceState == null) runCatching { PackManager.removeGuests(this) }   // a Gameshare game left behind
        setContent { RecompDroidTheme { GalleryScreen(incoming) } }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); takePack(intent) }

    private fun takePack(i: Intent?) {
        incoming.value = when (i?.action) {
            Intent.ACTION_VIEW -> i.data
            @Suppress("DEPRECATION") Intent.ACTION_SEND ->
                if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableExtra(Intent.EXTRA_STREAM)
            else -> null
        } ?: return
    }

    override fun onResume() {
        super.onResume()
        DirectLink.refresh()
        // A game that crashed left a report (signal, code address, recent log): show it once.
        val f = java.io.File(NativeHost.reportDir(this), "crash.txt")
        if (!f.exists()) return
        val text = runCatching { f.readText() }.getOrDefault("")
        f.delete()
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.crashed)
            .setMessage(text.takeLast(4000))
            .setPositiveButton(R.string.copy) { _, _ ->
                getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("RecompDroid", text))
                android.widget.Toast.makeText(this, R.string.copied, android.widget.Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.ok, null)
            .show()
    }
}

@Composable
fun RecompDroidTheme(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val scheme = if (Build.VERSION.SDK_INT >= 31) dynamicDarkColorScheme(ctx) else darkColorScheme()
    MaterialTheme(colorScheme = scheme, content = content)
}

private fun gameIntent(ctx: Context, m: GameModule, image: Uri?, link: String? = null) =
    Intent(ctx, GameActivity::class.java)
        .putExtra(GameActivity.EXTRA_LIB, m.libPath)
        .putExtra(GameActivity.EXTRA_ID, m.id)
        .putExtra(GameActivity.EXTRA_NAME, m.name)
        .putExtra(GameActivity.EXTRA_DPAD, m.dpad)
        .putExtra(GameActivity.EXTRA_ROTATE, m.rotate)
        .putExtra(GameActivity.EXTRA_POINTER, m.pointer)
        .putExtra(GameActivity.EXTRA_URI, image?.toString())
        .putExtra(GameActivity.EXTRA_SPEC, m.spec)
        .putExtra(GameActivity.EXTRA_SETTINGS, mergeSettings(GamePrefs.settingsString(ctx, m), link ?: DirectLink.settings()))

/** key=value lines; a key given again later (link session: the host's game settings) replaces the earlier value. */
private fun mergeSettings(vararg parts: String): String {
    val m = LinkedHashMap<String, String>()
    parts.flatMap { it.lines() }.filter { it.indexOf('=') > 0 }.forEach { m[it.substringBefore('=')] = it }
    return m.values.joinToString("\n")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreen(incoming: MutableState<Uri?> = mutableStateOf(null)) {
    val ctx = LocalContext.current
    var modules by remember { mutableStateOf(ModuleRepository.scan(ctx)) }
    var message by remember { mutableStateOf<Pair<String, String>?>(null) }     // title, text
    var installing by remember { mutableStateOf<Long?>(null) }                   // bytes copied, null = idle
    var installedFrom by remember { mutableStateOf<Uri?>(null) }                 // offer to delete the .rdpack
    val scope = rememberCoroutineScope()
    message?.let { (t, txt) ->
        AlertDialog(onDismissRequest = { message = null; installedFrom = null },
            title = { Text(t) }, text = { Text(txt) },
            confirmButton = { TextButton(onClick = { message = null; installedFrom = null }) { Text(stringResource(android.R.string.ok)) } },
            dismissButton = installedFrom?.let { u -> {
                TextButton(onClick = {
                    val ok = runCatching { android.provider.DocumentsContract.deleteDocument(ctx.contentResolver, u) }.getOrDefault(false)
                    android.widget.Toast.makeText(ctx, if (ok) R.string.pack_deleted else R.string.pack_not_deleted, android.widget.Toast.LENGTH_LONG).show()
                    message = null; installedFrom = null
                }) { Text(stringResource(R.string.delete_pack)) }
            } })
    }
    installing?.let { b ->
        AlertDialog(onDismissRequest = {}, confirmButton = {},
            title = { Text(stringResource(R.string.installing)) },
            text = { Text("%.0f Mo".format(b / 1048576.0)) })
    }
    fun installPack(uri: Uri) {
        installing = 0L
        scope.launch {
            val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { PackManager.install(ctx, uri) { n -> if (n - (installing ?: 0) > (4 shl 20)) installing = n } }
            }
            installing = null
            modules = ModuleRepository.scan(ctx)
            r.onSuccess { p ->
                installedFrom = uri
                message = ctx.getString(R.string.installed, p.name) to ctx.getString(R.string.installed_text, p.version)
            }.onFailure { e -> message = ctx.getString(R.string.pack_error) to (e.message ?: e.toString()) }
        }
    }
    val packPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) installPack(uri) }
    LaunchedEffect(incoming.value) { incoming.value?.let { installPack(it); incoming.value = null } }
    var addMenu by remember { mutableStateOf(false) }
    var receiving by remember { mutableStateOf(false) }
    if (receiving) ReceiveDialog(onInstalled = { modules = ModuleRepository.scan(ctx) }) { receiving = false; modules = ModuleRepository.scan(ctx) }
    if (addMenu) AlertDialog(onDismissRequest = { addMenu = false },
        title = { Text(stringResource(R.string.add_title)) },
        text = { Column {
            TextButton(onClick = { addMenu = false; packPicker.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.add_from_file)) }
            TextButton(onClick = { addMenu = false; receiving = true }) { Text(stringResource(R.string.add_from_pc)) }
        } },
        confirmButton = { TextButton(onClick = { addMenu = false }) { Text(stringResource(android.R.string.cancel)) } })
    var pending by remember { mutableStateOf<GameModule?>(null) }
    var prefsVersion by remember { mutableIntStateOf(0) }
    var settingsFor by remember { mutableStateOf<GameModule?>(null) }
    var carousel by remember { mutableStateOf(GamePrefs.carousel(ctx)) }
    var linkOpen by remember { mutableStateOf(false) }
    if (linkOpen) DirectLinkDialog { linkOpen = false }
    var iconsVersion by remember { mutableIntStateOf(0) }
    var iconFor by remember { mutableStateOf<SystemInfo?>(null) }
    val iconPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val s = iconFor; iconFor = null
        if (uri != null && s != null) {
            if (SystemIcons.set(ctx, s, uri)) iconsVersion++
            else android.widget.Toast.makeText(ctx, R.string.icon_bad, android.widget.Toast.LENGTH_LONG).show()
        }
    }
    iconFor?.let { s ->
        AlertDialog(onDismissRequest = { iconFor = null },
            icon = { SystemIcon(s, 56.dp) },
            title = { Text(s.name) },
            text = { Text(stringResource(R.string.icon_text)) },
            confirmButton = { TextButton(onClick = { iconPicker.launch(arrayOf("image/*")) }) { Text(stringResource(R.string.icon_choose)) } },
            dismissButton = { Row {
                if (SystemIcons.hasUser(ctx, s)) TextButton(onClick = { SystemIcons.clear(ctx, s); iconsVersion++; iconFor = null }) {
                    Text(stringResource(R.string.icon_reset)) }
                TextButton(onClick = { iconFor = null }) { Text(stringResource(android.R.string.cancel)) }
            } })
    }
    // The game runs in its own process: settings changed in its in-game menu come back with the result and are
    // saved here (this process caches the preferences); "restart" relaunches the same game.
    var lastLaunch by remember { mutableStateOf<Pair<GameModule, Uri?>?>(null) }
    lateinit var relaunch: () -> Unit
    val gameLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (PackManager.removeGuests(ctx)) modules = ModuleRepository.scan(ctx)     // Gameshare: guest game played
        val data = r.data ?: return@rememberLauncherForActivityResult
        val m = lastLaunch?.first
        if (m != null) data.getStringExtra(GameActivity.RESULT_CHANGES)?.lines()?.forEach { l ->
            val i = l.indexOf('='); if (i > 0) GamePrefs.setSetting(ctx, m.id, l.substring(0, i), l.substring(i + 1))
        }
        prefsVersion++
        if (data.getBooleanExtra(GameActivity.RESULT_RESTART, false)) relaunch()
    }
    fun launchGame(@Suppress("UNUSED_PARAMETER") c: Context, m: GameModule, image: Uri?, link: String? = null) {
        lastLaunch = m to image
        gameLauncher.launch(gameIntent(ctx, m, image, link))
    }
    // Gameshare: host a link session of a game (A), or join one (B)
    var hostFor by remember { mutableStateOf<GameModule?>(null) }
    var joinOpen by remember { mutableStateOf(false) }
    hostFor?.let { m -> HostDialog(m, onStart = { link -> hostFor = null; launchGame(ctx, m, m.pack?.image?.let { Uri.fromFile(it) }, link) }) { hostFor = null } }
    if (joinOpen) JoinDialog(onStart = { id, link ->
        joinOpen = false; modules = ModuleRepository.scan(ctx)
        modules.firstOrNull { it.id == id }?.let { m -> launchGame(ctx, m, m.pack?.image?.let { Uri.fromFile(it) }, link) }
    }) { joinOpen = false; if (PackManager.removeGuests(ctx)) modules = ModuleRepository.scan(ctx) }
    relaunch = { lastLaunch?.let { (m, img) -> launchGame(ctx, m, img) } }
    settingsFor?.let { m -> SettingsDialog(m, onHost = if (GameShare.shareable(m)) ({ settingsFor = null; hostFor = m }) else null,
        onUninstall = m.pack?.let { p -> {
        PackManager.uninstall(p); settingsFor = null; modules = ModuleRepository.scan(ctx) } }) { settingsFor = null } }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val m = pending
        pending = null
        if (uri != null && m != null) {
            ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            GamePrefs.setImage(ctx, m.id, uri)
            prefsVersion++
            launchGame(ctx, m, uri)
        }
    }
    fun pickImage(m: GameModule) {
        pending = m
        picker.launch(arrayOf("*/*"))
    }

    Scaffold(
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { addMenu = true }) { Text("+  " + stringResource(R.string.add_game)) }
        },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    // link play without a Wi-Fi network: highlighted while a Wi-Fi Direct group is up
                    val linked = DirectLink.phase.value == DirectLink.Phase.CONNECTED
                    TextButton(onClick = { joinOpen = true }) { Text(stringResource(R.string.gs_join)) }
                    TextButton(onClick = { linkOpen = true }) {
                        Text(if (linked) "⇄ " + stringResource(R.string.link_short_on) else "⇄", fontSize = if (linked) 16.sp else 22.sp,
                            color = if (linked) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Unspecified)
                    }
                    TextButton(onClick = { carousel = !carousel; GamePrefs.setCarousel(ctx, carousel) }) {
                        Text(if (carousel) "▦" else "◫", fontSize = 22.sp)
                    }
                    Text(
                        "v${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(end = 16.dp)
                    )
                }
            )
        }
    ) { pad ->
        if (modules.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.no_modules))
            }
            return@Scaffold
        }
        fun play(m: GameModule) {
            val image = GamePrefs.image(ctx, m.id)
            when {
                m.loadError != null -> message = ctx.getString(R.string.module_error) to m.loadError
                m.pack?.image != null -> launchGame(ctx, m, Uri.fromFile(m.pack.image))
                !m.needsImage -> launchGame(ctx, m, null)
                image == null -> pickImage(m)
                else -> launchGame(ctx, m, image)
            }
        }
        val groups = remember(modules) { groupBySystem(modules) }
        val icons = remember(groups, iconsVersion) { groups.associate { (s, g) -> s.name to SystemIcons.load(ctx, s, g) } }
        val iconOf = { m: GameModule -> icons[systemInfo(m.system).name] }
        if (carousel) {
            var filter by remember { mutableStateOf(GamePrefs.systemFilter(ctx)?.takeIf { f -> groups.any { it.first.name == f } }) }
            val shown = remember(groups, filter) { groups.filter { filter == null || it.first.name == filter }.flatMap { it.second } }
            Column(Modifier.fillMaxSize().padding(pad)) {
                if (groups.size > 1) SystemBar(groups, filter, icons, onLongClick = { iconFor = it }) { f -> filter = f; GamePrefs.setSystemFilter(ctx, f) }
                key(filter) {
                    CoverFlow(
                        shown, imageOf = { m -> remember(prefsVersion) { GamePrefs.image(ctx, m.id) } },
                        onPlay = ::play, onLongClick = { m -> if (m.needsImage) pickImage(m) }, onSettings = { m -> settingsFor = m },
                        modifier = Modifier.fillMaxWidth().weight(1f), iconOf = iconOf
                    )
                }
            }
            return@Scaffold
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(170.dp),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize().padding(pad)
        ) {
            groups.forEach { (sys, games) ->
                item(key = "sys:" + sys.name, span = { GridItemSpan(maxLineSpan) }) { SystemHeader(sys, games.size, icons[sys.name]) { iconFor = sys } }
                items(games, key = { it.id }) { m ->
                    val image = remember(prefsVersion) { GamePrefs.image(ctx, m.id) }
                    GameCard(
                        m, image, icons[sys.name],
                        onClick = { play(m) },
                        onLongClick = { if (m.needsImage) pickImage(m) },
                        onSettings = { settingsFor = m }
                    )
                }
            }
        }
    }
}

/** Group header of the grid: system icon, name and number of games. */
@Composable
@OptIn(ExperimentalFoundationApi::class)
fun SystemHeader(sys: SystemInfo, count: Int, icon: androidx.compose.ui.graphics.ImageBitmap?, onLongClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().combinedClickable(onClick = {}, onLongClick = onLongClick).padding(top = 8.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically) {
        SystemIcon(sys, 36.dp, custom = icon)
        Text(sys.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 10.dp).weight(1f),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("$count", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Cover Flow system filter: "All" then one chip per system (icon + board code). */
@Composable
fun SystemBar(groups: List<Pair<SystemInfo, List<GameModule>>>, selected: String?,
              icons: Map<String, androidx.compose.ui.graphics.ImageBitmap?>, onLongClick: (SystemInfo) -> Unit,
              onSelect: (String?) -> Unit) {
    androidx.compose.foundation.lazy.LazyRow(
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            SystemChip(selected == null, onClick = { onSelect(null) }, onLongClick = {}, icon = null,
                label = stringResource(R.string.all_systems) + "  " + groups.sumOf { it.second.size })
        }
        items(groups.size) { i ->
            val (sys, games) = groups[i]
            SystemChip(selected == sys.name, onClick = { onSelect(if (selected == sys.name) null else sys.name) },
                onLongClick = { onLongClick(sys) }, icon = { SystemIcon(sys, 26.dp, custom = icons[sys.name]) },
                label = sys.name.substringAfter(' ').ifEmpty { sys.name } + "  " + games.size)
        }
    }
}

private fun systemColors(system: String): List<Color> {
    val h = (system.hashCode() and 0x7fffffff) % 360
    return listOf(Color.hsv(h.toFloat(), 0.65f, 0.55f), Color.hsv(((h + 40) % 360).toFloat(), 0.75f, 0.25f))
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GameCard(m: GameModule, image: Uri?, sysIcon: androidx.compose.ui.graphics.ImageBitmap?, onClick: () -> Unit, onLongClick: () -> Unit, onSettings: () -> Unit) {
    Card(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(4f / 3f)
                .background(Brush.verticalGradient(systemInfo(m.system).colors)),
            contentAlignment = Alignment.Center
        ) {
            if (!AnimatedThumb(m, Modifier.fillMaxSize())) Text(
                m.name.split(' ').mapNotNull { it.firstOrNull()?.uppercase() }.take(3).joinToString(""),
                fontSize = 44.sp, fontWeight = FontWeight.Black, color = Color.White.copy(alpha = 0.9f)
            )
            if (m.settings.isNotEmpty() || m.pack != null) TextButton(onClick = onSettings, modifier = Modifier.align(Alignment.TopEnd)) {
                Text("⚙", fontSize = 20.sp, color = Color.White,
                    modifier = Modifier.background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(50)).padding(horizontal = 6.dp))
            }
            SystemIcon(systemInfo(m.system), 30.dp, Modifier.align(Alignment.BottomStart).padding(6.dp), custom = sysIcon)
        }
        Column(Modifier.padding(10.dp)) {
            Text(m.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("v${m.version}", style = MaterialTheme.typography.labelSmall)
            val status = when {
                m.loadError != null -> stringResource(R.string.module_error)
                m.pack != null && !m.needsImage -> stringResource(R.string.from_pack)
                !m.needsImage -> stringResource(R.string.no_image_needed)
                image == null -> stringResource(R.string.pick_image, m.imageHint ?: "")
                else -> stringResource(R.string.image_ok)
            }
            Text(status, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        }
    }
}

/** Per-game settings: one row of choices per setting, saved at once. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun SettingsDialog(m: GameModule, onUninstall: (() -> Unit)? = null, onHost: (() -> Unit)? = null, onChanged: (String, String) -> Unit = { _, _ -> },
                   onClose: () -> Unit) {
    val ctx = LocalContext.current
    val values = remember { mutableStateMapOf<String, String>().apply { m.settings.forEach { put(it.key, GamePrefs.setting(ctx, m.id, it)) } } }
    // tabs that hold settings; settings whose prefix has no declared tab go to the first tab
    val tabs = m.tabs.filter { t -> m.settings.any { it.tab == t.prefix } }.ifEmpty { listOf(SettingsTab("", "")) }
    var tab by remember { mutableIntStateOf(0) }
    val known = tabs.map { it.prefix }.toSet()
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(android.R.string.ok)) } },
        dismissButton = onUninstall?.let { u -> { TextButton(onClick = u) { Text(stringResource(R.string.uninstall)) } } },
        title = { Text(m.name) },
        text = {
            Column {
              if (onHost != null) FilledTonalButton(onClick = onHost, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                  Text("⇄  " + stringResource(R.string.gs_host)) }
              if (tabs.size > 1) ScrollableTabRow(selectedTabIndex = tab, edgePadding = 0.dp) {
                  tabs.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t.label) }) }
              }
              Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                m.settings.filter { s -> val p = if (s.tab in known) s.tab else tabs[0].prefix; p == tabs[tab].prefix }.forEach { s ->
                    Text(s.label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        s.options.forEach { (label, v) ->
                            FilterChip(
                                selected = values[s.key] == v,
                                onClick = { values[s.key] = v; GamePrefs.setSetting(ctx, m.id, s.key, v); onChanged(s.key, v) },
                                label = { Text(label) }
                            )
                        }
                    }
                }
              }
            }
        }
    )
}

/** Animated thumbnail assets/thumbs/<id>.webp (Android 9+), looping while the card is shown. Returns false if none. */
@Composable
fun AnimatedThumb(m: GameModule, modifier: Modifier): Boolean {
    val ctx = LocalContext.current
    val drawable = remember(m.id, m.pack?.thumb) {
        if (Build.VERSION.SDK_INT < 28) null else runCatching {
            val src = m.pack?.thumb?.let { android.graphics.ImageDecoder.createSource(it) }
                ?: android.graphics.ImageDecoder.createSource(ctx.assets, "thumbs/${m.id}.webp")
            android.graphics.ImageDecoder.decodeDrawable(src)
        }.getOrNull()
    } ?: return false
    DisposableEffect(drawable) {
        if (Build.VERSION.SDK_INT >= 28) (drawable as? android.graphics.drawable.AnimatedImageDrawable)?.start()
        onDispose { if (Build.VERSION.SDK_INT >= 28) (drawable as? android.graphics.drawable.AnimatedImageDrawable)?.stop() }
    }
    androidx.compose.ui.viewinterop.AndroidView(
        factory = { c -> android.widget.ImageView(c).apply { scaleType = android.widget.ImageView.ScaleType.CENTER_CROP } },
        update = { it.setImageDrawable(drawable) },
        modifier = modifier
    )
    return true
}

/** Filter chip of the Cover Flow system bar; long press opens the system icon dialog. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SystemChip(selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit, icon: (@Composable () -> Unit)?, label: String) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        border = if (selected) null else androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Row(Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick).height(36.dp).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) { icon(); Spacer(Modifier.width(8.dp)) }
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}
