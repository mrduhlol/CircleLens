package com.circlelens.app.lens

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import com.circlelens.app.R
import java.io.File
import java.io.FileOutputStream

/**
 * Hands off a cropped RAM Bitmap to Google Lens using a single reusable file
 * inside the app's private cacheDir (never visible to Gallery or MediaStore).
 */
object LensLauncher {

    private const val LENS_DIR = "lens"
    private const val QUERY_FILE = "query.jpg"
    private const val PKG_GOOGLE_LENS = "com.google.ar.lens"
    private const val PKG_GOOGLE_APP = "com.google.android.googlequicksearchbox"

    private val directLensComponents = listOf(
        ComponentName(
            PKG_GOOGLE_APP,
            "com.google.android.apps.search.lens.LensShareEntryPointActivity"
        ),
        ComponentName(
            PKG_GOOGLE_APP,
            "com.google.android.apps.gsa.staticplugins.opa.lens.LensActivity"
        )
    )

    fun launch(context: Context, croppedBitmap: Bitmap) {
        val uri = writeTempCrop(context, croppedBitmap) ?: return

        val baseIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }

        // 1. Try direct Google Lens share activity first (fastest, skips any picker)
        val pm = context.packageManager
        for (component in directLensComponents) {
            val directIntent = Intent(baseIntent).setComponent(component)
            if (pm.resolveActivity(directIntent, 0) != null) {
                context.grantUriPermission(
                    component.packageName,
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
                try {
                    context.startActivity(directIntent)
                    return
                } catch (_: Exception) {
                    // Try next candidate
                }
            }
        }

        // 2. Fallback to package-scoped Google Lens / Google App
        val targetPackage = resolveTargetPackage(pm)
        if (targetPackage != null) {
            val pkgIntent = Intent(baseIntent).setPackage(targetPackage)
            context.grantUriPermission(
                targetPackage,
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            try {
                context.startActivity(pkgIntent)
                return
            } catch (_: Exception) {
                // Fall through to chooser
            }
        }

        // 3. Final fallback: system chooser
        val chooser = Intent.createChooser(baseIntent, context.getString(R.string.app_name)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            context.startActivity(chooser)
        } catch (_: Exception) {
            Toast.makeText(context, R.string.error_no_lens, Toast.LENGTH_SHORT).show()
        }
    }

    fun clearCache(context: Context) {
        val file = File(File(context.cacheDir, LENS_DIR), QUERY_FILE)
        if (file.exists()) {
            file.delete()
        }
    }

    private fun writeTempCrop(context: Context, bitmap: Bitmap): Uri? {
        return try {
            val dir = File(context.cacheDir, LENS_DIR).apply {
                if (!exists()) mkdirs()
            }
            val noMedia = File(dir, ".nomedia")
            if (!noMedia.exists()) {
                noMedia.createNewFile()
            }
            val file = File(dir, QUERY_FILE)
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
                out.flush()
            }
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveTargetPackage(pm: PackageManager): String? {
        return when {
            isInstalled(pm, PKG_GOOGLE_LENS) -> PKG_GOOGLE_LENS
            isInstalled(pm, PKG_GOOGLE_APP) -> PKG_GOOGLE_APP
            else -> null
        }
    }

    private fun isInstalled(pm: PackageManager, pkg: String): Boolean {
        return try {
            pm.getPackageInfo(pkg, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }
}
