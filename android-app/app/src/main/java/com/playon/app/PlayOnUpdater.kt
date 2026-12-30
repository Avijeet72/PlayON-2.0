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
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Checks the PlayON update service and resumes an interrupted update/install flow.
 * DownloadManager owns the transfer; its ID and install state survive Activity recreation.
 */
class PlayOnUpdater(
    private val activity: ComponentActivity,
    private val executor: ExecutorService
) {
    data class UpdateInfo(val version: String, val buildCode: Long, val downloadUrl: String)

    private val prefs = activity.getSharedPreferences("playon_app_updates", Context.MODE_PRIVATE)
    private val checkInFlight = AtomicBoolean(false)
    private var receiverRegistered = false

    private val downloadReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
            val completedId = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
            if (completedId != prefs.getLong(KEY_DOWNLOAD_ID, -2L)) return
            reconcileDownload(completedId, showFailure = true)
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

    /** Automatic checks are throttled; manual checks can pass force=true. */
    fun check(force: Boolean = true, onResult: (Result<UpdateInfo?>) -> Unit) {
        val now = System.currentTimeMillis()
        val lastCheck = prefs.getLong(KEY_LAST_CHECK, 0L)
        if (!force && now - lastCheck < CHECK_INTERVAL_MS) {
            activity.runOnUiThread { onResult(Result.success(null)) }
            return
        }
        if (!checkInFlight.compareAndSet(false, true)) {
            activity.runOnUiThread { onResult(Result.success(null)) }
            return
        }
        executor.execute {
            val result = runCatching {
                val connection = (URL(LATEST_RELEASE_URL).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 15_000
                    requestMethod = "GET"
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "PlayON-Android-Updater")
                    setRequestProperty("Cache-Control", "no-cache")
                }
                try {
                    val response = connection.responseCode
                    if (response == 404) return@runCatching null
                    if (response !in 200..299) error("Update service returned HTTP $response")
                    val release = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
                    val tag = release.optString("tag_name")
                    val notes = release.optString("body")
                    val remoteBuildCode = BUILD_CODE_REGEX.find(notes)?.groupValues?.getOrNull(1)?.toLongOrNull()
                    val packageInfo = activity.packageManager.getPackageInfo(activity.packageName, 0)
                    val localBuildCode = if (Build.VERSION.SDK_INT >= 28) packageInfo.longVersionCode else {
                        @Suppress("DEPRECATION")
                        packageInfo.versionCode.toLong()
                    }
                    val isNewer = if (remoteBuildCode != null) remoteBuildCode > localBuildCode else {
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
            // Failed network/API checks must not suppress the next automatic retry.
            if (result.isSuccess) {
                prefs.edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
            }
            checkInFlight.set(false)
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) onResult(result)
            }
        }
    }

    fun download(update: UpdateInfo) {
        register()
        val manager = activity.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val previousId = prefs.getLong(KEY_DOWNLOAD_ID, -1L)
        if (previousId > 0L) {
            val previous = queryDownload(manager, previousId)
            if (previous == DownloadManager.STATUS_PENDING ||
                previous == DownloadManager.STATUS_RUNNING ||
                previous == DownloadManager.STATUS_PAUSED) {
                android.widget.Toast.makeText(activity, "PlayON update is already downloading", android.widget.Toast.LENGTH_SHORT).show()
                return
            }
        }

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
        val id = manager.enqueue(request)
        prefs.edit()
            .putLong(KEY_DOWNLOAD_ID, id)
            .putBoolean(KEY_PENDING_INSTALL, false)
            .putLong(KEY_EXPECTED_BUILD, update.buildCode)
            .apply()
        android.widget.Toast.makeText(activity, "PlayON update is downloading", android.widget.Toast.LENGTH_SHORT).show()
    }

    /** Called whenever the app returns to foreground, including after install permission settings. */
    fun resumePendingInstall() {
        if (prefs.getBoolean(KEY_PENDING_INSTALL, false)) {
            installDownloaded()
            return
        }
        val id = prefs.getLong(KEY_DOWNLOAD_ID, -1L)
        if (id > 0L) reconcileDownload(id, showFailure = false)
    }

    private fun reconcileDownload(id: Long, showFailure: Boolean) {
        val manager = activity.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        when (queryDownload(manager, id)) {
            DownloadManager.STATUS_SUCCESSFUL -> {
                prefs.edit().putBoolean(KEY_PENDING_INSTALL, true).apply()
                if (!activity.isFinishing && !activity.isDestroyed) activity.runOnUiThread { installDownloaded() }
            }
            DownloadManager.STATUS_FAILED -> {
                val reason = downloadReason(manager, id)
                prefs.edit().remove(KEY_DOWNLOAD_ID).putBoolean(KEY_PENDING_INSTALL, false).apply()
                if (showFailure && !activity.isFinishing && !activity.isDestroyed) {
                    activity.runOnUiThread {
                        android.widget.Toast.makeText(activity, "PlayON update download failed ($reason). Please retry from Check for Updates.", android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun queryDownload(manager: DownloadManager, id: Long): Int? {
        return runCatching {
            manager.query(DownloadManager.Query().setFilterById(id)).use { cursor ->
                if (cursor.moveToFirst()) cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) else null
            }
        }.getOrNull()
    }

    private fun downloadReason(manager: DownloadManager, id: Long): Int? {
        return runCatching {
            manager.query(DownloadManager.Query().setFilterById(id)).use { cursor ->
                if (cursor.moveToFirst()) cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)) else null
            }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun installDownloaded() {
        val apk = File(activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), APK_FILE_NAME)
        if (!apk.isFile || apk.length() <= 0L) {
            prefs.edit().putBoolean(KEY_PENDING_INSTALL, false).remove(KEY_DOWNLOAD_ID).apply()
            android.widget.Toast.makeText(activity, "Downloaded APK was not found. Please check for updates again.", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        val archive = activity.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
        val installed = activity.packageManager.getPackageInfo(activity.packageName, 0)
        val archiveBuild = archive?.let {
            if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else it.versionCode.toLong()
        } ?: 0L
        val expectedBuild = prefs.getLong(KEY_EXPECTED_BUILD, 0L)
        if (archive == null || archive.packageName != activity.packageName ||
            archiveBuild <= installedVersionCode(installed) ||
            (expectedBuild > 0L && archiveBuild < expectedBuild)) {
            prefs.edit().putBoolean(KEY_PENDING_INSTALL, false).remove(KEY_DOWNLOAD_ID).apply()
            android.widget.Toast.makeText(activity, "Downloaded update did not pass package/version checks. Please check again.", android.widget.Toast.LENGTH_LONG).show()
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
        // Keep the downloaded APK and download ID until the next update replaces them.
        prefs.edit().putBoolean(KEY_PENDING_INSTALL, false).apply()
        activity.startActivity(installIntent)
    }

    private fun installedVersionCode(info: android.content.pm.PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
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
        private const val LATEST_RELEASE_URL = "https://playon2remote.playon2.workers.dev/api/app-release"
        private const val APK_ASSET_NAME = "PlayON-Android-Lite.apk"
        private const val APK_FILE_NAME = "PlayON-update.apk"
        private const val KEY_DOWNLOAD_ID = "download_id"
        private const val KEY_PENDING_INSTALL = "pending_install"
        private const val KEY_EXPECTED_BUILD = "expected_build"
        private const val KEY_LAST_CHECK = "last_check"
        private const val CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L
        private val BUILD_CODE_REGEX = Regex("(?im)^PlayON-Build-Code:\\s*(\\d+)\\s*$")
    }
}
