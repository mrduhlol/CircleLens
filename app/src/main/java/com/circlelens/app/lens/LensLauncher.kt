package com.circlelens.app.lens

import android.app.ActivityOptions
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.FileProvider
import com.circlelens.app.R
import java.io.File
import java.io.FileOutputStream

/**
 * Hands off a cropped RAM Bitmap to Google Lens (or the system share sheet) using a single
 * reusable file inside the app's private cacheDir (never visible to Gallery or MediaStore).
 */
object LensLauncher {

    private const val LENS_DIR = "lens"
    private const val QUERY_FILE = "query.jpg"
    private const val MAX_UPLOAD_DIMENSION = 1080
    private const val JPEG_QUALITY = 75
    private const val PKG_GOOGLE_LENS = "com.google.ar.lens"
    private const val PKG_GOOGLE_APP = "com.google.android.googlequicksearchbox"

    private const val PREFS_NAME = "circlelens_prefs"
    private const val KEY_TARGET_MODE = "target_mode"
    private const val KEY_IN_PLACE_PREVIEW = "in_place_preview"
    const val TARGET_GOOGLE_LENS = "lens"
    const val TARGET_SHARE_SHEET = "chooser"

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

    fun getTargetMode(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_TARGET_MODE, TARGET_GOOGLE_LENS) ?: TARGET_GOOGLE_LENS
    }

    fun setTargetMode(context: Context, mode: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TARGET_MODE, mode)
            .apply()
    }

    /**
     * Defaults to true: shows an in-place swipe-to-dismiss local crop preview sheet
     * inside VoiceInteractionSession instead of immediately launching an external Activity.
     */
    fun isInPlacePreviewEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_IN_PLACE_PREVIEW, true)
    }

    fun setInPlacePreviewEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_IN_PLACE_PREVIEW, enabled)
            .apply()
    }

    fun isGoogleLensAvailable(context: Context): Boolean {
        val pm = context.packageManager
        return isInstalled(pm, PKG_GOOGLE_LENS) || isInstalled(pm, PKG_GOOGLE_APP)
    }

    fun launch(context: Context, croppedBitmap: Bitmap) {
        val uri = writeTempCrop(context, croppedBitmap) ?: return
        launchUri(context, uri)
    }

    /**
     * Resolves an ordered fallback chain of target Intents off the main thread
     * (direct Google Lens components -> package-scoped Google Lens/App -> system chooser).
     */
    fun resolveCandidateIntents(context: Context, uri: Uri): List<Intent> {
        val baseIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
        }

        if (getTargetMode(context) == TARGET_SHARE_SHEET) {
            return listOf(buildChooserIntent(context, baseIntent))
        }

        val candidates = ArrayList<Intent>(4)
        val pm = context.packageManager

        // 1. Direct Google Lens share activities (fastest, skips any picker)
        for (component in directLensComponents) {
            val directIntent = Intent(baseIntent).setComponent(component)
            if (pm.resolveActivity(directIntent, 0) != null) {
                context.grantUriPermission(
                    component.packageName,
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
                candidates.add(directIntent)
            }
        }

        // 2. Package-scoped Google Lens / Google App fallbacks (verify each actually resolves)
        for (pkg in listOf(PKG_GOOGLE_LENS, PKG_GOOGLE_APP)) {
            val pkgIntent = Intent(baseIntent).setPackage(pkg)
            if (pm.resolveActivity(pkgIntent, 0) != null) {
                context.grantUriPermission(
                    pkg,
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
                candidates.add(pkgIntent)
            }
        }

        // 3. Final fallback: system chooser
        candidates.add(buildChooserIntent(context, baseIntent))
        return candidates
    }

    private fun buildChooserIntent(context: Context, baseIntent: Intent): Intent {
        return Intent.createChooser(baseIntent, context.getString(R.string.app_name)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /**
     * Tries each candidate in order until one launches without throwing.
     * Returns true if a search target was launched, false if all candidates failed.
     */
    internal fun <T> tryLaunchCandidates(candidates: List<T>, launcher: (T) -> Unit): Boolean {
        for (candidate in candidates) {
            try {
                launcher(candidate)
                return true
            } catch (_: Exception) {
                // Try next fallback candidate
            }
        }
        return false
    }

    fun launchCandidateIntents(context: Context, candidates: List<Intent>): Boolean {
        val noAnimOpts = ActivityOptions.makeCustomAnimation(context, 0, 0).toBundle()
        val launched = tryLaunchCandidates(candidates) { intent ->
            context.startActivity(intent, noAnimOpts)
        }
        if (!launched) {
            Toast.makeText(context, R.string.error_no_lens, Toast.LENGTH_SHORT).show()
        }
        return launched
    }

    fun launchUri(context: Context, uri: Uri) {
        launchCandidateIntents(context, resolveCandidateIntents(context, uri))
    }

    fun clearCache(context: Context) {
        val file = File(File(context.cacheDir, LENS_DIR), QUERY_FILE)
        if (file.exists()) {
            file.delete()
        }
    }

    internal fun computeScaledDimensions(width: Int, height: Int, maxDim: Int = MAX_UPLOAD_DIMENSION): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return Pair(width, height)
        val longest = maxOf(width, height)
        if (longest <= maxDim) return Pair(width, height)
        val scale = maxDim.toFloat() / longest.toFloat()
        return Pair(
            maxOf(1, (width * scale).toInt()),
            maxOf(1, (height * scale).toInt())
        )
    }

    fun writeTempCrop(context: Context, bitmap: Bitmap): Uri? {
        var scaled: Bitmap? = null
        return try {
            val dir = File(context.cacheDir, LENS_DIR).apply {
                if (!exists()) mkdirs()
            }
            val noMedia = File(dir, ".nomedia")
            if (!noMedia.exists()) {
                noMedia.createNewFile()
            }
            val (targetW, targetH) = computeScaledDimensions(bitmap.width, bitmap.height)
            val toEncode = if (targetW != bitmap.width || targetH != bitmap.height) {
                Bitmap.createScaledBitmap(bitmap, targetW, targetH, true).also { scaled = it }
            } else {
                bitmap
            }
            val file = File(dir, QUERY_FILE)
            val ok = FileOutputStream(file).use { out ->
                val compressed = toEncode.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                out.flush()
                compressed
            }
            if (!ok) return null
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
        } catch (_: Exception) {
            null
        } finally {
            scaled?.let { if (!it.isRecycled) it.recycle() }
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
