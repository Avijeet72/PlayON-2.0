package com.playon.app

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class NativePlaybackEngine(
    context: Context,
    private val playerView: PlayerView,
    private val onStatus: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
    private val dataSource = DefaultDataSource.Factory(
        appContext,
        OkHttpDataSource.Factory(httpClient).setUserAgent("PlayON-Android/2.0")
    )
    private val loadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(1_500, 12_000, 500, 1_500)
        .setPrioritizeTimeOverSizeThresholds(true)
        .build()
    private val player = ExoPlayer.Builder(appContext)
        .setLoadControl(loadControl)
        .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
        .build()

    private var activeChannel: TvChannel? = null
    private var sourceIndex = 0
    private var isTryingFallback = false

    init {
        playerView.player = player
        playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        playerView.setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_BUFFERING -> onStatus("Buffering…")
                    Player.STATE_READY -> {
                        val channel = activeChannel?.name ?: "Live TV"
                        onStatus("Playing • $channel • Source ${sourceIndex + 1}/${activeChannel?.streamUrls?.size ?: 1}")
                        isTryingFallback = false
                    }
                    Player.STATE_ENDED -> onStatus("Stream ended")
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                val channel = activeChannel?.name ?: "Live TV"
                if (isPlaying) {
                    onStatus("Playing • $channel • Source ${sourceIndex + 1}/${activeChannel?.streamUrls?.size ?: 1}")
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val sources = activeChannel?.streamUrls.orEmpty()
                if (sourceIndex + 1 < sources.size) {
                    sourceIndex++
                    isTryingFallback = true
                    onStatus("Source failed • Trying backup ${sourceIndex + 1}/${sources.size}")
                    startCurrentSource()
                } else {
                    onStatus("Unable to play this channel: ${error.errorCodeName}")
                }
            }
        })
    }

    fun play(channel: TvChannel) {
        val sources = channel.streamUrls.filter { it.startsWith("http://") || it.startsWith("https://") }
        if (sources.isEmpty()) {
            onStatus("No playable source found")
            return
        }
        activeChannel = channel.copy(streamUrls = sources)
        sourceIndex = 0
        isTryingFallback = false
        startCurrentSource()
    }

    private fun startCurrentSource() {
        val url = activeChannel?.streamUrls?.getOrNull(sourceIndex) ?: return
        val uri = Uri.parse(url)
        val path = uri.path.orEmpty().lowercase()
        val item = MediaItem.Builder().setUri(uri)
        if (path.endsWith(".m3u8")) item.setMimeType("application/x-mpegURL")
        if (path.endsWith(".mpd")) item.setMimeType("application/dash+xml")
        if (!path.endsWith(".mpd")) {
            item.setLiveConfiguration(
                MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(2_000L).build()
            )
        }
        player.stop()
        player.setMediaItem(item.build())
        player.prepare()
        player.playWhenReady = true
    }

    fun isPlaying(): Boolean = player.isPlaying
    fun pause() = player.pause()
    fun resume() = player.play()
    fun release() {
        playerView.player = null
        player.release()
        httpClient.dispatcher.executorService.shutdown()
        httpClient.connectionPool.evictAll()
    }
}
