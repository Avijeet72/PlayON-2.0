package com.playon.app

import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.view.MotionEvent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.activity.ComponentActivity
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import java.util.concurrent.Executors

/** Native PlayON UI. No WebView; Media3 playback remains in NativePlaybackEngine. */
class MainActivity : ComponentActivity() {
    private val io = Executors.newSingleThreadExecutor()
    private val repository by lazy { PlaylistRepository(applicationContext) }
    private lateinit var playback: NativePlaybackEngine
    private lateinit var playerView: PlayerView
    private lateinit var rootContainer: LinearLayout
    private lateinit var pageContainer: LinearLayout
    private lateinit var playerStage: android.widget.FrameLayout
    private lateinit var gestureIndicator: TextView
    private var gestureStartX = 0f
    private var gestureStartY = 0f
    private var gestureStartVolume = 0
    private var gestureStartBrightness = 0.5f
    private var activeGesture = 0 // 0=tap, 1=volume, 2=brightness
    private val gestureHide = Runnable {
        if (::gestureIndicator.isInitialized) gestureIndicator.visibility = View.GONE
    }
    private lateinit var normalStageParams: LinearLayout.LayoutParams
    private lateinit var grid: RecyclerView
    private lateinit var channelAdapter: ChannelAdapter
    private lateinit var menuButton: TextView
    private lateinit var overflowButton: TextView
    private lateinit var controlsOverlay: LinearLayout
    private lateinit var fullscreenButton: TextView
    private val controlsHandler = Handler(Looper.getMainLooper())
    private val hideControls = Runnable {
        if (::controlsOverlay.isInitialized) controlsOverlay.visibility = View.GONE
        if (::fullscreenButton.isInitialized) fullscreenButton.visibility = View.GONE
    }
    private lateinit var playPauseButton: TextView
    private lateinit var status: TextView
    private lateinit var currentName: TextView
    private lateinit var search: EditText
    private lateinit var countBadge: TextView
    private var channels: List<TvChannel> = emptyList()
    private var currentChannel: TvChannel? = null
    private var category = "ALL"
    private var activeView = "ALL"
    private var currentPlaylistUrl = PLAYLIST_URL
    private var tvMode = false
    private var currentStatusText = "Connecting to PlayON playlist…"
    private var fullscreen = false
    private val favourites = mutableSetOf<String>()
    private val bg = Color.rgb(3, 5, 10)
    private val panel = Color.rgb(13, 18, 30)
    private val teal = Color.rgb(52, 222, 207)
    private val pale = Color.rgb(151, 239, 219)
    private val white = Color.rgb(239, 247, 250)
    private val muted = Color.rgb(151, 164, 181)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // Fixed shell: only the RecyclerView below is allowed to scroll.
        rootContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(bg) }
        pageContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        // Android 15+ may draw edge-to-edge; keep the header below the status bar.
        pageContainer.setOnApplyWindowInsetsListener { view, insets ->
            val topInset = if (android.os.Build.VERSION.SDK_INT >= 30) {
                insets.getInsets(android.view.WindowInsets.Type.statusBars()).top
            } else {
                @Suppress("DEPRECATION")
                insets.systemWindowInsetTop
            }
            view.setPadding(dp(12), dp(8) + topInset, dp(12), dp(8))
            insets
        }
        rootContainer.addView(pageContainer, LinearLayout.LayoutParams(-1, -1))

        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        menuButton = button("☰", 24, teal) { showNavigationMenu() }
        header.addView(menuButton, LinearLayout.LayoutParams(dp(42), dp(48)))
        val brand = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        brand.addView(ImageView(this).apply {
            setImageResource(R.drawable.playon_logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dp(34), dp(34)))
        brand.addView(label("PlayON", 22, teal, true).apply {
            setPadding(dp(7), 0, 0, 0)
        })
        header.addView(brand, LinearLayout.LayoutParams(0, dp(48), 1f))
        header.addView(button("⌕", 24, white) { toggleChannelSearch() }, LinearLayout.LayoutParams(dp(42), dp(46)))
        header.addView(button("▣", 21, teal) { showRemoteHelp() }, LinearLayout.LayoutParams(dp(42), dp(44)))
        overflowButton = button("⋮", 25, white) { showMenu() }
        header.addView(overflowButton, LinearLayout.LayoutParams(dp(38), dp(44)))
        pageContainer.addView(header)

        playerStage = android.widget.FrameLayout(this).apply {
            background = rounded(Color.BLACK, 15, Color.rgb(30, 115, 125), 1)
            clipToOutline = true
        }
        playerView = PlayerView(this).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
            setShutterBackgroundColor(Color.BLACK)
            keepScreenOn = true
        }
        playerStage.addView(playerView, android.widget.FrameLayout.LayoutParams(-1, -1))
        gestureIndicator = label("", 16, white, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(12), dp(18), dp(12))
            background = rounded(0xDD07131B.toInt(), 16, 0xFF28717B.toInt(), 1)
            elevation = dp(20).toFloat()
            visibility = View.GONE
        }
        playerStage.addView(gestureIndicator, android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        controlsOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x00000000, 0x66000000, 0x00000000))
            elevation = dp(10).toFloat()
            isClickable = false
        }
        fun navControl(symbol: String, action: () -> Unit) = button(symbol, 21, teal) { action() }.apply {
            background = rounded(0xF0111B2B.toInt(), 36, 0xFF20BFD0.toInt(), 1)
            elevation = dp(3).toFloat()
            includeFontPadding = false
        }
        controlsOverlay.addView(navControl("⏮") { playRelative(-1); revealControls() }, LinearLayout.LayoutParams(dp(48), dp(48)))
        playPauseButton = button("▶", 28, Color.BLACK) {
            if (playback.isPlaying()) playback.pause() else playback.resume()
            playPauseButton.text = if (playback.isPlaying()) "Ⅱ" else "▶"
            revealControls()
        }.apply {
            background = rounded(0xFFFFC400.toInt(), 40, 0xFFFFE08A.toInt(), 1)
            elevation = dp(4).toFloat()
            includeFontPadding = false
        }
        controlsOverlay.addView(playPauseButton, LinearLayout.LayoutParams(dp(64), dp(64)).apply { leftMargin = dp(16); rightMargin = dp(16) })
        controlsOverlay.addView(navControl("⏭") { playRelative(1); revealControls() }, LinearLayout.LayoutParams(dp(48), dp(48)))
        // Keep playback controls mathematically centered in the video stage.
        // FrameLayout recalculates CENTER after portrait/landscape size changes.
        val navigationParams = android.widget.FrameLayout.LayoutParams(
            -1, -2, Gravity.CENTER
        )
        playerStage.addView(controlsOverlay, navigationParams)
        // Landscape touch gestures: right half = volume, left half = screen brightness.
        // A short tap still toggles the player controls; vertical swipes never trigger a tap.
        playerView.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    gestureStartX = event.x
                    gestureStartY = event.y
                    activeGesture = 0
                    val audio = getSystemService(AUDIO_SERVICE) as AudioManager
                    gestureStartVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                    val currentBrightness = window.attributes.screenBrightness
                    gestureStartBrightness = if (currentBrightness in 0.01f..1.0f) currentBrightness else 0.5f
                }
                MotionEvent.ACTION_MOVE -> {
                    val deltaY = gestureStartY - event.y
                    if (activeGesture == 0 && kotlin.math.abs(deltaY) > dp(8)) {
                        activeGesture = if (gestureStartX >= view.width / 2f) 1 else 2
                        controlsHandler.removeCallbacks(hideControls)
                    }
                    if (activeGesture == 1) {
                        val audio = getSystemService(AUDIO_SERVICE) as AudioManager
                        val maxVolume = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                        val change = (deltaY / view.height.coerceAtLeast(1) * maxVolume * 1.5f).toInt()
                        val volume = (gestureStartVolume + change).coerceIn(0, maxVolume)
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, volume, 0)
                        showGestureIndicator("♪  Volume  ${(volume * 100 / maxVolume.coerceAtLeast(1))}%")
                    } else if (activeGesture == 2) {
                        val brightness = (gestureStartBrightness + deltaY / view.height.coerceAtLeast(1) * 1.5f).coerceIn(0.05f, 1.0f)
                        window.attributes = window.attributes.apply { screenBrightness = brightness }
                        showGestureIndicator("☀  Brightness  ${(brightness * 100).toInt()}%")
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (activeGesture == 0 && event.actionMasked == MotionEvent.ACTION_UP) toggleControls()
                    if (activeGesture != 0) {
                        controlsHandler.removeCallbacks(gestureHide)
                        controlsHandler.postDelayed(gestureHide, 900L)
                        revealControls()
                    }
                    activeGesture = 0
                }
            }
            true
        }
        controlsOverlay.visibility = View.VISIBLE

        // Persistent Full / Fit / Stretch controls layered above the video surface.
        val sizingControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = rounded(0xE6101B2B.toInt(), 20, 0xFF28717B.toInt(), 1)
            setPadding(dp(5), dp(3), dp(5), dp(3))
            elevation = dp(12).toFloat()
        }
        val sizingButtons = mutableListOf<TextView>()
        fun sizingButton(text: String, mode: Int, selected: Boolean): TextView {
            val item = button(text, 11, white) {
                playerView.resizeMode = mode
                sizingButtons.forEach { entry ->
                    val active = entry.text == text
                    entry.setTextColor(white)
                    entry.background = rounded(if (active) 0xCC149789.toInt() else Color.TRANSPARENT, 14)
                }
            }.apply {
                background = rounded(if (selected) 0xCC149789.toInt() else Color.TRANSPARENT, 14)
                setPadding(dp(12), dp(7), dp(12), dp(7))
                minWidth = dp(48)
            }
            sizingButtons.add(item)
            return item
        }
        sizingControls.addView(sizingButton("Full", AspectRatioFrameLayout.RESIZE_MODE_ZOOM, false))
        sizingControls.addView(sizingButton("Fit", AspectRatioFrameLayout.RESIZE_MODE_FIT, false))
        sizingControls.addView(sizingButton("Stretch", AspectRatioFrameLayout.RESIZE_MODE_FILL, true))
        fullscreenButton = button("⛶", 18, teal) { toggleFullscreen(); revealControls() }.apply {
            background = rounded(0xEE07131B.toInt(), 12, 0xFF28717B.toInt(), 1)
            elevation = dp(14).toFloat()
        }
        playerStage.addView(fullscreenButton, android.widget.FrameLayout.LayoutParams(dp(36), dp(34), Gravity.RIGHT or Gravity.BOTTOM).apply { rightMargin = dp(6); bottomMargin = dp(6) })
        normalStageParams = LinearLayout.LayoutParams(-1, dp(218)).apply { topMargin = dp(8); bottomMargin = dp(4) }
        pageContainer.addView(playerStage, normalStageParams)
        // Keep Full / Fit / Stretch below the video, not over the picture.
        pageContainer.addView(sizingControls, LinearLayout.LayoutParams(-2, dp(42)).apply {
            gravity = Gravity.END
            topMargin = dp(6)
            bottomMargin = dp(2)
        })


        val current = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val currentText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        currentText.addView(label("CURRENT CHANNEL", 10, teal, true))
        currentName = label("Choose a channel", 18, pale, true)
        currentText.addView(currentName)
        status = label("Connecting to PlayON playlist…", 10, muted)
        currentText.addView(status)
        current.addView(currentText, LinearLayout.LayoutParams(-1, -2))
        pageContainer.addView(current)

        val categories = horizontalStrip(pageContainer)
        listOf("ALL", "BANGLA", "INDIAN", "NEWS", "SPORTS", "ENTERTAINMENT").forEach { name ->
            categories.addView(chip(name, name == category) {
                category = name
                renderChannels()
            })
        }

        // Compact channel-first layout: the grid gets priority over section headings.
        countBadge = label("0 CHANNELS", 10, muted, true)
        pageContainer.addView(countBadge, LinearLayout.LayoutParams(-1, dp(24)).apply {
            topMargin = dp(2)
            bottomMargin = dp(4)
        })

        search = EditText(this).apply {
            hint = "⌕  Search channels…"
            setSingleLine(true)
            textSize = 14f
            setTextColor(white)
            setHintTextColor(muted)
            setPadding(dp(14), 0, dp(14), 0)
            background = rounded(panel, 13, Color.rgb(42, 57, 75), 1)
        }
        pageContainer.addView(search, LinearLayout.LayoutParams(-1, dp(48)).apply { bottomMargin = dp(9) })
        search.visibility = View.GONE

        grid = RecyclerView(this).apply {
            // Three compact columns on phones; four on larger screens.
            layoutManager = GridLayoutManager(this@MainActivity, if (resources.configuration.smallestScreenWidthDp >= 600) 4 else 3)
            setHasFixedSize(true)
            itemAnimator = null
            isNestedScrollingEnabled = false
        }
        channelAdapter = ChannelAdapter(::playChannel) { channel ->
            toggleFavourite(channel)
        }
        grid.adapter = channelAdapter
        pageContainer.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))

        setContentView(rootContainer)
        favourites.addAll(getPreferences(MODE_PRIVATE).getStringSet("favourites", emptySet()) ?: emptySet())
        currentPlaylistUrl = getPreferences(MODE_PRIVATE).getString("playlist_url", PLAYLIST_URL) ?: PLAYLIST_URL
        playback = NativePlaybackEngine(this, playerView) { message ->
            runOnUiThread {
                if (::status.isInitialized) status.text = message
                currentStatusText = message
                if (::playPauseButton.isInitialized) playPauseButton.text = if (playback.isPlaying()) "Ⅱ" else "▶"
                if (playback.isPlaying()) revealControls()
            }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = renderChannels()
            override fun afterTextChanged(s: Editable?) = Unit
        })
        loadPlaylist()
    }

    private fun loadPlaylist() {
        val cached = repository.loadCached()
        if (cached.isNotEmpty()) {
            channels = cached
            activeView = "ALL"
            renderChannels()
            status.text = "Showing saved channels • Updating in background…"
            currentStatusText = "Showing saved channels • Updating in background…"
            if (currentChannel == null) playChannel(cached.first())
        } else {
            status.text = "Loading first channels…"
            currentStatusText = "Loading first channels…"
        }

        io.execute {
            try {
                val primary = repository.loadPrimary(currentPlaylistUrl)
                if (cached.isEmpty()) {
                    runOnUiThread {
                        channels = primary.take(INITIAL_VISIBLE_CHANNELS)
                        activeView = "ALL"
                        renderChannels()
                        status.text = "Channels ready • Loading backup servers…"
                        currentStatusText = "Channels ready • Loading backup servers…"
                        if (currentChannel == null && channels.isNotEmpty()) playChannel(channels.first())
                    }
                }
                val loaded = repository.enrichBackups(primary, currentPlaylistUrl)
                repository.saveCache(loaded)
                runOnUiThread {
                    channels = loaded
                    activeView = "ALL"
                    renderChannels()
                    val readyMessage = "Ready • Native ExoPlayer • " + repository.lastCollectionSummary()
                    status.text = readyMessage
                    currentStatusText = readyMessage
                    if (currentChannel == null && loaded.isNotEmpty()) playChannel(loaded.first())
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (channels.isEmpty()) status.text = "Playlist load failed: " + (e.message ?: "Network error")
                    else {
                        status.text = "Saved channels available • Background update failed"
                        currentStatusText = status.text.toString()
                    }
                }
            }
        }
    }

    private fun toggleChannelSearch() {
        if (!::search.isInitialized) return
        if (search.visibility == View.VISIBLE) {
            search.setText("")
            search.clearFocus()
            search.visibility = View.GONE
            val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.hideSoftInputFromWindow(search.windowToken, 0)
            renderChannels()
        } else {
            search.visibility = View.VISIBLE
            search.requestFocus()
            search.post {
                val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                imm.showSoftInput(search, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    private fun renderChannels() {
        if (!::grid.isInitialized || !::channelAdapter.isInitialized) return
        val query = if (::search.isInitialized) search.text.toString().trim() else ""
        val filtered = channels.asSequence().filter { channel ->
            (activeView != "FAVOURITES" || favourites.contains(channel.name)) &&
                (category == "ALL" ||
                channel.group.contains(category, true) ||
                channel.name.contains(category, true)) &&
                channel.name.contains(query, true)
        }.toList()
        countBadge.text = "MAIN PLAYLIST  •  " + channels.size.toString() + " CHANNELS  •  SHOWING " + filtered.size
        channelAdapter.submit(filtered, currentChannel?.name, favourites)
    }

    private fun channelCard(channel: TvChannel): View {
        val active = currentChannel?.name == channel.name
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(5), dp(5), dp(5), dp(5))
            background = rounded(if (active) Color.rgb(8, 57, 61) else panel, 17,
                if (active) teal else Color.rgb(43, 51, 68), if (active) 2 else 1)
            isFocusable = true
            isClickable = true
            setOnClickListener { playChannel(channel) }
        }
        card.addView(label(if (favourites.contains(channel.name)) "♥" else "♡", 21, teal).apply {
            gravity = Gravity.RIGHT
            setOnClickListener { toggleFavourite(channel) }
        }, LinearLayout.LayoutParams(-1, dp(24)))
        card.addView(label("▶", 30, teal, true).apply {
            gravity = Gravity.CENTER
            background = rounded(Color.rgb(5, 20, 29), 10, Color.rgb(35, 119, 127), 1)
        }, LinearLayout.LayoutParams(dp(66), dp(62)))
        card.addView(label(channel.name, 12, if (active) pale else white, true).apply {
            gravity = Gravity.CENTER
            maxLines = 2
            setPadding(0, dp(5), 0, 0)
        })
        if (active) card.addView(label("● NOW PLAYING", 8, teal, true))
        return card
    }

    private fun toggleFavourite(channel: TvChannel) {
        if (!favourites.add(channel.name)) favourites.remove(channel.name)
        getPreferences(MODE_PRIVATE).edit().putStringSet("favourites", favourites.toSet()).apply()
        renderChannels()
    }

    private fun playChannel(channel: TvChannel) {
        if (::search.isInitialized && search.visibility == View.VISIBLE) {
            search.setText("")
            search.clearFocus()
            search.visibility = View.GONE
            val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.hideSoftInputFromWindow(search.windowToken, 0)
        }
        currentChannel = channel
        currentName.text = channel.name
        status.text = "Starting stream…"
        playback.play(channel)
        renderChannels()
    }

    private fun playRelative(delta: Int) {
        if (channels.isEmpty()) return
        val index = channels.indexOfFirst { it.name == currentChannel?.name }
        playChannel(channels[(if (index < 0) 0 else index + delta).coerceIn(0, channels.lastIndex)])
    }

    private fun horizontalStrip(parent: LinearLayout): LinearLayout {
        val scroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val strip = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        scroll.addView(strip)
        parent.addView(scroll, LinearLayout.LayoutParams(-1, dp(48)))
        return strip
    }

    private fun chip(value: String, selected: Boolean, action: () -> Unit): TextView =
        button(value, 10, if (selected) Color.BLACK else white) { action() }.apply {
            background = rounded(if (selected) Color.rgb(20, 151, 135) else Color.rgb(24, 29, 43),
                11, if (selected) teal else Color.rgb(53, 60, 78), 1)
            setPadding(dp(10), dp(7), dp(10), dp(7))
        }

    private fun button(value: String, size: Int, color: Int, action: () -> Unit): TextView =
        TextView(this).apply {
            text = value; textSize = size.toFloat(); gravity = Gravity.CENTER
            setTextColor(color); isFocusable = true; isClickable = true
            setPadding(dp(6), dp(5), dp(6), dp(5))
            setOnClickListener { action() }
        }

    private fun label(value: String, size: Int, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value; textSize = size.toFloat(); setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER_VERTICAL
        }

    private fun rounded(color: Int, radius: Int, stroke: Int = Color.TRANSPARENT, width: Int = 0) =
        GradientDrawable().apply {
            setColor(color); cornerRadius = dp(radius).toFloat()
            if (width > 0) setStroke(dp(width), stroke)
        }

    private fun showMenu() {
        android.widget.PopupMenu(this, overflowButton).apply {
            menu.add("Refresh Playlist").setOnMenuItemClickListener { loadPlaylist(); true }
            menu.add("Stream Monitor").setOnMenuItemClickListener { showStreamMonitor(); true }
            menu.add("Settings").setOnMenuItemClickListener { showSettings(); true }
            menu.add("About PlayON").setOnMenuItemClickListener { showAbout(); true }
            show()
        }
    }

    private fun showNavigationMenu() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(12))
            background = rounded(0xFF080F19.toInt(), 24, 0xFF1B7775.toInt(), 1)
        }
        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = rounded(0xFF102B35.toInt(), 18, 0x5535DECF, 1)
        }
        heading.addView(label("PLAYON MENU", 11, teal, true))
        heading.addView(label("PlayON 2.0", 22, white, true))
        heading.addView(label("Your Live TV experience", 12, pale))
        content.addView(heading, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        lateinit var dialog: android.app.AlertDialog
        fun item(title: String, subtitle: String, glyph: String, action: () -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = rounded(0xFF111D2A.toInt(), 14, 0x4420BFAF, 1)
                isClickable = true
                isFocusable = true
                setOnClickListener { dialog.dismiss(); action() }
            }
            row.addView(label(glyph, 21, teal, true), LinearLayout.LayoutParams(dp(40), dp(42)))
            val textBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            textBox.addView(label(title, 14, white, true))
            textBox.addView(label(subtitle, 10, muted))
            row.addView(textBox, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(label("›", 22, teal))
            content.addView(row, LinearLayout.LayoutParams(-1, dp(58)).apply { bottomMargin = dp(7) })
        }
        item("Home", "Back to all channels", "⌂") { activeView="ALL"; category="ALL"; search.setText(""); renderChannels() }
        item("Favourites", "Your saved channels", "♡") { activeView="FAVOURITES"; category="ALL"; renderChannels() }
        item("My Playlists", "Manage playlist collections", "▤") { showMyPlaylists() }
        item("Refresh Playlist", "Reload channel list", "↻") { loadPlaylist() }
        item("TV Mode", "Immersive viewing mode", "▣") { toggleTvMode() }
        item("PlayON Remote", "Remote and keyboard help", "⌘") { showRemoteHelp() }
        item("Stream Monitor", "Playback and source diagnostics", "◉") { showStreamMonitor() }
        item("Settings", "Player and app preferences", "⚙") { showSettings() }
        item("About PlayON", "Project, developer and privacy", "ⓘ") { showAbout() }
        dialog = android.app.AlertDialog.Builder(this).setView(content).create()
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.88f).toInt(), -2)
    }

    private fun showMyPlaylists() {
        val saved = readSavedPlaylists()
        val entries = saved.map { it.first }.toTypedArray()
        android.app.AlertDialog.Builder(this).setTitle("My Playlists")
            .setItems(entries) { _, which -> showPlaylistActions(saved[which]) }
            .setPositiveButton("＋ Add playlist") { _, _ -> showAddPlaylistDialog() }
            .setNegativeButton("Close", null).show()
    }

    private fun readSavedPlaylists(): MutableList<Pair<String, String>> {
        val prefs = getPreferences(MODE_PRIVATE)
        val stored = prefs.getStringSet("saved_playlists", emptySet()) ?: emptySet()
        val result = stored.mapNotNull { row ->
            val split = row.indexOf("|||")
            if (split <= 0 || split >= row.length - 3) null
            else Pair(row.substring(0, split), row.substring(split + 3))
        }.toMutableList()
        if (result.none { it.second == currentPlaylistUrl }) {
            result.add(0, Pair("PlayON Default", PLAYLIST_URL))
            prefs.edit().putStringSet("saved_playlists", result.map { it.first + "|||" + it.second }.toSet()).apply()
        }
        return result
    }

    private fun persistSavedPlaylists(items: List<Pair<String, String>>) {
        getPreferences(MODE_PRIVATE).edit()
            .putStringSet("saved_playlists", items.map { it.first + "|||" + it.second }.toSet()).apply()
    }

    private fun showAddPlaylistDialog() {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val name = EditText(this).apply { hint = "Playlist name"; setSingleLine(true) }
        val url = EditText(this).apply { hint = "https://…/playlist.m3u"; setSingleLine(true) }
        form.addView(name, LinearLayout.LayoutParams(-1, dp(52)))
        form.addView(url, LinearLayout.LayoutParams(-1, dp(52)))
        android.app.AlertDialog.Builder(this).setTitle("Add playlist").setView(form)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val title = name.text.toString().trim()
                val address = url.text.toString().trim()
                if (title.isBlank() || !(address.startsWith("https://") || address.startsWith("http://"))) {
                    Toast.makeText(this, "Enter a name and valid HTTP(S) URL", Toast.LENGTH_LONG).show()
                } else {
                    val items = readSavedPlaylists()
                    items.removeAll { it.first.equals(title, true) || it.second == address }
                    items.add(Pair(title, address))
                    persistSavedPlaylists(items)
                    Toast.makeText(this, "Playlist saved", Toast.LENGTH_SHORT).show()
                    showMyPlaylists()
                }
            }.show()
    }

    private fun showPlaylistActions(item: Pair<String, String>) {
        android.app.AlertDialog.Builder(this).setTitle(item.first)
            .setItems(arrayOf("Use this playlist", "Rename playlist", "Delete playlist")) { _, action ->
                when (action) {
                    0 -> {
                        currentPlaylistUrl = item.second
                        getPreferences(MODE_PRIVATE).edit().putString("playlist_url", item.second).apply()
                        loadPlaylist()
                    }
                    1 -> {
                        val input = EditText(this).apply { setSingleLine(true); setText(item.first) }
                        android.app.AlertDialog.Builder(this).setTitle("Rename playlist").setView(input)
                            .setNegativeButton("Cancel", null).setPositiveButton("Save") { _, _ ->
                                val newName = input.text.toString().trim()
                                if (newName.isNotBlank()) {
                                    val items = readSavedPlaylists()
                                    val index = items.indexOfFirst { it.second == item.second }
                                    if (index >= 0) {
                                        items[index] = Pair(newName, item.second)
                                        persistSavedPlaylists(items)
                                        showMyPlaylists()
                                    }
                                }
                            }.show()
                    }
                    2 -> {
                        val items = readSavedPlaylists()
                        items.removeAll { it.second == item.second }
                        persistSavedPlaylists(items)
                        if (currentPlaylistUrl == item.second) {
                            currentPlaylistUrl = PLAYLIST_URL
                            getPreferences(MODE_PRIVATE).edit().putString("playlist_url", PLAYLIST_URL).apply()
                            loadPlaylist()
                        }
                        Toast.makeText(this, "Playlist deleted", Toast.LENGTH_SHORT).show()
                    }
                }
            }.setNegativeButton("Back") { _, _ -> showMyPlaylists() }.show()
    }

    private fun showPlaylistServers() {
        val input = EditText(this).apply { setSingleLine(true); hint = "Playlist server URL"; setText(currentPlaylistUrl) }
        android.app.AlertDialog.Builder(this).setTitle("Playlist Servers")
            .setMessage("Choose the playlist endpoint used by this app.").setView(input)
            .setNegativeButton("Cancel", null).setPositiveButton("Use server") { _, _ ->
                val url = input.text.toString().trim()
                if (url.startsWith("https://") || url.startsWith("http://")) {
                    currentPlaylistUrl = url
                    getPreferences(MODE_PRIVATE).edit().putString("playlist_url", url).apply()
                    loadPlaylist()
                } else Toast.makeText(this, "Enter a valid HTTP(S) URL", Toast.LENGTH_LONG).show()
            }.show()
    }

    private fun showStreamMonitor() {
        val message = "Channel: " + (currentChannel?.name ?: "None") +
            "\nStatus: " + currentStatusText +
            "\nServer: " + (if (::playback.isInitialized) playback.currentSourceLabel() else "Server 1") +
            "\nTier: " + (if (::playback.isInitialized) playback.currentSourceTier() else "UNKNOWN") +
            "\nSource: " + (if (::playback.isInitialized) (playback.currentSourceIndex() + 1).toString() + "/" + playback.totalSources() else "0/0") +
            "\nFallback attempts: " + (if (::playback.isInitialized) playback.fallbackAttempts() else 0) +
            "\nFailed sources: " + (if (::playback.isInitialized) playback.failedSourceCount() else 0) +
            "\nFirst rendered frame: " + (if (::playback.isInitialized && playback.lastFirstFrameMs() >= 0L) playback.lastFirstFrameMs().toString() + " ms" else "Not measured yet") +
            "\nRendered frames recorded: " + (if (::playback.isInitialized) playback.firstFrameCount() else 0) +
            "\nEstimated bandwidth: " + (if (::playback.isInitialized) playback.bandwidthEstimateMbps() + " Mbps" else "Unknown") +
            "\nPerformance profile: " + (if (::playback.isInitialized) playback.performanceProfile() else "Unknown") +
            "\nCurrent source history:\n" + (if (::playback.isInitialized) playback.currentSourceHistorySummary() else "Not available") +
            "\nLast failure: " + (if (::playback.isInitialized) playback.failureReason().ifBlank { "None" } else "None") +
            "\nPlaylist: " + currentPlaylistUrl +
            "\nMulti-server collection: " + repository.lastCollectionSummary()
        android.app.AlertDialog.Builder(this).setTitle("Stream Monitor").setMessage(message)
            .setPositiveButton("Refresh playlist") { _, _ -> loadPlaylist() }.setNegativeButton("Close", null).show()
    }

    private fun showSettings() {
        val prefs = getPreferences(MODE_PRIVATE)
        val panelView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(8))
            background = rounded(0xFF080F19.toInt(), 22, 0xFF1B7775.toInt(), 1)
        }
        panelView.addView(label("PLAYON SETTINGS", 11, teal, true))
        panelView.addView(label("Player & app preferences", 21, white, true).apply { setPadding(0, dp(4), 0, dp(14)) })
        fun row(title: String, detail: String, actionLabel: String, action: () -> Unit) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = rounded(0xFF111D2A.toInt(), 14, 0x4420BFAF, 1)
                isClickable = true
                setOnClickListener { action() }
            }
            val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            top.addView(label(title, 14, white, true), LinearLayout.LayoutParams(0, -2, 1f))
            top.addView(label(actionLabel, 11, teal, true))
            card.addView(top)
            card.addView(label(detail, 10, muted).apply { setPadding(0, dp(4), 0, 0) })
            panelView.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        val awake = window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
        row("Keep Screen Awake", if (awake) "Currently enabled" else "Currently disabled", if (awake) "ON" else "OFF") {
            val enabled = window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
            if (enabled) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            showSettings()
        }
        row("Video Fit: Fit", "Preserve the full picture; may show black bars", "APPLY") {
            playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            prefs.edit().putString("video_resize_mode", "fit").apply()
            Toast.makeText(this, "Fit mode applied", Toast.LENGTH_SHORT).show()
        }
        row("Video Fit: Stretch", "Fill the player area; picture proportions may change", "APPLY") {
            playerView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
            prefs.edit().putString("video_resize_mode", "stretch").apply()
            Toast.makeText(this, "Stretch mode applied", Toast.LENGTH_SHORT).show()
        }
        row("Clear Favourites", "Remove all locally saved favourite channels", "CLEAR") {
            favourites.clear()
            prefs.edit().putStringSet("favourites", emptySet()).apply()
            renderChannels()
            Toast.makeText(this, "Favourites cleared", Toast.LENGTH_SHORT).show()
        }
        row("Clear App Cache", "Remove temporary cache files only", "CLEAR") {
            val cleared = cacheDir.listFiles()?.count { it.deleteRecursively() } ?: 0
            Toast.makeText(this, "Temporary cache cleared", Toast.LENGTH_SHORT).show()
        }
        android.app.AlertDialog.Builder(this).setView(panelView).setNegativeButton("Close", null).show()
            .apply { window?.setBackgroundDrawableResource(android.R.color.transparent) }
    }

    private fun showAbout() {
        val about = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(20), dp(22), dp(12))
            background = rounded(0xFF080F19.toInt(), 22, 0xFF1B7775.toInt(), 1)
        }
        about.addView(label("PlayON 2.0", 25, teal, true))
        about.addView(label("OPEN SOURCE LIVE TV PLAYER", 11, pale, true).apply { setPadding(0, dp(3), 0, dp(14)) })
        about.addView(label("CREATED & DEVELOPED BY", 10, muted, true))
        about.addView(label("Avijeet Kumar Roy", 18, white, true).apply { setPadding(0, dp(2), 0, dp(14)) })
        about.addView(label("ABOUT THE PROJECT", 10, teal, true))
        about.addView(label("A native Android IPTV player built with AndroidX Media3 ExoPlayer. Browse channels, manage playlists and favourites, and monitor playback.", 12, white).apply { setPadding(0, dp(5), 0, dp(14)) })
        about.addView(label("PRIVACY", 10, teal, true))
        about.addView(label("PlayON does not collect or transmit personal user information. Favourites and app preferences, including the selected playlist URL, are stored locally on this device. Playlist and stream requests connect to the servers hosting that content.", 12, white).apply { setPadding(0, dp(5), 0, dp(14)) })
        about.addView(label("OPEN SOURCE & CONTENT", 10, teal, true))
        about.addView(label("PlayON is a player, not a broadcaster or content provider. Use playlists and streams you own or are authorized to access. Project source code is hosted on GitHub.", 12, white).apply { setPadding(0, dp(5), 0, dp(10)) })
        android.app.AlertDialog.Builder(this).setView(about).setPositiveButton("OK", null).show()
            .apply { window?.setBackgroundDrawableResource(android.R.color.transparent) }
    }

    private fun toggleTvMode() {
        tvMode = !tvMode
        window.decorView.systemUiVisibility = if (tvMode) View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY else View.SYSTEM_UI_FLAG_VISIBLE
        Toast.makeText(this, if (tvMode) "TV Mode on" else "TV Mode off", Toast.LENGTH_SHORT).show()
    }

    private fun showRemoteHelp() {
        android.app.AlertDialog.Builder(this).setTitle("PlayON Remote")
            .setMessage("Use D-pad to move between channel cards and OK/Enter to play the focused channel. Back exits fullscreen.")
            .setPositiveButton("Enable TV Mode") { _, _ -> if (!tvMode) toggleTvMode() }
            .setNegativeButton("Close", null).show()
    }
    private fun playbackReady(): Boolean = ::playback.isInitialized && playback.isPlaying()

    private fun revealControls() {
        if (!::controlsOverlay.isInitialized) return
        controlsOverlay.visibility = View.VISIBLE
        if (::fullscreenButton.isInitialized) fullscreenButton.visibility = View.VISIBLE
        controlsHandler.removeCallbacks(hideControls)
        controlsHandler.postDelayed(hideControls, 3_000)
    }

    private fun toggleControls() {
        if (!::controlsOverlay.isInitialized) return
        if (controlsOverlay.visibility == View.VISIBLE || (::fullscreenButton.isInitialized && fullscreenButton.visibility == View.VISIBLE)) {
            controlsHandler.removeCallbacks(hideControls)
            controlsOverlay.visibility = View.GONE
            if (::fullscreenButton.isInitialized) fullscreenButton.visibility = View.GONE
        } else revealControls()
    }

    private fun toggleFullscreen() {
        if (!::rootContainer.isInitialized || !::pageContainer.isInitialized || !::playerStage.isInitialized) return
        if (!fullscreen) {
            // Fullscreen is landscape and contains only the native video stage.
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            pageContainer.removeView(playerStage)
            pageContainer.visibility = View.GONE
            rootContainer.addView(playerStage, LinearLayout.LayoutParams(-1, -1))
            fullscreen = true
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        } else {
            rootContainer.removeView(playerStage)
            pageContainer.addView(playerStage, 1, normalStageParams)
            pageContainer.visibility = View.VISIBLE
            fullscreen = false
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    private fun showGestureIndicator(message: String) {
        if (!::gestureIndicator.isInitialized) return
        gestureIndicator.text = message
        gestureIndicator.visibility = View.VISIBLE
        controlsHandler.removeCallbacks(gestureHide)
        controlsHandler.postDelayed(gestureHide, 900L)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && fullscreen) { toggleFullscreen(); return true }
        return super.onKeyDown(keyCode, event)
    }

    override fun onStop() {
        // Home, app switch, or leaving PlayON must stop both audio and video.
        if (::playback.isInitialized) {
            playback.stopPlayback()
            if (::playPauseButton.isInitialized) playPauseButton.text = "▶"
        }
        if (::playerView.isInitialized) playerView.keepScreenOn = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onStop()
    }

    override fun onStart() {
        super.onStart()
        if (::playerView.isInitialized) playerView.keepScreenOn = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onDestroy() {
        controlsHandler.removeCallbacks(hideControls)
        if (::playback.isInitialized) playback.release()
        io.shutdownNow()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onDestroy()
    }

    companion object {
        private const val INITIAL_VISIBLE_CHANNELS = 36
        private const val PLAYLIST_URL =
            "https://raw.githubusercontent.com/Avijeet72/my-playlist/main/PlayON.m3u"
    }
}
