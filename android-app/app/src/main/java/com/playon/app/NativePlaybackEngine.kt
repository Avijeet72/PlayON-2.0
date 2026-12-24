package com.playon.app

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import android.widget.FrameLayout
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

@OptIn(UnstableApi::class)
class NativePlaybackEngine(
    private val context: Context,
    private val textureView: TextureView,
    private val onEvent: (String, String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null
    private var currentUrl: String? = null
    private var lastVolume = 0.70f
    private var muted = false
    private var maxVideoHeight = Int.MAX_VALUE

    private val progressTask = object : Runnable {
        override fun run() {
            val active = player ?: return
            val position = active.currentPosition.coerceAtLeast(0L)
            val duration = active.duration
            val durationValue = if (duration == C.TIME_UNSET || duration < 0L) -1L else duration
            onEvent("time", """{"positionMs":$position,"durationMs":$durationValue}""")
            if (active.isPlaying || active.playWhenReady) mainHandler.postDelayed(this, 500L)
        }
    }

    private fun createPlayer(): ExoPlayer {
        player?.let { return it }
        val client = OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
        val httpFactory = OkHttpDataSource.Factory(client).setUserAgent("PlayON-Android/1.2.0")
        val dataSourceFactory = DefaultDataSource.Factory(context, httpFactory)

        // Initial fast-start tuning for real-device measurement, not copied Chitra values.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(2_000, 10_000, 700, 1_800)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        val renderers = DefaultRenderersFactory(context).setEnableDecoderFallback(true)
        val sourceFactory = DefaultMediaSourceFactory(dataSourceFactory)
        val created = ExoPlayer.Builder(context, renderers)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(sourceFactory)
            .build()

        created.setVideoTextureView(textureView)
        created.volume = if (muted) 0f else lastVolume
        created.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> onEvent("waiting", "{}")
                    Player.STATE_READY -> onEvent("ready", "{}")
                    Player.STATE_ENDED -> onEvent("ended", "{}")
                }
                if (playbackState == Player.STATE_READY && created.playWhenReady) {
                    mainHandler.removeCallbacks(progressTask)
                    mainHandler.post(progressTask)
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                // ExoPlayer also reports isPlaying=false while it is buffering.
                // Do not mark the HTML media element as paused unless playback
                // was actually paused by the user or the app.
                if (isPlaying) {
                    onEvent("playing", "{}")
                    mainHandler.removeCallbacks(progressTask)
                    mainHandler.post(progressTask)
                } else if (!created.playWhenReady) {
                    onEvent("paused", "{}")
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                val payload = """{"width":""" + videoSize.width + ""","height":""" + videoSize.height + "}"
                onEvent("videoSize", payload)
            }

            override fun onPlayerError(error: PlaybackException) {
                val message = error.message.orEmpty()
                    .replace("\\", "\\\\")
                    .replace("\"", "\\\"")
                    .replace("\n", " ")
                val payload = """{"message":"$message","code":""" + error.errorCode + "}"
                onEvent("error", payload)
            }
        })
        player = created
        return created
    }

    fun play(url: String) {
        val parsed = runCatching { Uri.parse(url) }.getOrNull()
        if (parsed == null || parsed.scheme !in listOf("http", "https") || parsed.host.isNullOrBlank()) {
            onEvent("error", """{"message":"Invalid stream URL","code":-1}""")
            return
        }
        val active = createPlayer()
        currentUrl = url
        textureView.visibility = TextureView.VISIBLE
        active.stop()
        active.clearMediaItems()

        val path = parsed.path.orEmpty().lowercase()
        val item = MediaItem.Builder().setUri(parsed)
        when {
            path.endsWith(".mpd") -> item.setMimeType(MimeTypes.APPLICATION_MPD)
            path.endsWith(".m3u8") -> item.setMimeType(MimeTypes.APPLICATION_M3U8)
            path.substringAfterLast('/').let { !it.contains('.') } -> item.setMimeType(MimeTypes.APPLICATION_M3U8)
        }
        if (!path.endsWith(".mpd")) {
            item.setLiveConfiguration(
                MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(2_000L).build()
            )
        }
        active.setMediaItem(item.build())
        active.prepare()
        active.playWhenReady = true
        mainHandler.removeCallbacks(progressTask)
        mainHandler.postDelayed(progressTask, 500L)
    }

    fun stop() {
        mainHandler.removeCallbacks(progressTask)
        currentUrl = null
        player?.run {
            playWhenReady = false
            stop()
            clearMediaItems()
        }
        textureView.visibility = TextureView.GONE
    }

    fun pause() { player?.pause() }
    fun resume() { player?.play() }

    fun seekTo(seconds: Double) {
        if (seconds.isFinite() && seconds >= 0.0) {
            player?.seekTo((seconds * 1_000.0).roundToInt().toLong())
        }
    }

    fun setVolume(value: Float) {
        lastVolume = value.coerceIn(0f, 1f)
        player?.volume = if (muted) 0f else lastVolume
    }

    fun setMuted(value: Boolean) {
        muted = value
        player?.volume = if (muted) 0f else lastVolume
    }

    fun setQuality(mode: String) {
        maxVideoHeight = when (mode.lowercase()) {
            "480p" -> 480
            "720p" -> 720
            "1080p" -> 1080
            else -> Int.MAX_VALUE
        }
        player?.let { active ->
            active.trackSelectionParameters = active.trackSelectionParameters
                .buildUpon()
                .setMaxVideoSize(Int.MAX_VALUE, maxVideoHeight)
                .build()
        }
    }

    fun updateBounds(leftCss: Double, topCss: Double, widthCss: Double, heightCss: Double, scale: Float) {
        if (widthCss <= 0.0 || heightCss <= 0.0) {
            textureView.visibility = TextureView.GONE
            return
        }
        val factor = scale.coerceAtLeast(0.5f)
        val params = FrameLayout.LayoutParams(
            (widthCss * factor).roundToInt().coerceAtLeast(1),
            (heightCss * factor).roundToInt().coerceAtLeast(1)
        )
        params.leftMargin = (leftCss * factor).roundToInt()
        params.topMargin = (topCss * factor).roundToInt()
        textureView.layoutParams = params
        if (currentUrl != null) textureView.visibility = TextureView.VISIBLE
    }

    fun release() {
        mainHandler.removeCallbacks(progressTask)
        player?.let {
            it.clearVideoTextureView(textureView)
            it.release()
        }
        player = null
        currentUrl = null
        textureView.visibility = TextureView.GONE
    }
}
