package com.playon.app

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.activity.ComponentActivity
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService

/**
 * Detects every published APK build, even when versionName stays unchanged.
 * GitHub Release notes carry the monotonically increasing PlayON-Build-Code.
 */
class PlayOnUpdater(
    private val activity: ComponentActivity,
    private val executor: ExecutorService
) {
    data class UpdateInfo(val version: String, val buildCode: Long, val downloadUrl: String)

    private val prefs = activity.getSharedPreferences("playon_app_updates", Context.MODE_PRIVATE)
    private var receiverRegistered = false
    private val downloadReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
            val completedId = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
            if (completedId != prefs.getLong(KEY_DOWNLOAD_ID, -2L)) return
            val manager = activity.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            val query = DownloadManager.Query().setFilterById(completedId)
            manager.query(query).use { cursor ->
                if (!cursor.moveToFirst()) return
                val status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                if (status == DownloadManager.STATUS_SUCCESSFUL) {
                    prefs.edit().putBoolean(KEY_PENDING_INSTALL, true).apply()
                    activity.runOnUiThread { installDownloaded() }
                } else {
                    val reason = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                    activity.runOnUiThread {
                        android.widget.Toast.makeText(activity, "PlayON update download failed ($reason)", android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    fun register() {
        if (receiverRegistered) return
        val filter = IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE)
        if (Build.VERSION.SDK_INT >= 33) {
            activity.registerReceiver(downloadReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            activity.registerReceiver(downloadReceiver, filter)
        }
        receiverRegistered = true
    }

    fun unregister() {
        if (receiverRegistered) {
            try { activity.unregisterReceiver(downloadReceiver) } catch (_: Exception) { }
            receiverRegistered = false
        }
    }

    fun check(onResult: (Result<UpdateInfo?>) -> Unit) {
        executor.execute {
            val result = runCatching {
                val connection = (URL(LATEST_RELEASE_URL).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8_000
                    readTimeout = 12_000
                    requestMethod = "GET"
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "PlayON-Android-Updater")
                    setRequestProperty("Cache-Control", "no-cache")
                }
                try {
                    if (connection.responseCode == 404) return@runCatching null
                    if (connection.responseCode !in 200..299) error("GitHub returned HTTP ${connection.responseCode}")
                    val release = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
                    val tag = release.optString("tag_name")
                    val releaseNotes = release.optString("body")
                    val remoteBuildCode = BUILD_CODE_REGEX.find(releaseNotes)
                        ?.groupValues?.getOrNull(1)?.toLongOrNull()
                    val packageInfo = activity.packageManager.getPackageInfo(activity.packageName, 0)
                    val localBuildCode = if (Build.VERSION.SDK_INT >= 28) {
                        packageInfo.longVersionCode
                    } else {
                        @Suppress("DEPRECATION")
                        packageInfo.versionCode.toLong()
                    }
                    val isNewer = if (remoteBuildCode != null) {
                        remoteBuildCode > localBuildCode
                    } else {
                        // Backward compatibility with older releases published before build metadata existed.
                        val remoteVersion = versionParts(tag) ?: error("Invalid PlayON release tag: $tag")
                        val localVersion = versionParts(packageInfo.versionName ?: "0.0.0") ?: listOf(0, 0, 0)
                        compareVersions(remoteVersion, localVersion) > 0
                    }
                    if (!isNewer) return@runCatching null

                    val assets = release.optJSONArray("assets") ?: error("Release has no APK asset")
                    var apkUrl: String? = null
                    for (i in 0 until assets.length()) {
                        val asset = assets.getJSONObject(i)
                        if (asset.optString("name") == APK_ASSET_NAME) {
                            apkUrl = asset.optString("browser_download_url")
                            break
                        }
                    }
                    UpdateInfo(tag, remoteBuildCode ?: 0L, apkUrl ?: error("Release is missing $APK_ASSET_NAME"))
                } finally {
                    connection.disconnect()
                }
            }
            activity.runOnUiThread { onResult(result) }
        }
    }

    fun download(update: UpdateInfo) {
        register()
        val destination = File(activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), APK_FILE_NAME)
        if (destination.exists()) destination.delete()
        val request = DownloadManager.Request(Uri.parse(update.downloadUrl))
            .setTitle("PlayON ${update.version} • Build ${update.buildCode}")
            .setDescription("Downloading PlayON update")
            .setMimeType("application/vnd.android.package-archive")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(false)
            .setDestinationInExternalFilesDir(activity, Environment.DIRECTORY_DOWNLOADS, APK_FILE_NAME)
        val id = (activity.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
        prefs.edit().putLong(KEY_DOWNLOAD_ID, id).putBoolean(KEY_PENDING_INSTALL, false).apply()
        android.widget.Toast.makeText(activity, "PlayON update is downloading", android.widget.Toast.LENGTH_SHORT).show()
    }

    fun resumePendingInstall() {
        if (prefs.getBoolean(KEY_PENDING_INSTALL, false)) installDownloaded()
    }

    private fun installDownloaded() {
        val apk = File(activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), APK_FILE_NAME)
        if (!apk.isFile || apk.length() == 0L) {
            prefs.edit().putBoolean(KEY_PENDING_INSTALL, false).apply()
            return
        }
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            val settingsIntent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
            activity.startActivity(settingsIntent)
            android.widget.Toast.makeText(activity, "Allow PlayON to install updates, then return to PlayON.", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        val apkUri = FileProvider.getUriForFile(activity, "${activity.packageName}.updates", apk)
        val installIntent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
            data = apkUri
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
            putExtra(Intent.EXTRA_RETURN_RESULT, false)
        }
        prefs.edit().putBoolean(KEY_PENDING_INSTALL, false).apply()
        activity.startActivity(installIntent)
    }

    private fun versionParts(value: String): List<Int>? {
        val match = Regex("(\\d+)\\.(\\d+)\\.(\\d+)").find(value) ?: return null
        return match.groupValues.drop(1).map { it.toIntOrNull() ?: return null }
    }

    private fun compareVersions(a: List<Int>, b: List<Int>): Int {
        for (i in 0..2) if (a[i] != b[i]) return a[i].compareTo(b[i])
        return 0
    }

    companion object {
        private const val LATEST_RELEASE_URL = "https://api.github.com/repos/Avijeet72/PlayON-2.0/releases/latest"
        private const val APK_ASSET_NAME = "PlayON-Android-Lite.apk"
        private const val APK_FILE_NAME = "PlayON-update.apk"
        private const val KEY_DOWNLOAD_ID = "download_id"
        private const val KEY_PENDING_INSTALL = "pending_install"
        private val BUILD_CODE_REGEX = Regex("(?im)^PlayON-Build-Code:\\s*(\\d+)\\s*$")
    }
}
