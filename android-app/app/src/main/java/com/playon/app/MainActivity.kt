package com.playon.app

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.ViewCompat
import org.json.JSONObject

class MainActivity : ComponentActivity() {
    private lateinit var root: FrameLayout
    private lateinit var webView: WebView
    private lateinit var nativeTextureView: TextureView
    private lateinit var nativePlayback: NativePlaybackEngine
    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null

    private val nativeBridge = object {
        @JavascriptInterface
        fun play(url: String): Boolean {
            if (!url.startsWith("https://", true) && !url.startsWith("http://", true)) return false
            runOnUiThread { nativePlayback.play(url) }
            return true
        }

        @JavascriptInterface
        fun updateBounds(left: Double, top: Double, width: Double, height: Double) {
            runOnUiThread {
                val scale = resources.displayMetrics.density * webView.scale
                nativePlayback.updateBounds(left, top, width, height, scale)
            }
        }

        @JavascriptInterface fun stop() { runOnUiThread { nativePlayback.stop() } }
        @JavascriptInterface fun pause() { runOnUiThread { nativePlayback.pause() } }
        @JavascriptInterface fun resume() { runOnUiThread { nativePlayback.resume() } }
        @JavascriptInterface fun seekTo(seconds: Double) { runOnUiThread { nativePlayback.seekTo(seconds) } }
        @JavascriptInterface fun setVolume(value: Float) { runOnUiThread { nativePlayback.setVolume(value) } }
        @JavascriptInterface fun setMuted(value: Boolean) { runOnUiThread { nativePlayback.setMuted(value) } }
        @JavascriptInterface fun setQuality(mode: String) { runOnUiThread { nativePlayback.setQuality(mode) } }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = Color.rgb(8, 10, 14)
        window.navigationBarColor = Color.BLACK
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        // TextureView is deliberately below the WebView. The web page's
        // controls remain on top while its HTML video surface becomes transparent.
        nativeTextureView = TextureView(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            isFocusable = false
            isFocusableInTouchMode = false
        }
        root.addView(nativeTextureView, 0, FrameLayout.LayoutParams(1, 1))
        nativePlayback = NativePlaybackEngine(this, nativeTextureView) { event, payload ->
            runOnUiThread {
                if (::webView.isInitialized) {
                    val js = "window.__PlayONNativeEvent && window.__PlayONNativeEvent(" +
                        "${JSONObject.quote(event)}, $payload);"
                    webView.evaluateJavascript(js, null)
                }
            }
        }

        webView = WebView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                mediaPlaybackRequiresUserGesture = false
                javaScriptCanOpenWindowsAutomatically = true
                loadsImagesAutomatically = true
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(false)
                builtInZoomControls = false
                displayZoomControls = false
                setSupportMultipleWindows(false)
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                cacheMode = WebSettings.LOAD_DEFAULT
                setOffscreenPreRaster(true)
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true)
            }
            addJavascriptInterface(nativeBridge, "PlayONNative")
        }

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                val uri: Uri = request.url
                val host = uri.host.orEmpty().lowercase()
                if (host == "playon-2-0.pages.dev" || host.endsWith(".playon-2-0.pages.dev")) {
                    return false
                }
                if (uri.scheme == "https" || uri.scheme == "http") {
                    return try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                        true
                    } catch (_: Exception) {
                        false
                    }
                }
                return uri.scheme != "about"
            }

            override fun onPageFinished(view: WebView, url: String) {
                super.onPageFinished(view, url)
                if (Uri.parse(url).host == "playon-2-0.pages.dev") {
                    installNativePlaybackHook()
                } else {
                    nativePlayback.stop()
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (fullscreenView != null) {
                    callback.onCustomViewHidden()
                    return
                }
                fullscreenView = view
                fullscreenCallback = callback
                webView.visibility = View.GONE
                root.addView(
                    view,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                )
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                WindowInsetsControllerCompat(window, window.decorView)
                    .hide(WindowInsetsCompat.Type.systemBars())
            }

            override fun onHideCustomView() {
                exitFullscreen()
            }

            override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
                android.util.Log.d("PlayON-WebView", consoleMessage.message())
                return true
            }
        }

        root.addView(
            webView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        setContentView(root)
        ViewCompat.requestApplyInsets(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    fullscreenView != null -> exitFullscreen()
                    webView.canGoBack() -> webView.goBack()
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })

        if (savedInstanceState == null) {
            webView.loadUrl("https://playon-2-0.pages.dev/")
        } else {
            webView.restoreState(savedInstanceState)
        }
    }

    private fun installNativePlaybackHook() {
        val bridgeScript = assets.open("native-playback-bridge.js")
            .bufferedReader(Charsets.UTF_8).use { it.readText() }
        webView.evaluateJavascript(bridgeScript, null)
    }

    private fun exitFullscreen() {
        val view = fullscreenView ?: return
        root.removeView(view)
        fullscreenView = null
        webView.visibility = View.VISIBLE
        fullscreenCallback?.onCustomViewHidden()
        fullscreenCallback = null
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        WindowInsetsControllerCompat(window, window.decorView)
            .show(WindowInsetsCompat.Type.systemBars())
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (::webView.isInitialized) webView.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        if (::webView.isInitialized) {
            webView.onResume()
            webView.resumeTimers()
        }
    }

    override fun onPause() {
        if (::webView.isInitialized) webView.onPause()
        if (::nativePlayback.isInitialized) nativePlayback.pause()
        super.onPause()
    }

    override fun onDestroy() {
        if (fullscreenView != null) exitFullscreen()
        if (::webView.isInitialized) {
            webView.stopLoading()
            webView.webChromeClient = null
            webView.loadUrl("about:blank")
            webView.removeJavascriptInterface("PlayONNative")
            webView.removeAllViews()
            webView.destroy()
        }
        if (::nativePlayback.isInitialized) nativePlayback.release()
        super.onDestroy()
    }
}
