package com.playon.app

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class NativePlaybackEngine(context: Context, private val playerView: PlayerView, private val onStatus: (String) -> Unit) {
    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val httpClient = OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS).retryOnConnectionFailure(true).build()
    private val dataSource = DefaultDataSource.Factory(appContext,
        OkHttpDataSource.Factory(httpClient).setUserAgent("PlayON-Android/2.0"))
    private val bandwidthMeter = DefaultBandwidthMeter.Builder(appContext).build()
    private val trackSelector = DefaultTrackSelector(appContext).apply {
        setParameters(buildUponParameters().setMaxVideoSize(1280, 720).build())
    }
    private val loadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(2_000, 25_000, 1_000, 2_500)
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
    private var qualityRaisedTo1080 = false
    private val qualityMonitor = object : Runnable {
        override fun run() {
            if (released) return
            if (player.isPlaying) {
                if (stablePlaybackSinceMs == 0L) stablePlaybackSinceMs = android.os.SystemClock.elapsedRealtime()
                val stableFor = android.os.SystemClock.elapsedRealtime() - stablePlaybackSinceMs
                val estimate = bandwidthMeter.bitrateEstimate
                if (!qualityRaisedTo1080 && stableFor >= 30_000L && estimate >= 9_000_000L) {
                    trackSelector.setParameters(trackSelector.buildUponParameters().setMaxVideoSize(1920, 1080).build())
                    qualityRaisedTo1080 = true
                    onStatus("Network stable • allowing up to 1080p")
                } else if (qualityRaisedTo1080 && estimate < 6_000_000L) {
                    trackSelector.setParameters(trackSelector.buildUponParameters().setMaxVideoSize(1280, 720).build())
                    qualityRaisedTo1080 = false
                    onStatus("Network weaker • limiting quality to 720p")
                }
            } else if (player.playWhenReady && player.playbackState == Player.STATE_BUFFERING) {
                stablePlaybackSinceMs = 0L
            }
            handler.postDelayed(this, 10_000L)
        }
    }
    private val watchdog = Runnable {
        if (!released && player.playWhenReady && player.playbackState == Player.STATE_BUFFERING) {
            moveToNextSource("No playback progress within timeout")
        }
    }

    init {
        playerView.player = player
        playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        playerView.setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
        handler.postDelayed(qualityMonitor, 10_000L)
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_BUFFERING -> { onStatus("Buffering • " + sourceLabel()); scheduleWatchdog() }
                    Player.STATE_READY -> { handler.removeCallbacks(watchdog); onStatus("Ready • " + (activeChannel?.name ?: "Live TV") + " • " + sourceLabel()) }
                    Player.STATE_ENDED -> onStatus("Stream ended")
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    handler.removeCallbacks(watchdog)
                    onStatus("Playing • " + (activeChannel?.name ?: "Live TV") + " • " + sourceLabel())
                } else if (player.playWhenReady && player.playbackState == Player.STATE_BUFFERING) scheduleWatchdog()
            }
            override fun onPlayerError(error: PlaybackException) { moveToNextSource(error.errorCodeName) }
        })
    }

    fun play(channel: TvChannel) {
        session++
        handler.removeCallbacks(watchdog)
        val raw = if (channel.streamSources.isNotEmpty()) channel.streamSources else channel.streamUrls.map { StreamSource(it) }
        orderedSources = raw.filter { it.url.startsWith("http://") || it.url.startsWith("https://") }
            .filterNot { it.tier.equals("DEAD", true) || it.tier.equals("UNCERTAIN", true) }
            .withIndex().sortedWith(compareBy<IndexedValue<StreamSource>> { tierRank(it.value.tier) }
                .thenBy { providerRank(it.value.provider) }.thenBy { it.index }).map { it.value }
        activeChannel = channel.copy(streamUrls = orderedSources.map { it.url }, streamSources = orderedSources)
        sourceIndex = 0; fallbackCount = 0; lastFailureReason = ""
        stablePlaybackSinceMs = 0L
        qualityRaisedTo1080 = false
        trackSelector.setParameters(trackSelector.buildUponParameters().setMaxVideoSize(1280, 720).build())
        if (orderedSources.isEmpty()) { onStatus("No verified playable source found"); return }
        startCurrentSource(session)
    }

    private fun startCurrentSource(expectedSession: Int) {
        if (released || expectedSession != session) return
        val source = orderedSources.getOrNull(sourceIndex) ?: return
        handler.removeCallbacks(watchdog)
        val path = Uri.parse(source.url).path.orEmpty().lowercase()
        val item = MediaItem.Builder().setUri(Uri.parse(source.url))
        if (path.endsWith(".m3u8")) item.setMimeType("application/x-mpegURL")
        if (path.endsWith(".mpd")) item.setMimeType("application/dash+xml")
        if (!path.endsWith(".mpd")) item.setLiveConfiguration(
            MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(2_000L).build())
        onStatus("Trying " + sourceLabel() + " • " + (sourceIndex + 1) + "/" + orderedSources.size)
        player.stop()
        player.setMediaItem(item.build())
        player.prepare()
        player.playWhenReady = true
        scheduleWatchdog()
    }

    private fun scheduleWatchdog() {
        handler.removeCallbacks(watchdog)
        if (player.playWhenReady) handler.postDelayed(watchdog, FALLBACK_TIMEOUT_MS)
    }

    private fun moveToNextSource(reason: String) {
        if (released) return
        if (sourceIndex >= orderedSources.lastIndex) {
            lastFailureReason = reason
            handler.removeCallbacks(watchdog)
            onStatus("All " + orderedSources.size + " sources failed • " + reason)
            return
        }
        fallbackCount++; lastFailureReason = reason; sourceIndex++
        onStatus("Source failed • Trying " + sourceLabel() + " • Fallback " + fallbackCount)
        startCurrentSource(session)
    }

    private fun sourceLabel(): String {
        val source = orderedSources.getOrNull(sourceIndex) ?: return "No source"
        return source.provider + " " + source.tier
    }
    fun currentSourceProvider() = orderedSources.getOrNull(sourceIndex)?.provider ?: "Unknown"
    fun currentSourceTier() = orderedSources.getOrNull(sourceIndex)?.tier ?: "UNKNOWN"
    fun currentSourceIndex() = sourceIndex
    fun totalSources() = orderedSources.size
    fun fallbackAttempts() = fallbackCount
    fun failureReason() = lastFailureReason
    fun isPlaying() = player.isPlaying
    fun pause() { handler.removeCallbacks(watchdog); player.pause() }
    fun resume() = player.play()
    fun release() {
        released = true; handler.removeCallbacks(watchdog); handler.removeCallbacks(qualityMonitor)
        playerView.player = null; player.release()
        httpClient.dispatcher.executorService.shutdown(); httpClient.connectionPool.evictAll()
    }

    private fun tierRank(tier: String) = when (tier.uppercase()) {
        "STRONG" -> 0; "MEDIUM" -> 1; "SLOW" -> 2; "WEAK" -> 3; else -> 4
    }
    private fun providerRank(provider: String) = when {
        provider.contains("ayna", true) -> 0
        provider.contains("akash", true) -> 2
        else -> 1
    }
    companion object { private const val FALLBACK_TIMEOUT_MS = 8_000L }
}
