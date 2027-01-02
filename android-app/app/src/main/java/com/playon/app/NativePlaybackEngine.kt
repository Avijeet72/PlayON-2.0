package com.playon.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors

class NativePlaybackEngine(context: Context, private val playerView: PlayerView, private val onStatus: (String) -> Unit) {
    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val switchExecutor = Executors.newSingleThreadExecutor()
    private val httpClient = OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS).retryOnConnectionFailure(true).build()
    private val dataSource = DefaultDataSource.Factory(appContext,
        OkHttpDataSource.Factory(httpClient).setUserAgent("PlayON-Android/2.0"))
    private val bandwidthMeter = DefaultBandwidthMeter.Builder(appContext).build()
    // Stores anonymized per-source performance history locally; raw stream URLs are never persisted.
    private val autotunePrefs = appContext.getSharedPreferences("playon_autotune_v1", Context.MODE_PRIVATE)
    private val trackSelector = DefaultTrackSelector(appContext).apply {
        setParameters(buildUponParameters().setMaxVideoSize(854, 480).build())
    }
    // minBufferMs must be >= bufferForPlaybackAfterRebufferMs in Media3.
    // Keep the minimum at 1.5s so the fast-start target remains low without crashing.
    private val loadControl = DefaultLoadControl.Builder()
        // Start promptly, but retain a little more data after a stall to prevent repeat buffering.
        .setBufferDurationsMs(2_500, 20_000, 750, 2_000)
        .setPrioritizeTimeOverSizeThresholds(true).build()
    private val player = ExoPlayer.Builder(appContext)
        .setBandwidthMeter(bandwidthMeter)
        .setTrackSelector(trackSelector)
        .setLoadControl(loadControl)
        .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource)).build()

    private var activeChannel: TvChannel? = null
    private var orderedSources: List<StreamSource> = emptyList()
    private var sourceIndex = 0
    private var session = 0
    private var fallbackCount = 0
    private var lastFailureReason = ""
    private var released = false
    @Volatile private var pendingProbeCall: okhttp3.Call? = null
    private var stablePlaybackSinceMs = 0L
    private var hasReachedReady = false
    private var qualityLevel = 480
    private var sourceAttemptStartedAtMs = 0L
    private var sourceAttemptFailed = false
    private var firstFrameRecorded = false
    @Volatile private var connectedSourceUrl: String? = null
    private var lastFirstFrameMs = -1L
    private var firstFrameCount = 0
    private var failedSourceCount = 0
    private var retryAttempt = 0
    private var allSourcesFailed = false
    private var userPaused = false
    private val connectivityManager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var networkCallbackRegistered = false
    private val recoveryRunnable = Runnable {
        if (released || userPaused || activeChannel == null || !allSourcesFailed) return@Runnable
        allSourcesFailed = false
        sourceIndex = 0
        onStatus("Network retry • reconnecting to the best available source")
        startCurrentSource(session)
    }
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            handler.post {
                if (released || userPaused || activeChannel == null || !allSourcesFailed) return@post
                handler.removeCallbacks(recoveryRunnable)
                retryAttempt = 0
                allSourcesFailed = false
                sourceIndex = 0
                onStatus("Network restored • reconnecting automatically")
                startCurrentSource(session)
            }
        }
        override fun onLost(network: Network) {
            handler.post {
                if (!released && activeChannel != null && !userPaused) {
                    onStatus("Network interrupted • waiting for stream recovery")
                }
            }
        }
    }
    private val watchdog = Runnable {
        if (!released && player.playWhenReady && player.playbackState == Player.STATE_BUFFERING) {
            moveToNextSource(if (hasReachedReady) "Playback stalled beyond recovery window" else "Startup took too long")
        }
    }
    private val firstFrameWatchdog = Runnable {
        if (!released && !firstFrameRecorded && sourceAttemptStartedAtMs > 0L) {
            moveToNextSource("No video frame rendered within recovery window")
        }
    }
    private val qualityMonitor = object : Runnable {
        override fun run() {
            if (released) return
            if (player.isPlaying) {
                if (stablePlaybackSinceMs == 0L) stablePlaybackSinceMs = SystemClock.elapsedRealtime()
                val stableFor = SystemClock.elapsedRealtime() - stablePlaybackSinceMs
                val estimate = bandwidthMeter.bitrateEstimate
                when {
                    qualityLevel == 480 && stableFor >= 12_000L && estimate >= 5_000_000L -> {
                        setQualityCap(720)
                        onStatus("Network stable • raising quality up to 720p")
                    }
                    qualityLevel == 720 && stableFor >= 30_000L && estimate >= 9_000_000L -> {
                        setQualityCap(1080)
                        onStatus("Network stable • allowing up to 1080p")
                    }
                    qualityLevel == 1080 && estimate < 6_000_000L -> {
                        setQualityCap(720)
                        onStatus("Network weaker • reducing quality to 720p")
                    }
                    qualityLevel == 720 && estimate < 2_800_000L -> {
                        setQualityCap(480)
                        onStatus("Network weaker • reducing quality to 480p")
                    }
                }
            } else if (player.playWhenReady && player.playbackState == Player.STATE_BUFFERING) {
                stablePlaybackSinceMs = 0L
            }
            handler.postDelayed(this, 5_000L)
        }
    }

    init {
        playerView.player = player
        playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        playerView.setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
        playerView.keepContentOnReset = true
        handler.postDelayed(qualityMonitor, 5_000L)
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
                if (released || firstFrameRecorded || sourceAttemptStartedAtMs == 0L) return
                firstFrameRecorded = true
                connectedSourceUrl = orderedSources.getOrNull(sourceIndex)?.url
                recordSourceSuccess(orderedSources.getOrNull(sourceIndex), (SystemClock.elapsedRealtime() - sourceAttemptStartedAtMs).coerceAtLeast(0L))
                handler.removeCallbacks(firstFrameWatchdog)
                lastFirstFrameMs = (SystemClock.elapsedRealtime() - sourceAttemptStartedAtMs).coerceAtLeast(0L)
                firstFrameCount++
                retryAttempt = 0
                allSourcesFailed = false
                onStatus("Video frame • " + lastFirstFrameMs + " ms • " + sourceLabel())
            }
        })
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_BUFFERING -> {
                        // A buffering episode breaks the continuous-stability window.
                        // Do not raise quality immediately after a short stall.
                        stablePlaybackSinceMs = 0L
                        if (hasReachedReady && firstFrameRecorded) recordSourceStall(orderedSources.getOrNull(sourceIndex))
                        onStatus("Buffering • " + sourceLabel())
                        scheduleWatchdog(if (hasReachedReady) STALL_TIMEOUT_MS else STARTUP_TIMEOUT_MS)
                    }
                    Player.STATE_READY -> {
                        hasReachedReady = true
                        handler.removeCallbacks(watchdog)
                        handler.removeCallbacks(firstFrameWatchdog)
                        handler.postDelayed(firstFrameWatchdog, FIRST_FRAME_TIMEOUT_MS)
                        onStatus("Ready • " + (activeChannel?.name ?: "Live TV") + " • " + sourceLabel())
                    }
                    Player.STATE_ENDED -> onStatus("Stream ended")
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    handler.removeCallbacks(watchdog)
                    if (!firstFrameRecorded) {
                        handler.removeCallbacks(firstFrameWatchdog)
                        handler.postDelayed(firstFrameWatchdog, FIRST_FRAME_TIMEOUT_MS)
                    }
                    onStatus("Playing • " + (activeChannel?.name ?: "Live TV") + " • " + sourceLabel())
                } else {
                    // Pause, rebuffer, or any interruption resets the quality ramp.
                    // Quality can rise again only after playback is continuously stable.
                    stablePlaybackSinceMs = 0L
                    if (player.playWhenReady && player.playbackState == Player.STATE_BUFFERING) {
                        scheduleWatchdog(if (hasReachedReady) STALL_TIMEOUT_MS else STARTUP_TIMEOUT_MS)
                    }
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                moveToNextSource(error.errorCodeName)
            }
        })
        try {
            if (Build.VERSION.SDK_INT >= 24) {
                connectivityManager.registerDefaultNetworkCallback(networkCallback)
            } else {
                val request = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
                connectivityManager.registerNetworkCallback(request, networkCallback)
            }
            networkCallbackRegistered = true
        } catch (_: Exception) {
            networkCallbackRegistered = false
        }
    }

    fun play(channel: TvChannel, preferredSourceUrl: String? = null) {
        session++
        pendingProbeCall?.cancel()
        pendingProbeCall = null
        val requestSession = session
        handler.removeCallbacks(watchdog)
        handler.removeCallbacks(firstFrameWatchdog)
        handler.removeCallbacks(recoveryRunnable)
        retryAttempt = 0
        allSourcesFailed = false
        userPaused = false
        val raw = if (channel.streamSources.isNotEmpty()) channel.streamSources else channel.streamUrls.map { StreamSource(it) }
        val candidateSources = raw.filter { it.url.startsWith("http://") || it.url.startsWith("https://") }
            .filterNot { it.tier.equals("DEAD", true) || it.tier.equals("UNCERTAIN", true) }
            .withIndex().sortedWith(compareBy<IndexedValue<StreamSource>> { sourceScore(it.value) }
                .thenBy { it.index }).map { it.value }
        val preferred = preferredSourceUrl?.let { url -> candidateSources.firstOrNull { it.url == url } }
        val ranked = if (preferred != null) listOf(preferred) + candidateSources.filterNot { it.url == preferred.url } else candidateSources
        if (ranked.isEmpty()) {
            onStatus("No verified playable source found")
            return
        }

        // Keep the current item alive while a lightweight HTTP probe checks the requested
        // channel. No second ExoPlayer or video decoder is allocated on low-RAM devices.
        val hasPreviousPlayback = activeChannel != null &&
            (player.isPlaying || (player.playWhenReady && player.playbackState != Player.STATE_IDLE))
        if (hasPreviousPlayback) {
            onStatus("Switching • checking " + channel.name + " sources…")
            probeNextSource(requestSession, channel, ranked, 0)
            return
        }
        activateChannel(requestSession, channel, ranked, 0)
    }

    private fun probeNextSource(requestSession: Int, channel: TvChannel, sources: List<StreamSource>, index: Int) {
        if (released || requestSession != session) return
        val source = sources.getOrNull(index)
        if (source == null) {
            handler.post {
                if (released || requestSession != session) return@post
                onStatus("Channel unavailable • previous channel is still playing")
            }
            return
        }
        switchExecutor.execute {
            var available = false
            try {
                val request = okhttp3.Request.Builder().url(source.url)
                    .header("Range", "bytes=0-1023")
                    .header("Cache-Control", "no-cache")
                    .get().build()
                val call = httpClient.newCall(request)
                pendingProbeCall = call
                call.timeout().timeout(3, TimeUnit.SECONDS)
                call.execute().use { response ->
                    val body = response.body
                    if (response.isSuccessful && body != null) {
                        available = body.byteStream().read() >= 0
                    }
                }
                if (pendingProbeCall === call) pendingProbeCall = null
            } catch (_: Exception) {
                available = false
            }
            handler.post {
                if (released || requestSession != session) return@post
                if (available) {
                    onStatus("Connected • opening " + channel.name)
                    activateChannel(requestSession, channel, sources, index)
                } else {
                    onStatus("Source slow/unavailable • checking backup " + (index + 2))
                    probeNextSource(requestSession, channel, sources, index + 1)
                }
            }
        }
    }

    private fun activateChannel(requestSession: Int, channel: TvChannel, sources: List<StreamSource>, startIndex: Int) {
        if (released || requestSession != session) return
        orderedSources = sources
        activeChannel = channel.copy(streamUrls = orderedSources.map { it.url }, streamSources = orderedSources)
        sourceIndex = startIndex.coerceIn(0, orderedSources.lastIndex)
        fallbackCount = startIndex
        lastFailureReason = ""
        lastFirstFrameMs = -1L
        sourceAttemptStartedAtMs = 0L
        sourceAttemptFailed = false
        firstFrameRecorded = false
        connectedSourceUrl = null
        stablePlaybackSinceMs = 0L
        hasReachedReady = false
        setQualityCap(480)
        startCurrentSource(requestSession)
    }

    private fun startCurrentSource(expectedSession: Int) {
        if (released || expectedSession != session) return
        val source = orderedSources.getOrNull(sourceIndex) ?: return
        handler.removeCallbacks(watchdog)
        handler.removeCallbacks(firstFrameWatchdog)
        hasReachedReady = false
        stablePlaybackSinceMs = 0L
        sourceAttemptStartedAtMs = SystemClock.elapsedRealtime()
        sourceAttemptFailed = false
        firstFrameRecorded = false
        val path = Uri.parse(source.url).path.orEmpty().lowercase()
        val item = MediaItem.Builder().setUri(Uri.parse(source.url))
        if (path.endsWith(".m3u8")) item.setMimeType("application/x-mpegURL")
        if (path.endsWith(".mpd")) item.setMimeType("application/dash+xml")
        if (!path.endsWith(".mpd")) item.setLiveConfiguration(
            MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(3_000L).build())
        onStatus("Trying " + sourceLabel() + " • " + (sourceIndex + 1) + "/" + orderedSources.size)
        // Replacing the media item already clears the previous item; avoid an extra stop/reset.
        player.setMediaItem(item.build())
        player.prepare()
        player.playWhenReady = true
        scheduleWatchdog(STARTUP_TIMEOUT_MS)
    }

    private fun scheduleWatchdog(timeoutMs: Long) {
        handler.removeCallbacks(watchdog)
        if (player.playWhenReady) handler.postDelayed(watchdog, timeoutMs)
    }

    private fun moveToNextSource(reason: String) {
        if (released || sourceAttemptFailed) return
        sourceAttemptFailed = true
        recordSourceFailure(orderedSources.getOrNull(sourceIndex))
        failedSourceCount++
        if (sourceIndex >= orderedSources.lastIndex) {
            lastFailureReason = reason
            handler.removeCallbacks(watchdog)
            onStatus("All " + orderedSources.size + " sources failed • " + reason)
            scheduleRecoveryRetry()
            return
        }
        fallbackCount++
        lastFailureReason = reason
        sourceIndex++
        onStatus("Source failed • Trying " + sourceLabel() + " • Fallback " + fallbackCount)
        startCurrentSource(session)
    }

    private fun scheduleRecoveryRetry() {
        if (released || userPaused || activeChannel == null) return
        allSourcesFailed = true
        val multiplier = 1L shl retryAttempt.coerceAtMost(3)
        val delayMs = (5_000L * multiplier).coerceAtMost(30_000L)
        retryAttempt = (retryAttempt + 1).coerceAtMost(4)
        handler.removeCallbacks(recoveryRunnable)
        handler.postDelayed(recoveryRunnable, delayMs)
        onStatus("All sources unavailable • automatic retry in ${delayMs / 1_000L}s")
    }

    private fun sourceHistoryKey(source: StreamSource): String = "src_" + source.url.hashCode().toUInt().toString(16)

    private fun sourceScore(source: StreamSource): Long {
        val prior = when (source.tier.uppercase()) {
            "STRONG" -> 1_400L; "MEDIUM" -> 3_400L; "SLOW" -> 5_800L; "WEAK" -> 8_000L; else -> 9_500L
        } + when {
            source.provider.contains("ayna", true) -> -250L
            source.provider.contains("akash", true) -> 450L
            else -> 0L
        }
        val key = sourceHistoryKey(source)
        val successes = autotunePrefs.getInt("${key}_ok", 0)
        val failures = autotunePrefs.getInt("${key}_fail", 0)
        val stalls = autotunePrefs.getInt("${key}_stall", 0)
        val averageStartup = autotunePrefs.getLong("${key}_startup", -1L)
        if (successes == 0 && failures == 0 && stalls == 0) return prior
        val measured = if (averageStartup >= 0L) averageStartup else prior
        val reliabilityPenalty = (failures * 3_500L + stalls * 1_200L).coerceAtMost(12_000L)
        // Blend measured performance with the playlist's initial tier for safer cold-start learning.
        return ((measured * 7L + prior * 3L) / 10L) + reliabilityPenalty
    }

    private fun recordSourceSuccess(source: StreamSource?, startupMs: Long) {
        if (source == null) return
        val key = sourceHistoryKey(source)
        val oldCount = autotunePrefs.getInt("${key}_ok", 0)
        val oldAverage = autotunePrefs.getLong("${key}_startup", -1L)
        val newAverage = if (oldAverage < 0L) startupMs else ((oldAverage * oldCount + startupMs) / (oldCount + 1L))
        // Successful playback gradually clears old penalties so a recovered source can earn trust again.
        val oldFailures = autotunePrefs.getInt("${key}_fail", 0)
        val oldStalls = autotunePrefs.getInt("${key}_stall", 0)
        autotunePrefs.edit().putInt("${key}_ok", oldCount + 1).putLong("${key}_startup", newAverage)
            .putInt("${key}_fail", (oldFailures - 1).coerceAtLeast(0))
            .putInt("${key}_stall", (oldStalls - 1).coerceAtLeast(0)).apply()
    }

    private fun recordSourceFailure(source: StreamSource?) {
        if (source == null) return
        val key = sourceHistoryKey(source)
        autotunePrefs.edit().putInt("${key}_fail", autotunePrefs.getInt("${key}_fail", 0) + 1).apply()
    }

    private fun recordSourceStall(source: StreamSource?) {
        if (source == null) return
        val key = sourceHistoryKey(source)
        autotunePrefs.edit().putInt("${key}_stall", autotunePrefs.getInt("${key}_stall", 0) + 1).apply()
    }

    private fun setQualityCap(height: Int) {
        qualityLevel = height
        val width = when (height) { 480 -> 854; 720 -> 1280; else -> 1920 }
        trackSelector.setParameters(trackSelector.buildUponParameters().setMaxVideoSize(width, height).build())
    }

    private fun sourceLabel(): String {
        val source = orderedSources.getOrNull(sourceIndex) ?: return "No server"
        val provider = source.provider.takeIf { it.isNotBlank() && !it.equals("Unknown", true) }
            ?: "Source " + (sourceIndex + 1)
        val tier = source.tier.takeIf { it.isNotBlank() && !it.equals("UNKNOWN", true) }
        return if (tier == null) provider else provider + " • " + tier
    }
    fun currentChannel() = activeChannel
    fun currentSourceLabel() = sourceLabel()
    fun currentSourceProvider() = orderedSources.getOrNull(sourceIndex)?.provider ?: "Unknown"
    fun currentSourceTier() = orderedSources.getOrNull(sourceIndex)?.tier ?: "UNKNOWN"
    fun currentSourceIndex() = sourceIndex
    fun currentSourceUrl() = orderedSources.getOrNull(sourceIndex)?.url
    fun currentConnectedSourceUrl() = connectedSourceUrl
    fun totalSources() = orderedSources.size
    fun fallbackAttempts() = fallbackCount
    fun failureReason() = lastFailureReason
    fun lastFirstFrameMs() = lastFirstFrameMs
    fun firstFrameCount() = firstFrameCount
    fun failedSourceCount() = failedSourceCount
    fun bandwidthEstimateMbps() = String.format(java.util.Locale.US, "%.1f", bandwidthMeter.bitrateEstimate / 1_000_000.0)
    fun isPlaying() = player.isPlaying
    fun pause() {
        userPaused = true
        handler.removeCallbacks(watchdog)
        handler.removeCallbacks(firstFrameWatchdog)
        handler.removeCallbacks(recoveryRunnable)
        player.pause()
    }
    fun resume() {
        userPaused = false
        if (allSourcesFailed) {
            handler.removeCallbacks(recoveryRunnable)
            retryAttempt = 0
            allSourcesFailed = false
            sourceIndex = 0
            startCurrentSource(session)
        } else {
            player.play()
        }
    }
    fun release() {
        released = true
        pendingProbeCall?.cancel()
        pendingProbeCall = null
        handler.removeCallbacks(watchdog)
        handler.removeCallbacks(firstFrameWatchdog)
        handler.removeCallbacks(qualityMonitor)
        handler.removeCallbacks(recoveryRunnable)
        if (networkCallbackRegistered) {
            try { connectivityManager.unregisterNetworkCallback(networkCallback) } catch (_: Exception) { }
            networkCallbackRegistered = false
        }
        playerView.player = null
        player.release()
        switchExecutor.shutdownNow()
        httpClient.dispatcher.executorService.shutdown()
        httpClient.connectionPool.evictAll()
    }

    private fun tierRank(tier: String) = when (tier.uppercase()) {
        "STRONG" -> 0; "MEDIUM" -> 1; "SLOW" -> 2; "WEAK" -> 3; else -> 4
    }
    private fun providerRank(provider: String) = when {
        provider.contains("ayna", true) -> 0
        provider.contains("akash", true) -> 2
        else -> 1
    }
    companion object {
        private const val STARTUP_TIMEOUT_MS = 6_000L
        private const val STALL_TIMEOUT_MS = 8_000L
        private const val FIRST_FRAME_TIMEOUT_MS = 4_000L
    }
}
