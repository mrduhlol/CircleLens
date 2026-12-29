package com.circlelens.app.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

data class UpdateInfo(
    val versionName: String,
    val downloadUrl: String,
    val notes: String
)

/**
 * Checks GitHub Releases for a newer CircleLens.apk and downloads + installs it in-app.
 */
object AppUpdater {

    private const val LATEST_RELEASE_API =
        "https://api.github.com/repos/mrduhlol/CircleLens/releases/latest"
    private const val APK_NAME = "CircleLens.apk"
    private const val UPDATE_DIR = "update"

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun getCurrentVersionName(context: Context): String {
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0.0"
        } catch (_: Exception) {
            "1.0.0"
        }
    }

    fun clearStaleUpdates(context: Context) {
        executor.execute {
            val dir = File(context.cacheDir, UPDATE_DIR)
            if (dir.exists()) {
                dir.listFiles()?.forEach { it.delete() }
            }
        }
    }

    private fun postIfAlive(activity: Activity, block: () -> Unit) {
        mainHandler.post {
            if (!activity.isFinishing && !activity.isDestroyed) {
                block()
            }
        }
    }

    fun checkForUpdate(
        activity: Activity,
        onUpdateAvailable: (UpdateInfo) -> Unit,
        onUpToDate: () -> Unit = {},
        onError: (String) -> Unit = {}
    ) {
        val currentVersion = getCurrentVersionName(activity)
        executor.execute {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8000
                    readTimeout = 8000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "CircleLens-Android")
                }

                if (conn.responseCode != 200) {
                    val code = conn.responseCode
                    postIfAlive(activity) { onError("GitHub returned HTTP $code") }
                    return@execute
                }

                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(body)
                val releaseName = json.optString("name", "")
                val tagName = json.optString("tag_name", "")
                val notes = json.optString("body", "New version available.")

                val remoteVersion = extractSemver(tagName) ?: extractSemver(releaseName)

                val assets = json.optJSONArray("assets")
                var apkUrl: String? = null
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.getJSONObject(i)
                        if (asset.optString("name").equals(APK_NAME, ignoreCase = true)) {
                            apkUrl = asset.optString("browser_download_url")
                            break
                        }
                    }
                }

                if (apkUrl.isNullOrBlank()) {
                    postIfAlive(activity) { onError("No APK found in latest release.") }
                    return@execute
                }

                if (remoteVersion != null && isNewerVersion(remoteVersion, currentVersion)) {
                    val info = UpdateInfo(remoteVersion, apkUrl, notes)
                    postIfAlive(activity) { onUpdateAvailable(info) }
                } else {
                    postIfAlive(activity) { onUpToDate() }
                }
            } catch (e: Exception) {
                postIfAlive(activity) { onError(e.message ?: "Network error") }
            } finally {
                conn?.disconnect()
            }
        }
    }

    fun downloadAndInstall(
        activity: Activity,
        info: UpdateInfo,
        onProgress: (Int) -> Unit,
        onPermissionRequired: () -> Unit = {},
        onError: (String) -> Unit
    ) {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(
                activity,
                "Allow CircleLens to install updates, then tap Update again.",
                Toast.LENGTH_LONG
            ).show()
            onPermissionRequired()
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${activity.packageName}")
            )
            activity.startActivity(permIntent)
            return
        }

        executor.execute {
            var conn: HttpURLConnection? = null
            try {
                val updateDir = File(activity.cacheDir, UPDATE_DIR).apply {
                    if (!exists()) mkdirs()
                }
                val apkFile = File(updateDir, APK_NAME)
                if (apkFile.exists()) apkFile.delete()

                conn = (URL(info.downloadUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 10000
                    readTimeout = 20000
                    setRequestProperty("User-Agent", "CircleLens-Android")
                }

                val total = conn.contentLengthLong
                var downloaded = 0L
                var lastPct = -1

                conn.inputStream.use { input ->
                    FileOutputStream(apkFile).use { output ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            if (total > 0) {
                                val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    postIfAlive(activity) { onProgress(pct) }
                                }
                            }
                        }
                        output.flush()
                    }
                }

                val apkUri = FileProvider.getUriForFile(
                    activity,
                    "${activity.packageName}.fileprovider",
                    apkFile
                )

                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(apkUri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }

                postIfAlive(activity) {
                    activity.startActivity(installIntent)
                }
            } catch (e: Exception) {
                postIfAlive(activity) { onError(e.message ?: "Download failed") }
            } finally {
                conn?.disconnect()
            }
        }
    }

    internal fun extractSemver(text: String): String? {
        val match = Regex("""(\d+\.\d+\.\d+)""").find(text)
        return match?.groupValues?.getOrNull(1)
    }

    internal fun isNewerVersion(remote: String, current: String): Boolean {
        val r = remote.split(".").mapNotNull { it.toIntOrNull() }
        val c = current.split(".").mapNotNull { it.toIntOrNull() }
        val len = maxOf(r.size, c.size)
        for (i in 0 until len) {
            val rv = r.getOrElse(i) { 0 }
            val cv = c.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return false
    }
}
