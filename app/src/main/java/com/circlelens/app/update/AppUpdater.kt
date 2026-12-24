package com.circlelens.app.update

import android.app.Activity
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

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun getCurrentVersionName(activity: Activity): String {
        return try {
            activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: "1.0.0"
        } catch (_: Exception) {
            "1.0.0"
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
                    mainHandler.post { onError("GitHub returned HTTP ${conn.responseCode}") }
                    return@execute
                }

                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(body)
                val releaseName = json.optString("name", "")
                val tagName = json.optString("tag_name", "")
                val notes = json.optString("body", "New version available.")

                val remoteVersion = extractSemver(releaseName)
                    ?: extractSemver(tagName)
                    ?: extractSemver(notes)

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
                    mainHandler.post { onError("No APK found in latest release.") }
                    return@execute
                }

                if (remoteVersion != null && isNewerVersion(remoteVersion, currentVersion)) {
                    val info = UpdateInfo(remoteVersion, apkUrl, notes)
                    mainHandler.post { onUpdateAvailable(info) }
                } else {
                    mainHandler.post { onUpToDate() }
                }
            } catch (e: Exception) {
                mainHandler.post { onError(e.message ?: "Network error") }
            } finally {
                conn?.disconnect()
            }
        }
    }

    fun downloadAndInstall(
        activity: Activity,
        info: UpdateInfo,
        onProgress: (Int) -> Unit,
        onError: (String) -> Unit
    ) {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(
                activity,
                "Allow CircleLens to install updates, then tap Update again.",
                Toast.LENGTH_LONG
            ).show()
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
                val updateDir = File(activity.cacheDir, "update").apply {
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
                                mainHandler.post { onProgress(pct) }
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

                mainHandler.post {
                    activity.startActivity(installIntent)
                }
            } catch (e: Exception) {
                mainHandler.post { onError(e.message ?: "Download failed") }
            } finally {
                conn?.disconnect()
            }
        }
    }

    private fun extractSemver(text: String): String? {
        val match = Regex("""(\d+\.\d+\.\d+)""").find(text)
        return match?.groupValues?.getOrNull(1)
    }

    private fun isNewerVersion(remote: String, current: String): Boolean {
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
