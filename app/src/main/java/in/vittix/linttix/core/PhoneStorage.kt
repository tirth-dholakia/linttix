package `in`.vittix.linttix.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** The phone's shared storage (Downloads, Pictures, ...), as the guest may see it. */
object PhoneStorage {
    fun hasAccess(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }

    /** The directory to show the guest as `/sdcard`, or null without permission. */
    @Suppress("DEPRECATION") // With "all files access" the plain path is the supported one.
    fun directory(context: Context): File? = if (hasAccess(context)) Environment.getExternalStorageDirectory() else null

    /** Puts a `Phone` link in the guest's home, where file managers start. */
    fun link(rootfsDir: File) {
        val link = File(rootfsDir, "root/Phone").toPath()
        if (Files.exists(link) || Files.isSymbolicLink(link)) return
        try {
            Files.createSymbolicLink(link, File("/sdcard").toPath())
        } catch (e: IOException) {
            // A convenience only: /sdcard is there without it.
        }
    }
}
