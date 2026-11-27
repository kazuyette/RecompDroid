# RecompDroid

One Android app to launch every native recompilation (Scud Race, Daytona USA 2, ...).

Version: see `VERSION` (single source of truth; shown in the gallery title bar and in the APK).

## How it works

```
RecompDroid.apk
├── Kotlin/Compose UI        gallery, file picker, on-screen controls, gamepad
├── librecompdroid_host.so   JNI host: dlopen, EGL/GLES3, frame pacing, AAudio
└── librd_<id>.so ...        one module per game, ABI in rd_module.h
```

* A module exports `rd_get_module()` and returns an `rd_module` (see `app/src/main/cpp/include/rd_module.h`).
* The app lists `librd_*.so` in its native library dir, probes each one, and shows a card per game.
* The game image is chosen once with the Android file picker (persisted), then read in place:
  the module gets a readable path in `host->game_path`. Nothing is extracted.
* Per-module writable folder (NVRAM, EEPROM, saves): `host->data_dir`.
* Rendering: either upload an RGBA frame with `host->present_rgba()` (host scales it, 4:3 letterbox)
  or set `RD_FLAG_GL` and draw with GLES3 directly.

## Adding a game module

1. Put the port sources under `app/src/main/cpp/modules/<id>/` (or point CMake at the decomp project).
2. Add to `app/src/main/cpp/CMakeLists.txt`:
   `add_library(rd_<id> SHARED ...)` - the `rd_` prefix is what makes the app find it.
3. Implement `rd_get_module()`; no HLE in a final module (same rule as the PC ports).

## Game packs (.rdpack)

RecompDroid ships no game. Each game is installed from a `.rdpack` file made on the PC by the game's launcher
("Generate the Android version", written to `release\Android\`), copied to the phone and opened with **Add a game**.
A pack is a stored zip: `manifest.ini` (`[pack]` format=1, id, name, version, abi, lib, thumb, system_icon, image), the module
`librd_<id>.so` (arm64-v8a), `thumb.webp`, an optional `system_icon.<png|webp|jpg>` (icon of the game's system in the
gallery groups, unless one was picked on the phone) and the game image as is. `tools/make_rdpack.py` writes the same layout.
Getting a pack onto the phone: copy it and open it (file manager, Quick Share: RecompDroid opens `.rdpack` files), or
over Wi-Fi: RecompDroid "Add a game > Receive from the PC", then the launcher's "Generate the Android version > Make it
and send it to the phone" (or `tools/send_rdpack.py <pack>`). Discovery: UDP broadcast `RDPACK?` on port 47820, answer
`RDPACK! <tcp port> <name>`; transfer and confirmation on the phone over TCP (see `PackReceiver.kt`).
Installed under the app's `files/packs/<id>/`.

## Game modules

| Module | Sources | Notes |
|---|---|---|
| `librd_testpattern.so` | `app/src/main/cpp/modules/testpattern` | pipeline test, no game data |
| `librd_scudrace.so` | `decomp\Scud Race` (`src/port/main_android.cpp`) | needs `scud.zip` (MAME); GPU renderer (GLES 3) + kit CRT filter |
| `librd_daytona2.so` | `decomp\\Daytona USA 2` (`src/port/main_android.cpp`) | pack with `dayto2pe.zip` (MAME); GPU renderer (GLES 3) + kit CRT filter |
| `librd_senjin.so` | `decomp\\Senjin Aleste\\github\\senjin-aleste-native` (`native/android/main_android.c`) | pack with the game folder under `game/` (launcher `[android] game=`); GLES 3 renderer, 8-way touch pad (`RD_FLAG_DPAD`), follows the phone upright (`RD_FLAG_ROTATE`, `RD_FLAG_FILL`) |
| `librd_virtuaracing.so` | `decomp\\VirtuaRacing` (`src/port/main_android.c`, `-PvrDir=`) | pack with `vr.zip` (MAME, read in place); PC's GLES 3 renderer (`pc/vr_gles.c`) |
| `librd_hng64.so` | `decomp\\HNG64` (`src/port/main_android.c`, `-Phng64Dir= -PkitDir=`) | one module, one pack per game (made by the HNG64 launcher for the game chosen there): `game/hng64.zip` + `game/<game>.zip` (MAME, read in place); the module names itself after its pack's game (id `hng64_<game>`); PC renderer built for GLES 3 + kit CRT filter |

Scud Race controls: steer (stick / ◀ ▶), accelerate A / right trigger, brake B / left trigger, gears L / R,
views X / Y / D-pad up / D-pad down, Coin = Select, Start.

## Thumbnails

Each game card shows `app/src/main/assets/thumbs/<module id>.webp` (animated, looping, 320x240), made from frames
rendered by the game's own headless runner: `python tools/make_thumbnail.py "<frames>/*.bmp" app/src/main/assets/thumbs/<id>.webp`.
Scud Race: `SCUD_GL=1 SCUD_FROM=4800 scud_test ... 5490 4 <prefix>` (attract race demo). Thumbnails are pictures of the games: they stay out of git.

## Building

Linux / macOS: `./build.sh` (needs JDK 17 and the Android SDK - `ANDROID_HOME`, or `sdk.dir=` in `local.properties` -
with platform 35, build-tools 35.0.0, NDK 27.2.12479018, CMake 3.22.1). Output: `release/RecompDroid-<version>.apk`.

Out of the box this builds the app and the test module. The game modules are built from their own projects (not in
this repository) with the `-P...Dir=` options below; players install them as `.rdpack` files.

With Scud Race (the recompiled C++ is generated, not stored: `Scud Race/tools/recomp/regen.sh`, as for the PC build):

```
./gradlew assembleRelease -PscudDir=<decomp>/Scud Race -PscudRecompDir=<regen output> -PsimdeDir=<simde>/simde -PkitDir=<decomp>/_kit [-Pdt2Dir=<decomp>/Daytona USA 2 -Pdt2RecompDir=<regen output>]
```

Windows:
1. Install Android Studio. In *SDK Manager > SDK Tools*, tick **NDK (Side by side) 27.2.12479018** and **CMake 3.22.1**.
2. Open this folder in Android Studio once (it writes `local.properties`), or run `.\build.ps1`.
3. Output: `release\RecompDroid-<version>.apk`.

Signing: put your own key in `keystore.properties` at the root of the project (not in git):
`storeFile=<path to your .jks>`, `storePassword=`, `keyAlias=`, `keyPassword=`. Without it the APK is signed with
Android's debug key. An APK signed with another key does not update one already installed: uninstall it first.

## Installing on the phone

Copy `release\RecompDroid-<version>.apk` to the phone and open it (allow "install unknown apps"
for the file manager), or `adb install -r release\RecompDroid-<version>.apk`.

## Roadmap

* Settings per game (CRT level, board resolution, MSAA, effects, controls layout, volumes).
* Daytona USA 2 module (same runtime family as Scud Race).
* Settings per game (filter level, controls layout, audio latency).
* Side-loaded modules (copy `librd_*.so` into app storage) - to verify against Android's dlopen rules.
* Gameshare (0.12.0): host a link game on one phone, join it from another, which gets the game if needed.

## License

MIT, see [LICENSE](LICENSE).
