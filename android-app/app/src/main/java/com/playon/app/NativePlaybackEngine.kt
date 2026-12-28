package com.playon.app

import android.content.Context
import android.net.Uri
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

class NativePlaybackEngine(context: Context, private val playerView: PlayerView, private val onStatus: (String) -> Unit) {
    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val history = PlaybackHistoryStore(appContext)
    // Keep a reusable connection pool, but fail a dead connection quickly so fallback can begin.
    private val httpClient = OkHttpClient.Builder().connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS).retryOnConnectionFailure(true).build()
    private val dataSource = DefaultDataSource.Factory(appContext,
        OkHttpDataSource.Factory(httpClient).setUserAgent("PlayON-Android/2.0"))
    private val bandwidthMeter = DefaultBandwidthMeter.Builder(appContext).build()
    private val trackSelector = DefaultTrackSelector(appContext).apply {
        setParameters(buildUponParameters().setMaxVideoSize(854, 480).build())
    }
    // Conservative low startup buffer: quick first frame without making rebuffer recovery fragile.
    // minBufferMs must be >= bufferForPlaybackAfterRebufferMs in Media3.
    private val loadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(1_200, 12_000, 250, 1_000)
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
    private var stablePlaybackSinceMs = 0L
    private var hasReachedReady = false
    private var qualityLevel = 480
    private var sourceAttemptStartedAtMs = 0L
    private var sourceAttemptFailed = false
    private var firstFrameRecorded = false
    private var lastFirstFrameMs = -1L
    private var firstFrameCount = 0
    private var failedSourceCount = 0
    private var stallStartedAtMs = 0L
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
        handler.postDelayed(qualityMonitor, 5_000L)
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
                if (released || firstFrameRecorded || sourceAttemptStartedAtMs == 0L) return
                firstFrameRecorded = true
                handler.removeCallbacks(firstFrameWatchdog)
                lastFirstFrameMs = (SystemClock.elapsedRealtime() - sourceAttemptStartedAtMs).coerceAtLeast(0L)
                firstFrameCount++
                orderedSources.getOrNull(sourceIndex)?.let { history.recordFirstFrame(it, lastFirstFrameMs) }
                onStatus("Video frame • " + lastFirstFrameMs + " ms • " + sourceLabel())
            }
        })
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_BUFFERING -> {
                        if (hasReachedReady && stallStartedAtMs == 0L) {
                            stallStartedAtMs = SystemClock.elapsedRealtime()
                        }
                        onStatus("Buffering • " + sourceLabel())
                        scheduleWatchdog(if (hasReachedReady) STALL_TIMEOUT_MS else STARTUP_TIMEOUT_MS)
                    }
                    Player.STATE_READY -> {
                        finishStall()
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
                } else if (player.playWhenReady && player.playbackState == Player.STATE_BUFFERING) {
                    scheduleWatchdog(if (hasReachedReady) STALL_TIMEOUT_MS else STARTUP_TIMEOUT_MS)
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                moveToNextSource(error.errorCodeName)
            }
        })
    }

    fun play(channel: TvChannel) {
        session++
        handler.removeCallbacks(watchdog)
        val raw = if (channel.streamSources.isNotEmpty()) channel.streamSources else channel.streamUrls.map { StreamSource(it) }
        val eligible = raw.filter { it.url.startsWith("http://") || it.url.startsWith("https://") }
            .filterNot { it.tier.equals("DEAD", true) || it.tier.equals("UNCERTAIN", true) }
        // A temporarily cooling source moves behind healthy sources. If every source is cooling,
        // the earliest-to-recover source is still attempted rather than leaving the channel blank.
        orderedSources = eligible.withIndex().sortedWith(
            compareBy<IndexedValue<StreamSource>> { history.stats(it.value).cooldownUntilMs
                .takeIf { until -> until > System.currentTimeMillis() } ?: 0L }
                .thenBy { tierRank(it.value.tier) }
                .thenBy { providerRank(it.value.provider) }
                .thenByDescending { history.score(it.value) }
                .thenBy { it.index }
        ).map { it.value }
        activeChannel = channel.copy(streamUrls = orderedSources.map { it.url }, streamSources = orderedSources)
        sourceIndex = 0
        fallbackCount = 0
        lastFailureReason = ""
        lastFirstFrameMs = -1L
        sourceAttemptStartedAtMs = 0L
        sourceAttemptFailed = false
        firstFrameRecorded = false
        stablePlaybackSinceMs = 0L
        hasReachedReady = false
        setQualityCap(480)
        if (orderedSources.isEmpty()) {
            onStatus("No verified playable source found")
            return
        }
        startCurrentSource(session)
    }

    private fun startCurrentSource(expectedSession: Int) {
        if (released || expectedSession != session) return
        val source = orderedSources.getOrNull(sourceIndex) ?: return
        handler.removeCallbacks(watchdog)
        handler.removeCallbacks(firstFrameWatchdog)
        hasReachedReady = false
        stablePlaybackSinceMs = 0L
        stallStartedAtMs = 0L
        sourceAttemptStartedAtMs = SystemClock.elapsedRealtime()
        sourceAttemptFailed = false
        firstFrameRecorded = false
        history.recordAttempt(source)
        val path = Uri.parse(source.url).path.orEmpty().lowercase()
        val item = MediaItem.Builder().setUri(Uri.parse(source.url))
        if (path.endsWith(".m3u8")) item.setMimeType("application/x-mpegURL")
        if (path.endsWith(".mpd")) item.setMimeType("application/dash+xml")
        if (!path.endsWith(".mpd")) item.setLiveConfiguration(
            MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(1_500L).build())
        onStatus("Trying " + sourceLabel() + " • " + (sourceIndex + 1) + "/" + orderedSources.size)
        player.stop()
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
        finishStall()
        orderedSources.getOrNull(sourceIndex)?.let { history.recordFailure(it) }
        failedSourceCount++
        if (sourceIndex >= orderedSources.lastIndex) {
            lastFailureReason = reason
            handler.removeCallbacks(watchdog)
            onStatus("All " + orderedSources.size + " sources failed • " + reason)
            return
        }
        fallbackCount++
        lastFailureReason = reason
        sourceIndex++
        onStatus("Source failed • Trying " + sourceLabel() + " • Fallback " + fallbackCount)
        startCurrentSource(session)
    }

    private fun finishStall() {
        if (stallStartedAtMs == 0L) return
        val duration = (SystemClock.elapsedRealtime() - stallStartedAtMs).coerceAtLeast(0L)
        orderedSources.getOrNull(sourceIndex)?.let { history.recordStall(it, duration) }
        stallStartedAtMs = 0L
    }

    private fun setQualityCap(height: Int) {
        qualityLevel = height
        val width = when (height) { 480 -> 854; 720 -> 1280; else -> 1920 }
        trackSelector.setParameters(trackSelector.buildUponParameters().setMaxVideoSize(width, height).build())
    }

    private fun sourceLabel(): String =
        if (orderedSources.isEmpty()) "No server" else "Server ${sourceIndex + 1}"
    fun currentSourceLabel() = sourceLabel()
    fun currentSourceProvider() = orderedSources.getOrNull(sourceIndex)?.provider ?: "Unknown"
    fun currentSourceTier() = orderedSources.getOrNull(sourceIndex)?.tier ?: "UNKNOWN"
    fun currentSourceIndex() = sourceIndex
    fun totalSources() = orderedSources.size
    fun fallbackAttempts() = fallbackCount
    fun failureReason() = lastFailureReason
    fun lastFirstFrameMs() = lastFirstFrameMs
    fun firstFrameCount() = firstFrameCount
    fun failedSourceCount() = failedSourceCount
    fun performanceProfile() = history.profileLabel()
    fun currentSourceHistorySummary(): String {
        val source = orderedSources.getOrNull(sourceIndex) ?: return "No source history"
        val s = history.stats(source)
        val success = if (s.attempts == 0) "Not enough samples" else
            "${(s.successRate * 100.0).toInt()}% (${s.successes}/${s.attempts})"
        val average = if (s.firstFrameSamples == 0) "Not measured" else "${s.averageFirstFrameMs} ms"
        val cooldown = (s.cooldownUntilMs - System.currentTimeMillis()).coerceAtLeast(0L)
        return "Profile: ${history.profileLabel()}\nAttempts: ${s.attempts} • Failures: ${s.failures}" +
            "\nStartup success: $success\nAverage first frame: $average" +
            "\nStalls: ${s.stallCount} • Total stall: ${s.totalStallMs} ms" +
            (if (cooldown > 0L) "\nCooldown remaining: ${cooldown / 1_000}s" else "")
    }
    fun bandwidthEstimateMbps() = String.format(java.util.Locale.US, "%.1f", bandwidthMeter.bitrateEstimate / 1_000_000.0)
    fun isPlaying() = player.isPlaying
    fun pause() { handler.removeCallbacks(watchdog); player.pause() }

    /** Stop all media/network activity when the Activity is no longer visible. */
    fun stopPlayback() {
        handler.removeCallbacks(watchdog)
        handler.removeCallbacks(firstFrameWatchdog)
        handler.removeCallbacks(qualityMonitor)
        player.playWhenReady = false
        player.stop()
        player.clearMediaItems()
        hasReachedReady = false
        stablePlaybackSinceMs = 0L
        stallStartedAtMs = 0L
        sourceAttemptStartedAtMs = 0L
        firstFrameRecorded = false
        onStatus("Playback stopped • App in background")
    }

    fun resume() {
        val channel = activeChannel
        if (channel != null) play(channel) else player.play()
    }
    fun release() {
        released = true
        handler.removeCallbacks(watchdog)
        handler.removeCallbacks(firstFrameWatchdog)
        handler.removeCallbacks(qualityMonitor)
        playerView.player = null
        player.release()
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
        private const val STARTUP_TIMEOUT_MS = 3_500L
        private const val STALL_TIMEOUT_MS = 3_500L
        private const val FIRST_FRAME_TIMEOUT_MS = 3_500L
    }
}
