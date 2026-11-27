# Changelog

## Unreleased (next build)

## 0.15.0 - 2026-11-27
- **Ready for a public repository.** Application id and Kotlin package `org.recompdroid.app` (a new app for Android:
  install it once, then send the packs again; the old one can be uninstalled). Signing: your own key described in
  `keystore.properties` (not in git), else Android's debug key; no key or password in the repository. Personal names
  removed from the changelog; the notes for the assistant (`CLAUDE.md`) stay local.

## 0.14.0 - 2026-11-27
- **Touch as a light gun** (asked for The Lost World): new additive flag `RD_FLAG_POINTER` and optional module
  export `rd_pointer(id, x, y, down)` (rd_module.h; x / y = fractions of the game surface from the top-left corner).
  For such modules GameActivity puts a touch layer over the picture, under the on-screen controls, and passes the
  first finger to the module (`NativeHost.setPointer`). Other modules: no change (ABI stays 2).
- New module `lostworld` (The Lost World 0.1.0, Model 3 Step 1.5 gun game): `modules/lostworld/CMakeLists.txt`,
  gradle -PlwDir / -PlwRecompDir; built 2026-11-27 into the game's `release\Android` (NDK r27c). Finger on the
  picture = aim + fire, finger on the black bars = reload; the 8-way pad also moves the sight (A fire, B reload).
- Model 3 modules smoother on phones (VF3 0.5.2 fix, shared in `decomp\_kit\model3\port\m3_android.h`): scudrace 0.1.83, lemans24 0.1.12, daytona2 0.19.3, vf3 0.5.3 rebuilt 2026-11-27 into their `release\Android` (game held only for texture updates, driver warm-up, module code read at start). No host change.
- Module `virtuaracing` (Virtua Racing 1.3.8): Gameshare up to 8 phones (two: simple mode, link buffer `net/buffer` default 4 frames; ring: frames in flight), and a PC can join (its launcher) (ring mode of its link board, `#link|8`, `RD_FLAG_LINK`); built 2026-11-27 into the game's `release\Android`, pack regenerated. No host change.

## 0.13.3 - 2026-11-27
- **What was wrong:** first Gameshare test with a PC (phone host + the PC ready): "Start" failed with
  `NetworkOnMainThreadException`. The host's session ran in the dialog's coroutine (UI thread); after the Start
  button resumed it, the START lines were written to the guests' sockets from the UI thread.
- **What changes:** `GameShare.host` runs entirely on the IO dispatcher.

## 0.13.2 - 2026-11-27
Code review, the other findings (chosen with the user):
- **Pack names:** the files a manifest names (lib, thumb, image, system_icon) must stay in the pack folder (no path,
  no ".."); a pack that breaks it is refused at install and ignored at scan.
- **Gameshare on an unknown network:** a guest that has to receive a game (it holds code that will run) now asks
  "Install <game>? <phone> sends this game..." with "Always accept games from <phone>" (ticked by default). Phones
  are told apart by a random id made once per install, sent in the discovery answer; trusted ids are kept in
  "gameshare" prefs. The session list shows the host phone in evidence (📱 name, ✓ when trusted). A guest that
  already has the same version receives no code and is not asked.
- **Probe reference:** the probe always closes its own dlopen reference (dlopen counts them; a running module keeps
  its own).

## 0.13.1 - 2026-11-27
Code review (asked for), first three findings:
- **A system change restarted the running game.** Dark mode switching on its own, a language or font size change
  recreated GameActivity: the module was stopped and started again in the same process, which the recompiled
  runtimes (global state) do not survive. `configChanges` now also lists uiMode, locale, layoutDirection, fontScale,
  fontWeightAdjustment, colorMode, touchscreen, mcc, mnc: the game keeps running.
- **Sound could stop for good.** When the audio output changes (Bluetooth headset connected, headphones unplugged)
  AAudio disconnects the stream and nothing reopened it. An error callback flags it, the render thread reopens the
  stream with the same settings.
- **The gallery loaded every game library to read its card.** Each scan (start, after an install) dlopened every
  module, up to ~30 MB each, on the UI thread. The probe answers are now cached per library file (path, size, date)
  and host version (SharedPreferences "probe"); only a new or changed module is loaded.

## 0.13.0 - 2026-11-27
- **Asked for:** link play for the Model 3 games too, and as many phones as each game takes (8 at most when a game
  takes 8, never more than it takes).
