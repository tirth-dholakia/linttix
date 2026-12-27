package com.termux.x11

import android.content.Context
import android.content.res.AssetManager
import java.io.File
import java.io.IOException

/** Puts the XKB keyboard data from the APK where the X server can read it. */
object XkbExtractor {
    /** The bundled xkeyboard-config release; also in `scripts/build-xlorie-deps.sh`. Bump to re-extract. */
    const val VERSION = "2.44"

    private const val ASSET_ROOT = "xkb"
    private const val STAMP = ".linttix-version"

    /**
     * Extracts `assets/xkb` to `filesDir/usr/share/X11/xkb` unless this
     * version is there already, and returns that directory.
     */
    @Synchronized
    @Throws(IOException::class)
    fun extract(context: Context): File {
        val target = File(context.filesDir, "usr/share/X11/xkb")
        val stamp = File(target, STAMP)
        if (stamp.isFile && stamp.readText() == VERSION) return target

        // Built aside and renamed, so an interrupted run never looks complete.
        val staging = File(target.parentFile, "xkb.partial")
        staging.deleteRecursively()
        copy(context.assets, ASSET_ROOT, staging)
        if (!File(staging, "rules/evdev").isFile) throw IOException("the APK has no XKB data")
        File(staging, STAMP).writeText(VERSION)
        target.deleteRecursively()
        if (!staging.renameTo(target)) throw IOException("could not move XKB data to $target")
        return target
    }

    private fun copy(assets: AssetManager, path: String, destination: File) {
        val children = assets.list(path).orEmpty()
        if (children.isEmpty()) {
            destination.parentFile?.mkdirs()
            assets.open(path).use { input -> destination.outputStream().use { input.copyTo(it) } }
            return
        }
        for (child in children) copy(assets, "$path/$child", File(destination, child))
    }
}
