package com.playon.tv

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var webView: WebView
    private lateinit var playerView: PlayerView
    private var exoPlayer: ExoPlayer? = null
    private var currentMode = "stretch"

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(9, 9, 9)
        window.navigationBarColor = Color.BLACK

        root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        setContentView(root)

        webView = WebView(this)
        webView.setBackgroundColor(Color.BLACK)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.mediaPlaybackRequiresUserGesture = false
        webView.settings.loadsImagesAutomatically = true
        webView.settings.useWideViewPort = true
        webView.settings.loadWithOverviewMode = true
        webView.addJavascriptInterface(PlayONBridge(), "PlayONNative")
        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                updatePlayerBounds()
            }
        }
        root.addView(webView, FrameLayout.LayoutParams(-1, -1))

        playerView = PlayerView(this).apply {
            useController = false
            setShutterBackgroundColor(Color.BLACK)
            setBackgroundColor(Color.BLACK)
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
            isFocusable = false
            isFocusableInTouchMode = false
            visibility = View.GONE
        }
        root.addView(playerView, FrameLayout.LayoutParams(1, 1, Gravity.TOP or Gravity.START))

        webView.loadUrl("https://android-exoplayer.playon-2-0.pages.dev/")
    }

    private inner class PlayONBridge {
        @JavascriptInterface
        fun play(url: String, name: String, boundsJson: String, mode: String, format: String) {
            runOnUiThread {
                currentMode = mode
                updateBounds(boundsJson)
                startExo(url, format)
            }
        }

        @JavascriptInterface
        fun stop() {
            runOnUiThread {
                exoPlayer?.stop()
                playerView.visibility = View.GONE
            }
        }

        @JavascriptInterface
        fun updateBounds(boundsJson: String) {
            runOnUiThread { updateBoundsInternal(boundsJson) }
        }

        @JavascriptInterface
        fun setVideoMode(mode: String) {
            runOnUiThread {
                currentMode = mode
                playerView.resizeMode = if (mode == "fit") {
                    AspectRatioFrameLayout.RESIZE_MODE_FIT
                } else {
                    AspectRatioFrameLayout.RESIZE_MODE_FILL
                }
            }
        }
    }

    private fun startExo(url: String, format: String) {
        if (url.isBlank()) return
        if (exoPlayer == null) {
            exoPlayer = ExoPlayer.Builder(this).build().also { player ->
                playerView.player = player
                player.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) {
                            runJs("window.onPlayONNativePlaybackStarted && window.onPlayONNativePlaybackStarted();")
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        runJs("window.onPlayONNativePlaybackError && window.onPlayONNativePlaybackError();")
                    }
                })
            }
        }
        playerView.resizeMode = if (currentMode == "fit") {
            AspectRatioFrameLayout.RESIZE_MODE_FIT
        } else {
            AspectRatioFrameLayout.RESIZE_MODE_FILL
        }
        playerView.visibility = View.VISIBLE
        exoPlayer?.apply {
            stop()
            clearMediaItems()
            val itemBuilder = MediaItem.Builder().setUri(url)
            when (format) {
                "hls" -> itemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
                "dash" -> itemBuilder.setMimeType(MimeTypes.APPLICATION_MPD)
            }
            setMediaItem(itemBuilder.build())
            prepare()
            playWhenReady = true
        }
    }

    private fun updatePlayerBounds() {
        webView.evaluateJavascript(
            "(function(){var e=document.querySelector('.video-container')||document.getElementById('video-container');if(!e)return '';var r=e.getBoundingClientRect();return JSON.stringify({x:r.left,y:r.top,w:r.width,h:r.height});})()"
        ) { value ->
            val clean = value?.trim('"')?.replace("\\", "") ?: return@evaluateJavascript
            updateBoundsInternal(clean)
        }
    }

    private fun updateBounds(boundsJson: String) = updateBoundsInternal(boundsJson)

    private fun updateBoundsInternal(boundsJson: String) {
        try {
            val r = JSONObject(boundsJson)
            val density = resources.displayMetrics.density
            val x = (r.optDouble("x") * density).toInt()
            val y = (r.optDouble("y") * density).toInt()
            val w = (r.optDouble("w") * density).toInt().coerceAtLeast(1)
            val h = (r.optDouble("h") * density).toInt().coerceAtLeast(1)
            val params = playerView.layoutParams as FrameLayout.LayoutParams
            params.width = w
            params.height = h
            params.leftMargin = x
            params.topMargin = y
            playerView.layoutParams = params
        } catch (_: Exception) {
            // Keep the last valid player bounds while the page is relaying out.
        }
    }

    private fun runJs(script: String) {
        runOnUiThread { webView.evaluateJavascript(script, null) }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) webView.postDelayed({ updatePlayerBounds() }, 120)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        webView.postDelayed({ updatePlayerBounds() }, 250)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::webView.isInitialized && webView.dispatchKeyEvent(event)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        exoPlayer?.release()
        exoPlayer = null
        if (::webView.isInitialized) {
            webView.removeJavascriptInterface("PlayONNative")
            webView.destroy()
        }
        super.onDestroy()
    }
}
