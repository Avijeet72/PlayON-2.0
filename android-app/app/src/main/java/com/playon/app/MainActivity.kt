package com.playon.app

import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.media3.ui.PlayerView
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private val io = Executors.newSingleThreadExecutor()
    private val repository = PlaylistRepository()
    private lateinit var playback: NativePlaybackEngine
    private lateinit var playerView: PlayerView
    private lateinit var channelList: LinearLayout
    private lateinit var status: TextView
    private lateinit var nowPlaying: TextView
    private lateinit var search: EditText
    private var channels: List<TvChannel> = emptyList()
    private var currentChannel: TvChannel? = null
    private var fullScreen = false
    @Volatile private var playlistLoading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(7, 13, 19)
        window.navigationBarColor = Color.rgb(7, 13, 19)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(7, 13, 19))
            setPadding(dp(14), dp(10), dp(14), dp(8))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val brand = TextView(this).apply {
            text = "PlayON"
            textSize = 25f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.rgb(72, 211, 151))
        }
        val subtitle = TextView(this).apply {
            text = "  LIVE TV"
            textSize = 10f
            setTextColor(Color.LTGRAY)
        }
        val brandGroup = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(brand)
            addView(subtitle)
        }
        header.addView(brandGroup, LinearLayout.LayoutParams(0, dp(48), 1f))
        val full = actionButton("Full") { enterFullscreen() }
        header.addView(full, LinearLayout.LayoutParams(dp(72), dp(40)).apply { rightMargin = dp(6) })
        val refresh = actionButton("Refresh") { loadPlaylist() }
        header.addView(refresh, LinearLayout.LayoutParams(dp(92), dp(40)))
        root.addView(header)

        playerView = PlayerView(this).apply {
            useController = true
            controllerAutoShow = true
            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
            setBackgroundColor(Color.BLACK)
            keepScreenOn = true
            isFocusable = true
            isFocusableInTouchMode = true
        }
        val playerFrame = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        playerFrame.addView(
            playerView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(218))
        )
        root.addView(
            playerFrame,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(218)).apply {
                topMargin = dp(8)
            }
        )

        nowPlaying = TextView(this).apply {
            text = "Choose a channel to start"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(dp(2), dp(10), dp(2), dp(2))
            maxLines = 1
        }
        root.addView(nowPlaying)

        status = TextView(this).apply {
            text = "Connecting to PlayON playlist…"
            textSize = 11f
            setTextColor(Color.rgb(130, 169, 157))
            setPadding(dp(2), 0, dp(2), dp(8))
        }
        root.addView(status)

        search = EditText(this).apply {
            hint = "Search channels"
            textSize = 14f
            setSingleLine(true)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setPadding(dp(12), 0, dp(12), 0)
            setBackgroundColor(Color.rgb(20, 31, 40))
        }
        root.addView(search, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(44)
        ).apply { bottomMargin = dp(8) })

        val listHeading = TextView(this).apply {
            text = "CHANNELS"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.rgb(72, 211, 151))
            setPadding(dp(2), dp(4), 0, dp(7))
        }
        root.addView(listHeading)

        channelList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply {
            isFillViewport = false
            clipToPadding = false
            addView(channelList)
        }
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        setContentView(root)
        playback = NativePlaybackEngine(this, playerView) { message ->
            runOnUiThread { status.text = message }
        }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderChannels(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        loadPlaylist()
    }

    private fun loadPlaylist() {
        if (playlistLoading) return
        playlistLoading = true
        status.text = "Loading saved channels…"
        io.execute {
            try {
                // Render the last saved playlist first. Network refresh happens afterwards.
                val cached = repository.loadCached(this, PLAYLIST_URL)
                if (cached.isNotEmpty()) {
                    runOnUiThread {
                        channels = cached
                        renderChannels(search.text?.toString().orEmpty())
                        status.text = "Ready • ${cached.size} saved channels • Updating…"
                    }
                }

                val updated = repository.refresh(this, PLAYLIST_URL)
                runOnUiThread {
                    channels = updated
                    renderChannels(search.text?.toString().orEmpty())
                    status.text = "Ready • ${updated.size} channels • Native ExoPlayer"
                    playlistLoading = false
                }
            } catch (error: Exception) {
                runOnUiThread {
                    playlistLoading = false
                    status.text = if (channels.isNotEmpty()) {
                        "Using saved playlist • ${channels.size} channels • Refresh failed"
                    } else {
                        "Playlist load failed: ${error.message ?: "Network error"}"
                    }
                }
            }
        }
    }

    private fun renderChannels(query: String) {
        channelList.removeAllViews()
        val filtered = channels.filter { it.name.contains(query, ignoreCase = true) }
        filtered.forEachIndexed { index, channel ->
            val row = TextView(this).apply {
                text = String.format("%02d", index + 1) + "   " + channel.name
                textSize = 14f
                setTextColor(if (currentChannel == channel) Color.rgb(72, 211, 151) else Color.WHITE)
                setPadding(dp(14), dp(14), dp(10), dp(14))
                setBackgroundColor(if (currentChannel == channel) Color.rgb(20, 48, 42) else Color.rgb(14, 24, 32))
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                setOnClickListener { playChannel(channel) }
                setOnKeyListener { _, keyCode, event ->
                    if (event.action == KeyEvent.ACTION_UP &&
                        (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)
                    ) {
                        playChannel(channel)
                        true
                    } else false
                }
            }
            channelList.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(4) })
        }
        if (filtered.isEmpty()) {
            val empty = TextView(this).apply {
                text = "No channels found"
                setTextColor(Color.LTGRAY)
                setPadding(dp(12), dp(18), dp(12), dp(18))
            }
            channelList.addView(empty)
        }
    }

    private fun playChannel(channel: TvChannel) {
        currentChannel = channel
        nowPlaying.text = channel.name
        status.text = "Starting stream…"
        playback.play(channel)
        renderChannels(search.text?.toString().orEmpty())
    }

    private fun actionButton(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 12f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.rgb(22, 104, 78))
            setOnClickListener { action() }
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && fullScreen) {
            exitFullscreen()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun enterFullscreen() {
        fullScreen = true
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }

    private fun exitFullscreen() {
        fullScreen = false
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
    }

    override fun onDestroy() {
        playback.release()
        io.shutdownNow()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onDestroy()
    }

    companion object {
        private const val PLAYLIST_URL =
            "https://raw.githubusercontent.com/Avijeet72/my-playlist/main/PlayON.m3u"
    }
}