- **What this version does:** Gameshare sessions take several guests: the host's dialog lists the players (receiving
  the game / ready), "Start (n players)" starts when everyone is ready, and the session starts by itself once full.
  The cabinets per session come from the module: a `#link|N` spec line (Scud Race 8, Daytona USA 2 8, Le Mans 24 4),
  else 2 (Virtua Racing). The ring order is the joining order: the host is cabinet 1, then 2, 3...; each game gets
  `rd.link.id`, `rd.link.count`, `rd.link.next` (next cabinet; the last one's is the host) besides `rd.link.owner` /
  `rd.link.peer` (`rd_module.h`). The host also sends its game and link settings (`game/...`, `net/...`), which
  replace the guest's for that race, so every cabinet runs the same one (settings given twice: the later wins).
  Discovery answers carry "players/max"; a full session answers FULL.
- **Modules (in the games' `release\Android`):** Scud Race 0.1.82, Daytona USA 2 0.19.2 and Le Mans 24 0.1.11 now
  take their link role from these settings (`_kit/model3/port/m3_android_link.h`, network buffer `net/delay`,
  2 frames by default, in a new "Link play" tab); kit netboard: next host `*` = connect back to the cabinet that
  connected (two phones paired with ⇄ only). Virtua Fighter 3 has no link play (none on its PC version either).
- **Checked:** build; the Model 3 ring on Linux (Scud Race runner: two cabinets with `*`, lockstep, linked for 5500
  frames; three cabinets, buffered). **Not checked yet:** phones (Gameshare with three or more, the Model 3 games).

## 0.12.1 - 2026-11-27
- **What was wrong:** Gameshare with Virtua Racing works on two phones (first try) but lags now and then.
- **Why:** the game runs in lockstep with the other cabinet (the slave waits for the master's frame), so any late
  packet stalls a frame; Android's Wi-Fi power saving holds packets back for tens to hundreds of ms.
- **What changes:** a game started with link settings (`rd.link=...`) holds a Wi-Fi lock while it runs: low-latency
  mode on Android 10+ (power saving off, foreground only), high-performance mode before. New permission WAKE_LOCK
  (normal, granted at install).

## 0.12.0 - 2026-11-27
- **Asked for:** Gameshare. Phone A opens a link session of a game; phone B, even without the game, finds the
  session, joins it, and A sends what B needs to start.
- **What this version does:** `GameShare.kt`. A: game settings › "Host a link game (Gameshare)" (games whose module
  sets the new `RD_FLAG_LINK`, or declares a `net/...` setting like Virtua Racing, and come from a pack). B: "Join"
  in the gallery bar lists the sessions nearby (UDP 47821 on every local broadcast address, the Wi-Fi Direct subnet
  and the group owner), taps one; when B lacks that version, A sends its installed pack file by file and B installs
  it as it arrives (`PackManager.installTree`). Then both games start linked with the host settings `rd.link=direct`,
  `rd.link.owner` (A 1, B 0) and `rd.link.peer` (the other phone). Works on the home Wi-Fi or in a Wi-Fi Direct group
  (⇄). A pack received this way is a guest pack (`.guest` in its folder): removed when B's game ends, when B cancels,
  or at the next start of the app, unless "Keep the game after playing" was ticked (a game B already owned in
  another version is replaced and kept).
- **Checked:** build. **Not checked yet:** two real phones (first game: Virtua Racing, the only module that takes
  its link role from the host settings so far; Scud Race and Daytona USA 2 run single cabinet on Android).
- **Also in this build** (game modules added by other sessions, no host change):
  - New module `vf3` (Virtua Fighter 3, Sega Model 3 Step 1.0, from `decomp\Virtua Fighter 3` 0.5.1): `modules/vf3/CMakeLists.txt`, gradle `-Pvf3Dir -Pvf3RecompDir`, check_modules.py entry; settings: display (incl. Step 1.0 / 1.5 lighting) and every test menu item (free play by default); 8-way touch pad (RD_FLAG_DPAD), pad X punch / A kick / B guard / Y escape. Module built 2026-11-26 (NDK r27c, android-26, c++_static) into the game's `release\Android`; RecompDroid app not rebuilt (no host change needed).
  - New module `lemans24` (Le Mans 24, Sega Model 3 Step 1.5, from `decomp\Le Mans 24` 0.1.9): `modules/lemans24/CMakeLists.txt`, gradle `-Plm24Dir -Plm24RecompDir`, check_modules.py entry; settings: coins (free play by default), country, difficulty, race length, continue time, sound in attract mode. Module built 2026-11-26 (NDK r27c, android-26, c++_static) into the game's `release\Android`; RecompDroid app itself not rebuilt (no host change needed).

## 0.11.0 - 2026-11-26
- **Asked for:** make sure RecompDroid stays up to date with what the game projects add.
- **What this version does:** `tools/check_modules.py` lists, for the app and every game module, whether the delivered
  APK / `librd_<id>.so` / .rdpack are older than their sources (game project + decomp kit, read from the modules'
  CMakeLists) or than the game's VERSION, and prints the pending "Unreleased" entries; exit code 1 when something is
  out of date. Packs may declare `min_host` (lowest RecompDroid version they need: kit launcher `[android]
  min_host=`, `make_rdpack.py --min-host`); an older RecompDroid refuses them with "install the new RecompDroid
  first". The folder is now a git repository (first commit: 0.10.0 as found). CLAUDE.md: the rules for parallel
  sessions.
- **Found by the first run:** the Scud Race and Daytona USA 2 modules in their `release\Android` are from 2026-11-24
  (0.1.77 / 0.16.1) while the games are at 0.1.81 / 0.19.1 with the Model 3 code moved into the kit (entry below).
- **Modules rebuilt the same day** (`librd_scudrace.so` Scud Race 0.1.81, `librd_daytona2.so` Daytona USA 2 0.19.1,
  in the games' `release\Android`, packs regenerated with them): recompiled code regenerated with the games'
  `tools/recomp/regen.sh` (identical .cpp, new `m3_game_sys.h`), Model 3 code from `decomp\_kit\model3`. Was pending:
  Modules `scudrace` and `daytona2`: their CMakeLists take the Model 3 code now shared in `decomp\_kit\model3` (scene walker, software rasterizer, tile generator, sound, link board) and add it to the include path (Scud Race 0.1.78, Daytona USA 2 0.17.0). Since Scud Race 0.1.79 / Daytona USA 2 0.18.0 the GPU backend and HD textures (`r3d/r3d_gl.c`, `r3d/r3d_hd.c`) come from the kit too. Regenerate the recompiled code with the games' `tools/recomp/regen.sh` (it now writes `m3_game_sys.h`); an older output still builds. Since Scud Race 0.1.80 / Daytona USA 2 0.19.0 the ROM zip reader (`port/m3_zip.c`) and the texture RAM upload (`runtime/m3_texram.c`) come from the kit as well. Not built yet.

## 0.10.0 - 2026-11-26
- **Asked for:** link play between two phones without a Wi-Fi network (ad hoc).
- **What this version does:** Android has no ad hoc Wi-Fi without root; its successor, Wi-Fi Direct, is used. The new
  ⇄ button of the gallery opens "Link play without a network" (`DirectLink.kt`): one phone hosts (autonomous group
  owner, always 192.168.49.1), the other one looks for it and joins (tap its name, accept the invitation if asked).
  While the group is up the button reads "⇄ duo", and games get three host settings (`rd_module.h`, "Host settings"):
  `rd.link=direct`, `rd.link.owner=1|0` and `rd.link.peer=<host IP>`; the module takes its link role from them and the
  slave connects to the host directly (LAN broadcasts do not reliably leave by the Wi-Fi Direct interface). The group
  is held by the app's main process until "Disconnect" or Wi-Fi off. New permissions: CHANGE_WIFI_STATE,
  NEARBY_WIFI_DEVICES (Android 13+, never used for location), ACCESS_FINE_LOCATION up to Android 12 (needed by Wi-Fi
  Direct discovery there, with location turned on). `rd_module.h` also gets `rd_setting_str` (text settings). ABI
  stays 2. First module using it: Virtua Racing 1.3.3.
- **Checked:** build; the module side with two instances on Linux given the host settings (master / slave over
  127.0.0.1: "relie : borne 1/2 sur 2" at frame ~235). **Not checked yet:** two real phones (Wi-Fi Direct itself).

## 0.9.0 - 2026-11-25
- **Asked for:** send the pack made on the PC to the phone and install it without copying files by hand.
- **What this version does:** "+ Add a game" now offers "From a .rdpack file" or "Receive from the PC (Wi-Fi)". The
  receive dialog (`PackReceiver.kt`) answers the launcher's UDP broadcast on port 47820, asks before each pack
  (name, size, sending PC) and unpacks it as it arrives (`PackManager.install(InputStream)`, no temporary copy of the
  .rdpack); the screen stays on while it is open. Kit launcher: "Generate the Android version" opens a menu, "Make the
  .rdpack file" or "Make it and send it to the phone (Wi-Fi)"; `tools/send_rdpack.py` does the same from a script.
  Also: .rdpack files open directly in RecompDroid (file manager, Quick Share, "Share"): VIEW / SEND intent filters
  (generic binary / zip types, `.rdpack` path pattern), `launchMode="singleTask"`; a file that is not a pack is
  refused at install. Nothing is installed without a tap on the phone, and only while the dialog is open.

## 0.8.1 - 2026-11-25
- **Asked for:** use his own system icons, chosen on the phone and brought by the packs.
- **What this version does:** long press on a system header (grid) or chip (Cover Flow) opens the icon dialog:
  "Choose a picture" (PNG / WebP / JPG, copied to `files/system_icons/<system>.img`, checked to decode) or "Original
  icon". Packs may carry one: manifest key `system_icon=system_icon.<ext>` (kit launcher `[android] system_icon=`,
  `tools/make_rdpack.py --system-icon`); still format 1, older RecompDroid versions ignore it. Priority: picked on
  the phone, then the first pack of that system bringing one, then the drawn icon. The Cover Flow chips are now
  plain surfaces (Material chips do not take a long press).

## 0.8.0 - 2026-11-25
- **Asked for:** group the installed games by the system they originally ran on, with the matching icon.
- **What this version does:** `Systems.kt` maps the module's `system` string to a family (name, board code, maker,
  hardware kind, colours). Icons are original drawings (arcade cabinet, wide cabinet, console, handheld, test card)
  in the maker's colours with the board code (M1, M3, HNG64, ALLS...); no maker logo is reproduced. Unknown systems
  get a cabinet with a code derived from the name. Grid: one section per system (icon, name, game count), makers
  alphabetically, older boards first. Cover Flow: games in the same order, plus a row of system chips on top
  (All / one per system) that filters the covers; the choice is remembered (`ui.system`). The card badge and the
  Cover Flow details line show the system icon.

## 0.7.1 - 2026-11-24
- **Asked for:** Senjin Aleste: a strip of old picture at the left edge with the bezels on, and the game should
  turn upright (TATE) when the phone is held vertically.
- **What was wrong:** for `RD_FLAG_GL` modules the host only sets the letterbox viewport, nothing clears the rest of
  the surface, so the bars kept whatever the buffers held before. The activity was locked to landscape.
- **What this version does:** two additive flags (ABI stays 2). `RD_FLAG_ROTATE`: the game activity follows the
  phone (`fullUser`, the rotation lock is respected) and the touch controls keep one layout per orientation
  (`touch_<id>` and `touch_<id>_portrait`, with portrait defaults in the bottom part of the screen).
  `RD_FLAG_FILL` (with `RD_FLAG_GL`): `frame()` gets a viewport covering the whole surface and the module lays out
  and clears it itself. Senjin Aleste 0.7.3 sets both: playfield upright at the top in portrait, edges cleared.

## 0.7.0 - 2026-11-24
- **Asked for:** an in-game menu, then touch controls he can arrange.
- **In-game menu:** opened with Back (gesture or key), the ☰ touch button, the pad's Select + Start or Mode / Menu;
  the game pauses. Resume, Settings (same tabs as the gallery's; display settings apply at once in games that export
  `rd_setting_changed`, others say "at the next launch"), Arrange touch controls, Restart (relaunches the game with
  the new settings), Quit. Pad: D-pad moves, A selects, B goes back. Changes made in the game come back to the
  gallery with the activity result (the game runs in its own process, the gallery caches the preferences).
- **Touch controls:** one absolute layout per game (positions as fractions of the play area, size, opacity), saved
  in the game process's own preferences (`touch_<id>`). Edit mode from the menu: drag to move, tap to select, size
  − / + (selected control or all), opacity − / +, Reset, Done. Racing and 8-way pad (RD_FLAG_DPAD) defaults as in
  0.6.3, plus ☰. With the touch controls hidden, a small ☰ stays at the top left.
- **Module API (no ABI change):** optional export `int rd_setting_changed(const char *key, const char *value)`
  looked up with `dlsym`, called from the in-game menu; 1 = applied now, 0 = next launch. Scud Race 0.1.77 and
  Daytona USA 2 0.16.1 apply resolution, anti-aliasing, texture filtering and CRT filter at once.

## 0.6.3 - 2026-11-23
- **Asked for:** Senjin Aleste on Android (a vertical shoot'em up): the touch controls were made for racing
  (left / right only).
- **What this version does:** modules can set `RD_FLAG_DPAD` in `rd_module_info.flags` (additive, ABI stays 2): the
  touch controls then show an 8-way pad on the left (direction followed while the finger slides, diagonals,
  dead zone in the middle) and A (large) B X Y on the right, Coin / Start at the top. `probe` returns the flags as a
  10th field. Senjin Aleste module wired in (`modules/senjin`, gradle `-PsenjinDir -PsenjinGenDir -PsenjinFfmpegDir
  -PsenjinFreetypeDir`; the game's files come in its .rdpack under `game/`, no image to pick).

## 0.6.2 - 2026-11-23
- **Asked for:** link play (Wi-Fi / network) for the games that have it, starting with Virtua Racing.
- **What was wrong:** the app had no network permission, so a module could not open a socket at all.
- **What this version does:** network permissions (`INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`,
  `CHANGE_WIFI_MULTICAST_STATE`), and the game screen holds a Wi-Fi multicast lock while a game runs, so broadcast
  packets used to find the other cabinet on the local network are not dropped by the Wi-Fi driver. No ABI change.
  Virtua Racing module (`librd_virtuaracing.so`, built from `decomp\VirtuaRacing` with `-PvrDir=`) listed in the README.
- **Build fix:** `CoverFlow.kt` returned from inside the composable `key()` block (`return@key`); the Kotlin 2.1.21
  compiler turns that into a marker class R8 refuses to dex (`$$$$$NON_LOCAL_RETURN$$$$$`), so `assembleRelease`
  failed. Far covers are now skipped before `key()` (`return@forEachIndexed`); same behaviour.

## 0.6.1 - 2026-11-23
- **What was wrong:** the user meant a Cover Flow by "carousel", not the paged carousel of 0.6.0.
- **What this version does:** Cover Flow gallery (default; ▦ / ◫ still switches to the grid): the chosen game faces
  the player in the middle, the others stand turned 60° on each side, packed and overlapping, each with its mirror
  image fading into the floor (`CoverView`: picture + reflection in one view, so the animated thumbnail keeps playing).
  Only the middle cover is animated. Swipe / fling with snapping, tap a side cover to bring it in, tap the middle one
  or "Play" to play; name, system, version and status below. Gamepad / keyboard as in 0.6.0.

## 0.6.0 - 2026-11-23
- **Asked for:** the game thumbnails as a carousel.
- **What this version does:** carousel view (default): the chosen game in the middle with its animated thumbnail,
  its neighbours peeking smaller and dimmed, dots below. Swipe, tap a neighbour to bring it in, tap the middle one
  to play. Gamepad / keyboard: left / right or L / R to move, A / Enter / Start to play, Y / Menu for the settings.
  The last game shown is remembered. The top bar button (▦ / ◫) switches between carousel and grid.

## 0.5.0 - 2026-11-23
- **Asked for:** the Android version of a game is made by the user from the game's PC launcher ("Generate the
  Android version"): one file, copied to the phone, opened in RecompDroid, and everything installs.
- **What this version does:**
  - RecompDroid holds no game any more (only the test module): games come as `.rdpack` files, a stored zip with
    `manifest.ini` (format 1, id, name, version, module ABI, files), the module `librd_<id>.so`, the animated
    thumbnail and the game image copied as is (no extraction).
  - "Add a game" button: installs a pack into the app's storage (progress shown), checks format and module ABI,
    makes the module read-only (dynamic code rule of Android 14), then offers to delete the `.rdpack` file.
    Uninstall from the game's settings. A pack whose module cannot be loaded still shows, with the loader's error.
  - Game modules are still built by this project's CMake but left out of the APK; `tools/make_rdpack.py` writes a
    pack (same layout the kit launcher will write).
- **To verify on the phone:** loading a module from the app's storage instead of the APK (allowed for apps as far as
  known, not yet tried on the Fold) [to verify].

## 0.4.2 - 2026-11-23
- **Asked for:** an animated thumbnail for each game.
- **What this version does:** game cards are 4:3 with a looping animated thumbnail, `assets/thumbs/<module id>.webp`
  (Android 9+; the coloured placeholder stays for games without one). Scud Race: 12 s of the attract race demo
  (frames 4800-5490, every 4th) rendered by the port itself (headless runner, desktop GL, real scud.zip), 320x240,
  2.8 MB. New `tools/make_thumbnail.py` (frames -> animated WebP). Thumbnails are pictures of the games: listed in
  `.gitignore`.

## 0.4.1 - 2026-11-23
- **Asked for:** the game's own settings (free play...) in a tab.
- **What this version does:** settings dialog with tabs. A module groups its keys by prefix and names the tabs with
  `#tab|prefix|English|French` spec lines; the app's own settings are in the "Application" tab. Scud Race 0.1.75:
  "Display" and "Game" tabs; Game = coins / credits (free play by default), difficulty, game mode, country, cabinet
  type, sound in attract mode, written into the cabinet memory at each start.

## 0.4.0 - 2026-11-23
- **What was wrong:** Scud Race ran at 29 fps in the attract (timing line: game 9 ms, board 17 ms CPU,
  GPU 19 ms at 992x768 MSAA 4x): the GPU was over the 17.4 ms frame and the board drawing waited for it.
- **What this version does:**
  - Per-game settings in the gallery (gear on the card), saved per game and handed to the module at start.
    Module ABI 2: `rd_module_info.settings` (spec: `key|default|EN label|FR label|EN choices|FR choices`) and
    `rd_host_api.settings` ("key=value" lines, `rd_setting_int()` helper).
  - App settings for every game: touch controls shown / hidden, timing line shown / hidden (hidden by default).
  - Scud Race 0.1.74 settings: resolution (original 496x384 by default, 2x, 3x), anti-aliasing (off, 2x by default
    - phone screens are dense enough, the user -, 4x), texture filtering (pixels, smooth by default, smooth+), CRT filter
    (off, light by default, medium, strong).

## 0.3.3 - 2026-11-22
- **What was wrong:** smooth since 0.3.2, with short stutters now and then .
- **Changes:** the host asks the display for the module's refresh rate (`ANativeWindow_setFrameRate`, 57.524 Hz for
  Scud Race, Android 11+), so the panel can pick a matching mode instead of showing frames alternately for one and two
  refreshes [hypothesis for part of the stutter]. The timing line (Scud Race 0.1.73) now counts hitches (a board frame
  more than 1.5 frames after the previous one) and splits the worst frame of each 2 s: game code, board drawing,
  wait, texture uploads (time, whole-atlas uploads).

## 0.3.2 - 2026-11-22
- **What was wrong:** Scud Race 3D shows (0.3.1) but the game is not smooth on the Fold 6 .
- **How it is being found:** timing line shown in game (top left, yellow): frames per second, game code per frame,
  board drawing (CPU), GPU time, present, wait for the game, board size. Same line in `log.txt` every 2 s.
- **Changes (Scud Race 0.1.72):** lighter phone defaults (board at most 2x = 992x768 instead of 3x, anisotropic taps
  2 instead of 8; MSAA 4x and CRT kept); game and render threads kept off the slowest CPU cluster; Android performance
  hint session with the 17.4 ms frame target (Android 13+).

## 0.3.1 - 2026-11-22
- **What was wrong:** with 0.3.0 only the 2D layers showed on the Fold 6, no 3D .
- **How it was found:** the main shader has three samplers of different types (uTex usampler2D, uHD sampler2DArray,
  uShM sampler2D); uShM was only given its own unit when car shadows are on, so it stayed on unit 0 with uTex. OpenGL ES
  makes that a draw-time error (INVALID_OPERATION) and Adreno drops every 3D draw; Mesa and desktop drivers let it pass,
  which is why the headless ES test looked right.
- **What fixes it:** Scud Race 0.1.71 puts each sampler on its own unit when the renderer is created. GL errors met
  while drawing the board now go to the log (first 10).

## 0.3.0 - 2026-11-22
- **What was missing:** Scud Race used the software renderer (no CRT filter, no MSAA, 3D on the CPU).
- **What this version does:** Scud Race 0.1.70 draws with the PC's GPU renderer on OpenGL ES 3 (`r3d_gl.c` built with
  `R3D_GLES`), at up to 3x the board resolution with 4x MSAA, and shows the picture through the kit CRT filter
  (`kit_crt_geom.c` with `KIT_GLES`, light level for now). The module is a GL module (`RD_FLAG_GL`); the software
  renderer stays as a fallback if the GPU renderer cannot start (logged).
- **Checked:** every shader of `r3d_gl.c` and `kit_crt_geom.c` compiles and links as GLSL ES 3.00 (Mesa); the headless
  runner on an ES 3.0 context gives pictures identical to the desktop GL backend, pixel for pixel, at frames
  300-1500 of the attract (2D layers and the 3D car). On the phone [to verify].
- Build: `-PkitDir=<decomp>/_kit` (default: next to the Scud Race folder).

## 0.2.2 - 2026-11-22
- **What was wrong:** Scud Race stopped at "ROM set: cannot open /proc/self/fd/116 as a zip file" (0.2.1 log).
- **How it was found:** the start log of 0.2.1. Android refuses to reopen a picked file by its /proc/self/fd name
  when it lies outside the app (scoped storage); only the descriptor itself is readable.
- **What fixes it:** Scud Race 0.1.69 reads the zip through the descriptor (dup, from offset 0, also when not
  seekable), and the error now says why a zip cannot be read. `rd_module.h` documents this for every module.

## 0.2.1 - 2026-11-22
- **What was wrong:** Scud Race did not start on the Fold 6 (0.2.0) and the app said nothing about why; the
  module was also started on the UI thread (a ROM set takes seconds to read: black screen, risk of "app not responding").
- **How it was found:** report; no adb on hand, so the app has to tell.
- **What this version does:**
  - A failed start shows the host and module log in a dialog (Copy button).
  - Crash report: a fatal signal writes `crash.txt` (signal, fault address, code address as library + offset, recent
    log); the gallery shows it at the next start. Full log of each run in `log.txt`. Both in
    `Android/data/<app id>/files/` (readable from the PC over USB).
  - The module starts on a background thread with a progress indicator.
  - Native heap pointer tagging off (`allowNativeHeapPointerTagging=false`): recompiled runtimes may not expect tagged heap pointers [precaution, not shown to be the cause].

## 0.2.0 - 2026-11-22
- **What was missing:** no real game in the app yet.
- **How it was found:** next step after 0.1.0 (Scud Race chosen as the first module).
- **What this version does:**
  - Scud Race module `librd_scudrace.so` (Scud Race port 0.1.67): the recompiled PowerPC code, runtime, Real3D
    software renderer, 2D layers, DSB music and sound board, built for arm64 from the decomp project
    (`src/port/main_android.cpp` in the Scud Race project). The recompiled code was checked on arm64 (qemu):
    guest RAM bit-identical to the x86-64 build at frames 500 / 1000 / 1500 of the attract.
  - Games run in their own process (`:game`), ended when the game is closed: native runtimes start clean each time.
  - AAudio buffer of 4 bursts (sound boards are mixed in the callback).
  - On-screen L / R buttons (Scud Race: gear down / up).
  - CMake builds game modules only when their sources are given (`-PscudDir`, `-PscudRecompDir`, `-PsimdeDir`).

## 0.1.0 - 2026-11-22
- **What was missing:** no common way to run the Android recompilations; each port would have needed its own APK.
- **How it was found:** project kickoff (RecompDroid goal: one app for every recomp).
- **What this version does:**
  - Host app (Kotlin + Jetpack Compose) with a game gallery (adaptive grid, Galaxy Z Fold folded/unfolded).
  - Native host `librecompdroid_host.so`: loads `librd_<id>.so` modules with `dlopen`, EGL/GLES3 render thread,
    frame pacing at the module refresh rate, AAudio stereo s16 output, surface hand-over on background/resume.
  - Module ABI v1 (`rd_module.h`): info, init/frame/audio/pause/shutdown, software (`present_rgba`) or GL path.
  - Input: gamepad (buttons, sticks, triggers, hat) and on-screen controls (steer, A/B, X/Y, Coin, Start).
  - Game images picked with the Android file picker and read in place (`/proc/self/fd/N`), never extracted.
  - `librd_testpattern.so` test module (496x384 @ 57.524 Hz, input display, tone).
  - Shared dev signing key so builds from any machine update each other.
