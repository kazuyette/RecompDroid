package org.recompdroid.app

import android.view.Surface

/** JNI bridge to librecompdroid_host.so (see app/src/main/cpp/host/rd_host.c). */
object NativeHost {
    fun reportDir(c: android.content.Context): java.io.File = (c.getExternalFilesDir(null) ?: c.filesDir).apply { mkdirs() }

    init {
        System.loadLibrary("recompdroid_host")
    }

    @JvmStatic external fun hostVersion(): String

    /** {id, name, system, version, imageHint, aspect, nativeW, nativeH, settingsSpec, flags} or null if not a module. */
    @JvmStatic external fun probe(libPath: String): Array<String>?

    /** reportDir: where log.txt and crash.txt are written (app external files dir, readable over USB). */
    /** settings: "key=value" lines (see rd_module.h). */
    @JvmStatic external fun start(libPath: String, gamePath: String?, dataDir: String, reportDir: String, settings: String): Boolean
    /** Recent host and module log lines. */
    @JvmStatic external fun lastLog(): String
    @JvmStatic external fun setSurface(surface: Surface?)
    @JvmStatic external fun setInput(buttons: Int, steer: Float, accel: Float, brake: Float, aux: Float)
    @JvmStatic external fun setPointer(id: Int, x: Float, y: Float, down: Boolean)
    @JvmStatic external fun setPaused(paused: Boolean)
    /** In-game menu: a changed setting; true = applied now, false = at the next launch. */
    @JvmStatic external fun applySetting(key: String, value: String): Boolean
    @JvmStatic external fun stop()

    // Must match rd_module.h
    const val BTN_UP = 1 shl 0
    const val BTN_DOWN = 1 shl 1
    const val BTN_LEFT = 1 shl 2
    const val BTN_RIGHT = 1 shl 3
    const val BTN_A = 1 shl 4
    const val BTN_B = 1 shl 5
    const val BTN_X = 1 shl 6
    const val BTN_Y = 1 shl 7
    const val BTN_L = 1 shl 8
    const val BTN_R = 1 shl 9
    const val BTN_START = 1 shl 10
    const val BTN_COIN = 1 shl 11
    const val BTN_SERVICE = 1 shl 12
    const val BTN_TEST = 1 shl 13
    // rd_module_info.flags
    const val FLAG_DPAD = 1 shl 1   // digital-stick game: 8-way touch pad instead of steering
    const val FLAG_ROTATE = 1 shl 2 // the game follows the phone's orientation (portrait too)
    const val FLAG_LINK = 1 shl 4   // link play (rd.link host settings): offered by Gameshare
    const val FLAG_POINTER = 1 shl 5 // light gun: touches on the picture go to the module (rd_pointer)
}
