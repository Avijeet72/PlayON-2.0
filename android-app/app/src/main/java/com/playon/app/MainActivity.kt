package com.playon.app

import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
import android.widget.ProgressBar
import android.content.res.ColorStateList
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.activity.ComponentActivity
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import java.util.concurrent.Executors

/** Native PlayON UI. No WebView; Media3 playback remains in NativePlaybackEngine. */
class MainActivity : ComponentActivity() {
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var updater: PlayOnUpdater
    private val repository = PlaylistRepository()
    private lateinit var playback: NativePlaybackEngine
    private lateinit var playerView: PlayerView
    private lateinit var rootContainer: LinearLayout
    private lateinit var pageContainer: LinearLayout
    private lateinit var playerStage: android.widget.FrameLayout
    private lateinit var channelSwitchIndicator: ProgressBar
    private lateinit var normalStageParams: LinearLayout.LayoutParams
    private lateinit var grid: RecyclerView
    private lateinit var channelAdapter: ChannelAdapter
    private lateinit var menuButton: TextView
    private lateinit var overflowButton: TextView
    private lateinit var serverButton: TextView
    private lateinit var serverLabel: TextView
    private lateinit var landscapeServerPanel: LinearLayout
    private lateinit var landscapeServerLabel: TextView
    private lateinit var landscapeServerButton: TextView
    private lateinit var controlsOverlay: LinearLayout
    private lateinit var fullscreenButton: TextView
    private val controlsHandler = Handler(Looper.getMainLooper())
    private val hideControls = Runnable {
        if (::controlsOverlay.isInitialized) controlsOverlay.visibility = View.GONE
        if (::fullscreenButton.isInitialized) fullscreenButton.visibility = View.GONE
        if (::landscapeServerPanel.isInitialized && fullscreen) landscapeServerPanel.visibility = View.GONE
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
    private var displayMode = "AUTO"
    private var currentStatusText = "Connecting to PlayON playlist…"
    private var fullscreen = false
    @Volatile private var playlistLoading = false
    private var initialAutoplayStarted = false
    private var initialControlsAutoHideScheduled = false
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
        displayMode = getPreferences(MODE_PRIVATE).getString("display_mode", "AUTO") ?: "AUTO"
        tvMode = when (displayMode) {
            "TV" -> true
            "MOBILE" -> false
            else -> isTelevisionDevice()
        }
        applySystemUiForDisplayMode()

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
        menuButton = button("☰", 23, teal) { showNavigationMenu() }.apply {
            background = rounded(0xFF102B35.toInt(), 14, 0x5535DECF, 1)
            contentDescription = "Open navigation menu"
            elevation = dp(2).toFloat()
        }
        header.addView(menuButton, LinearLayout.LayoutParams(dp(48), dp(48)))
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
        overflowButton = button("⋮", 25, white) { showMenu() }.apply {
            background = rounded(0xFF111D2A.toInt(), 13, 0x4435DECF, 1)
            contentDescription = "More PlayON options"
            elevation = dp(2).toFloat()
        }
        header.addView(overflowButton, LinearLayout.LayoutParams(dp(44), dp(46)))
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
        channelSwitchIndicator = ProgressBar(this).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(teal)
            visibility = View.GONE
            elevation = dp(18).toFloat()
            contentDescription = "Connecting to selected channel"
        }
        playerStage.addView(channelSwitchIndicator,
            android.widget.FrameLayout.LayoutParams(dp(20), dp(20), Gravity.LEFT or Gravity.TOP).apply {
                leftMargin = dp(10)
                topMargin = dp(10)
            })
        controlsOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            // Controls float directly over the video; no wide translucent pill.
            background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            setPadding(0, 0, 0, 0)
            elevation = 0f
            isClickable = false
            clipChildren = false
            clipToPadding = false
        }
        fun controlGradient(colors: IntArray, strokeColor: Int) =
            GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors).apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(3), strokeColor)
            }
        fun navControl(symbol: String, action: () -> Unit) = button(symbol, 19, teal) { action() }.apply {
            background = controlGradient(
                intArrayOf(0xFF202D40.toInt(), 0xFF071321.toInt()),
                0xFF16BBD0.toInt()
            )
            elevation = 0f
            translationZ = 0f
            includeFontPadding = false
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                defaultFocusHighlightEnabled = false
            }
            stateListAnimator = null
            foreground = null
            contentDescription = if (symbol == "|◀") "Previous channel" else "Next channel"
        }
        controlsOverlay.addView(navControl("|◀") { playRelative(-1); revealControls() },
            LinearLayout.LayoutParams(dp(44), dp(44)))
        playPauseButton = button("▶", 27, Color.BLACK) {
            if (playback.isPlaying()) playback.pause() else playback.resume()
            playPauseButton.text = if (playback.isPlaying()) "Ⅱ" else "▶"
            revealControls()
        }.apply {
            background = controlGradient(
                intArrayOf(0xFFFFD978.toInt(), 0xFFFFA900.toInt(), 0xFFE58A00.toInt()),
                0xFFFFE6A6.toInt()
            )
            // Keep the gold rim from the reference, without a dark shadow or focus ring.
            elevation = 0f
            translationZ = 0f
            includeFontPadding = false
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                defaultFocusHighlightEnabled = false
            }
            stateListAnimator = null
            foreground = null
            contentDescription = "Play or pause"
        }
        controlsOverlay.addView(playPauseButton,
            LinearLayout.LayoutParams(dp(60), dp(60)).apply {
                leftMargin = dp(18)
                rightMargin = dp(18)
            })
        controlsOverlay.addView(navControl("▶|") { playRelative(1); revealControls() },
            LinearLayout.LayoutParams(dp(44), dp(44)))
        // Keep playback controls mathematically centered in the video stage.
        // FrameLayout recalculates CENTER after portrait/landscape size changes.
        val navigationParams = android.widget.FrameLayout.LayoutParams(
            -1, -2, Gravity.CENTER
        )
        playerStage.addView(controlsOverlay, navigationParams)
        playerStage.setOnClickListener { toggleControls() }
        playerView.setOnClickListener { toggleControls() }
        controlsOverlay.visibility = View.VISIBLE

        // Persistent Fit / Stretch controls layered above the video surface.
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
        sizingControls.addView(sizingButton("Fit", AspectRatioFrameLayout.RESIZE_MODE_FIT, false))
        sizingControls.addView(sizingButton("Stretch", AspectRatioFrameLayout.RESIZE_MODE_FILL, true))
        fullscreenButton = button("⛶", 19, teal) { toggleFullscreen(); revealControls() }.apply {
            background = rounded(0xF20B1722.toInt(), 13)
            elevation = dp(14).toFloat()
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                defaultFocusHighlightEnabled = false
            }
            stateListAnimator = null
            foreground = null
            contentDescription = "Toggle fullscreen"
        }
        playerStage.addView(fullscreenButton, android.widget.FrameLayout.LayoutParams(dp(44), dp(42), Gravity.RIGHT or Gravity.BOTTOM).apply { rightMargin = dp(9); bottomMargin = dp(9) })

        // Landscape-only server switcher stays on top of the video in fullscreen.
        landscapeServerPanel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = rounded(0xE8171D24.toInt(), 16, 0xFF343A42.toInt(), 1)
            setPadding(dp(6), dp(6), dp(6), dp(6))
            elevation = dp(14).toFloat()
            visibility = View.GONE
        }
        landscapeServerLabel = button("←", 21, white) {
            changeCurrentServer(-1)
            revealControls()
        }.apply {
            background = rounded(0xFF292929.toInt(), 12, 0xFF3A3A3A.toInt(), 1)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            minWidth = dp(58)
            contentDescription = "Previous server"
        }
        landscapeServerButton = button("→", 21, Color.BLACK) {
            changeCurrentServer(1)
            revealControls()
        }.apply {
            background = rounded(0xFFFFA51A.toInt(), 12)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            minWidth = dp(58)
            contentDescription = "Next server"
        }
        landscapeServerPanel.addView(landscapeServerLabel, LinearLayout.LayoutParams(dp(58), dp(44)))
        landscapeServerPanel.addView(landscapeServerButton, LinearLayout.LayoutParams(dp(58), dp(44)).apply {
            leftMargin = dp(6)
        })
        // Keep the compact server arrows immediately left of the fullscreen control.
        // Both controls stay aligned along the bottom edge in landscape mode.
        playerStage.addView(landscapeServerPanel, android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.RIGHT or Gravity.BOTTOM).apply {
            rightMargin = dp(62) // 44dp fullscreen button + 9dp outer margin + 9dp gap
            bottomMargin = dp(9)
        })
        normalStageParams = LinearLayout.LayoutParams(-1, dp(218)).apply { topMargin = dp(8); bottomMargin = dp(4) }
        pageContainer.addView(playerStage, normalStageParams)
        // Keep Fit / Stretch below the video, not over the picture.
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
        status = label("Connecting to PlayON playlist…", 10, muted).apply {
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = rounded(Color.TRANSPARENT, 9)
        }
        currentText.addView(status)
        current.addView(currentText, LinearLayout.LayoutParams(0, -2, 1f))
        val serverControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(0xFF0C1725.toInt(), 14, 0xFF24445B.toInt(), 1)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        serverButton = button("CHANGE", 10, white) { showServerSelection() }.apply {
            background = rounded(0xFF183044.toInt(), 10, 0xFF3A6678.toInt(), 1)
            contentDescription = "Choose a numbered server or automatic mode"
            isEnabled = false
            setPadding(dp(8), dp(7), dp(8), dp(7))
            minWidth = dp(62)
        }
        serverLabel = label("SERVER 1", 10, Color.rgb(45, 145, 255), true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(9), dp(8), dp(9), dp(8))
            background = rounded(0x332D91FF, 10, 0xFF2D91FF.toInt(), 1)
            minWidth = dp(78)
            contentDescription = "Currently connected server"
        }
        // Premium player control order: connected server on the left, CHANGE on the right.
        serverControls.addView(serverLabel, LinearLayout.LayoutParams(-2, dp(34)))
        serverControls.addView(serverButton, LinearLayout.LayoutParams(-2, dp(34)).apply {
            leftMargin = dp(6)
        })
        current.addView(serverControls, LinearLayout.LayoutParams(-2, dp(42)).apply {
            leftMargin = dp(8)
        })
        pageContainer.addView(current)

        val categories = horizontalStrip(pageContainer)
        val categoryChips = mutableListOf<TextView>()
        fun refreshCategorySelection() {
            categoryChips.forEach { item ->
                val selected = item.text.toString() == category
                item.setTextColor(if (selected) Color.BLACK else white)
                item.background = rounded(
                    if (selected) Color.rgb(20, 151, 135) else Color.rgb(24, 29, 43),
                    11,
                    if (selected) teal else Color.rgb(53, 60, 78),
                    1
                )
                item.isSelected = selected
                item.contentDescription = "${item.text}" + if (selected) ", selected" else ""
            }
        }
        listOf("ALL", "BANGLA", "INDIAN", "NEWS", "SPORTS", "ENTERTAINMENT").forEach { name ->
            val item = chip(name, name == category) {
                category = name
                refreshCategorySelection()
                renderChannels()
            }
            categoryChips.add(item)
            categories.addView(item)
        }
        refreshCategorySelection()

        // Compact channel-first layout: the grid gets priority over section headings.
        countBadge = label("LOADING CHANNELS…", 13, teal, true).apply {
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
            setPadding(dp(12), 0, dp(12), 0)
            background = rounded(0xFF101D2B.toInt(), 10, 0xFF24445B.toInt(), 1)
            contentDescription = "Total channel count"
        }
        // A fixed, compact counter improves readability without changing the grid layout.
        pageContainer.addView(countBadge, LinearLayout.LayoutParams(-1, dp(32)).apply {
            bottomMargin = dp(5)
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
            // TV uses a wider grid; phones retain the compact touch layout.
            layoutManager = GridLayoutManager(this@MainActivity, channelColumnCount())
            setHasFixedSize(true)
            itemAnimator = null
            isNestedScrollingEnabled = false
        }
        channelAdapter = ChannelAdapter(::playChannel) { channel ->
            toggleFavourite(channel)
        }
        channelAdapter.setTvMode(tvMode)
        grid.adapter = channelAdapter
        pageContainer.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))


        setContentView(rootContainer)
        showLaunchOverlay()
        updater = PlayOnUpdater(this, io)
        updater.register()
        favourites.addAll(getPreferences(MODE_PRIVATE).getStringSet("favourites", emptySet()) ?: emptySet())
        val storedPlaylistUrl = getPreferences(MODE_PRIVATE).getString("playlist_url", PLAYLIST_URL) ?: PLAYLIST_URL
        // Migrate older installs away from direct public code-host playlist URLs.
        currentPlaylistUrl = if (storedPlaylistUrl.contains("raw.", true) &&
            storedPlaylistUrl.contains("usercontent", true)) PLAYLIST_URL else storedPlaylistUrl
        if (currentPlaylistUrl != storedPlaylistUrl) {
            getPreferences(MODE_PRIVATE).edit().putString("playlist_url", currentPlaylistUrl).apply()
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = renderChannels()
            override fun afterTextChanged(s: Editable?) = Unit
        })

        // Let Android draw the complete PlayON interface before constructing ExoPlayer
        // or starting any playlist/update network work. This keeps startup UI responsive.
        rootContainer.postOnAnimation {
            if (isFinishing || isDestroyed) return@postOnAnimation
            playback = NativePlaybackEngine(this, playerView) { message ->
                runOnUiThread {
                    if (::status.isInitialized) updatePlaybackStatus(message)
                    if (::channelSwitchIndicator.isInitialized) {
                        val switching = message.startsWith("Switching") ||
                            message.startsWith("Source slow") ||
                            message.startsWith("Connected • opening") ||
                            message.startsWith("Trying ")
                        channelSwitchIndicator.visibility = if (switching) View.VISIBLE else View.GONE
                    }
                    currentStatusText = message
                    if (message.startsWith("Channel unavailable") && ::playback.isInitialized) {
                        playback.currentChannel()?.let { previous ->
                            currentChannel = previous
                            if (::currentName.isInitialized) currentName.text = previous.name
                            if (::channelAdapter.isInitialized) renderChannels()
                        }
                    }
                    if (::playPauseButton.isInitialized && ::playback.isInitialized) {
                        playPauseButton.text = if (playback.isPlaying()) "Ⅱ" else "▶"
                    }
                    if (::playback.isInitialized && playback.isPlaying() && !initialControlsAutoHideScheduled) {
                        initialControlsAutoHideScheduled = true
                        controlsHandler.postDelayed(hideControls, 3_000)
                    }
                }
            }
            loadPlaylist()
            checkForPlayOnUpdate(silentIfCurrent = true, force = false)
        }
    }


    /**
     * Keeps the branded launch screen visible for 2.5 seconds while playlist
     * loading and first-channel autoplay continue underneath it.
     */
    private fun showLaunchOverlay() {
        val content = findViewById<android.widget.FrameLayout>(android.R.id.content)
        val overlay = android.widget.FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(3, 15, 25))
            isClickable = true
            isFocusable = true
            contentDescription = "PlayON is starting"
        }
        val brand = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        brand.addView(ImageView(this).apply {
            setImageResource(R.drawable.playon_logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dp(144), dp(144)))
        brand.addView(label("PlayON", 30, white, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(22), 0, 0)
        })
        brand.addView(label("Your World of\nEntertainment", 16, muted).apply {
            gravity = Gravity.CENTER
            includeFontPadding = false
            setPadding(0, dp(8), 0, 0)
        })
        val auraFooter = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = rounded(0xFF07131D.toInt(), 12, 0x887E6335.toInt(), 1)
            elevation = dp(2).toFloat()
        }
        auraFooter.addView(ImageView(this).apply {
            setImageResource(R.drawable.aura_cube)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "PlayON Aura symbol"
        }, LinearLayout.LayoutParams(dp(20), dp(20)))
        auraFooter.addView(ImageView(this).apply {
            setImageResource(R.drawable.playon_logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "PlayON logo"
        }, LinearLayout.LayoutParams(dp(23), dp(23)).apply {
            leftMargin = dp(9)
            rightMargin = dp(9)
        })
        val auraText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            addView(label("POWERED BY", 8, 0xFF9EACB8.toInt(), true).apply {
                letterSpacing = 0.20f
                includeFontPadding = false
            })
            addView(label("PlayON Aura", 13, 0xFFE8C783.toInt(), true).apply {
                typeface = Typeface.create("serif", Typeface.BOLD_ITALIC)
                letterSpacing = 0.035f
                includeFontPadding = false
                setShadowLayer(dp(5).toFloat(), 0f, 0f, 0x557D5A25)
            })
        }
        auraFooter.addView(auraText)
        val progress = android.widget.ProgressBar(this).apply {
            isIndeterminate = true
            if (android.os.Build.VERSION.SDK_INT >= 21) {
                indeterminateTintList = android.content.res.ColorStateList.valueOf(teal)
            }
        }
        brand.addView(progress, LinearLayout.LayoutParams(dp(24), dp(24)).apply {
            gravity = Gravity.CENTER
            topMargin = dp(72)
        })
        overlay.addView(brand, android.widget.FrameLayout.LayoutParams(
            -2, -2, Gravity.CENTER
        ))
        content.addView(overlay, android.widget.FrameLayout.LayoutParams(-1, -1))
        Handler(Looper.getMainLooper()).postDelayed({
            if (!isFinishing && !isDestroyed) content.removeView(overlay)
        }, 2_500L)
    }

    private fun loadPlaylist() {
        if (playlistLoading) return
        playlistLoading = true
        status.text = "Loading saved channels…"
        currentStatusText = "Loading saved channels…"
        io.execute {
            try {
                val cached = repository.loadCached(this, currentPlaylistUrl)
                val starter = if (cached.isEmpty()) {
                    repository.loadBundledStarter(this, currentPlaylistUrl)
                } else emptyList()
                val initial = cached.ifEmpty { starter }
                if (initial.isNotEmpty()) runOnUiThread {
                    channels = initial
                    activeView = "ALL"
                    renderChannels()
                    val sourceLabel = if (cached.isNotEmpty()) "saved" else "quick-start"
                    status.text = "Ready • ${initial.size} ${sourceLabel} channels • Updating…"
                    currentStatusText = status.text.toString()
                    // Cached or bundled channels appear immediately; the full playlist refresh runs in the background.
                    if (!initialAutoplayStarted && currentChannel == null) {
                        initialAutoplayStarted = true
                        initial.firstOrNull()?.let { playChannel(it) }
                    }
                }
                val updated = repository.refresh(this, currentPlaylistUrl)
                runOnUiThread {
                    channels = updated
                    activeView = "ALL"
                    renderChannels()
                    status.text = "Ready • ${updated.size} channels • Native ExoPlayer"
                    currentStatusText = status.text.toString()
                    playlistLoading = false
                    // Cold installs without a cache start the first channel as soon as the playlist arrives.
                    if (!initialAutoplayStarted && currentChannel == null) {
                        initialAutoplayStarted = true
                        updated.firstOrNull()?.let { playChannel(it) }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    playlistLoading = false
                    val message = if (channels.isNotEmpty()) "Using saved playlist • ${channels.size} channels • Refresh failed"
                        else "Playlist load failed: ${e.message ?: "Network error"}"
                    status.text = message
                    currentStatusText = message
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

    private fun updatePlaybackStatus(message: String) {
        // Never expose provider/source names in the player UI.
        status.text = when {
            message.startsWith("Playing", true) -> "Playing • Live"
            message.startsWith("Ready", true) -> "Connected • Live"
            message.startsWith("Buffering", true) -> "Buffering…"
            message.startsWith("Trying", true) -> "Connecting…"
            message.startsWith("Source failed", true) -> "Switching server…"
            message.startsWith("All ", true) -> "Server unavailable • Retrying…"
            else -> message.substringBefore(" • ")
        }
        refreshServerButton()
        val activeUrl = if (::playback.isInitialized) playback.currentSourceUrl() else null
        val sources = currentChannel?.let { channelSourceOptions(it) }.orEmpty()
        val index = activeUrl?.let { url -> sources.indexOfFirst { it.url == url } } ?: -1
        val accent = serverAccent(if (index >= 0) index + 1 else 1)
        status.setTextColor(accent)
        status.background = rounded(
            Color.argb(28, Color.red(accent), Color.green(accent), Color.blue(accent)),
            9, accent, 1
        )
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
        val totalCount = channels.size
        countBadge.text = if (totalCount == 0 && playlistLoading) {
            "LOADING CHANNELS…"
        } else if (filtered.size == totalCount) {
            "TOTAL CHANNELS   $totalCount"
        } else {
            "TOTAL CHANNELS   $totalCount     SHOWING   ${filtered.size}"
        }
        countBadge.contentDescription =
            "Total channels: $totalCount. Currently showing: ${filtered.size}."
        channelAdapter.submit(filtered, currentChannel?.name, favourites)
        if (tvMode) grid.post {
            if (!grid.hasFocus()) grid.getChildAt(0)?.requestFocus()
        }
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

    private fun channelSourceOptions(channel: TvChannel): List<StreamSource> {
        val raw = if (channel.streamSources.isNotEmpty()) channel.streamSources
            else channel.streamUrls.map { StreamSource(it) }
        return raw.filter { it.url.startsWith("http://", true) || it.url.startsWith("https://", true) }
            .filterNot { it.tier.equals("DEAD", true) || it.tier.equals("UNCERTAIN", true) }
            .distinctBy { it.url }
    }

    private fun manualSourcePreferenceKey(channel: TvChannel): String {
        val identity = channel.tvgId?.takeIf { it.isNotBlank() } ?: channel.name
        return "manual_source_" + identity.trim().lowercase().hashCode().toUInt().toString(16)
    }

    private fun savedManualSource(channel: TvChannel): String? {
        val prefs = getPreferences(MODE_PRIVATE)
        val key = manualSourcePreferenceKey(channel)
        if (!prefs.contains(key)) return null
        val hash = prefs.getInt(key, 0)
        return channelSourceOptions(channel).firstOrNull { it.url.hashCode() == hash }?.url
    }

    private fun serverAccent(number: Int): Int = when ((number - 1) % 6) {
        0 -> Color.rgb(45, 145, 255)   // Server 1: blue
        1 -> Color.rgb(45, 205, 125)   // Server 2: green
        2 -> Color.rgb(175, 105, 255)  // Server 3: purple
        3 -> Color.rgb(255, 165, 55)   // Server 4: orange
        4 -> Color.rgb(235, 85, 125)   // Server 5: pink
        else -> Color.rgb(45, 205, 205) // Server 6: teal
    }

    private fun refreshServerButton() {
        if (!::serverButton.isInitialized) return
        val channel = currentChannel
        val sources = channel?.let { channelSourceOptions(it) }.orEmpty()
        // Show only a source that has actually rendered a video frame, not one merely being attempted.
        val activeUrl = if (::playback.isInitialized) playback.currentConnectedSourceUrl() else null
        val sourceIndex = activeUrl?.let { url -> sources.indexOfFirst { it.url == url } } ?: -1
        val number = if (sourceIndex >= 0) sourceIndex + 1 else 1
        val accent = serverAccent(number)
        serverLabel.text = if (sourceIndex >= 0) "SERVER $number" else "SERVER —"
        serverLabel.setTextColor(accent)
        serverLabel.background = rounded(
            Color.argb(35, Color.red(accent), Color.green(accent), Color.blue(accent)),
            10, accent, 1
        )
        serverButton.setTextColor(accent)
        serverButton.background = rounded(
            Color.argb(22, Color.red(accent), Color.green(accent), Color.blue(accent)),
            10, accent, 1
        )
        serverButton.isEnabled = sources.size > 1
        serverButton.alpha = if (serverButton.isEnabled) 1f else 0.5f
        if (::landscapeServerLabel.isInitialized) {
            val canSwitch = sources.size > 1
            landscapeServerLabel.isEnabled = canSwitch
            landscapeServerButton.isEnabled = canSwitch
            landscapeServerLabel.alpha = if (canSwitch) 1f else 0.45f
            landscapeServerButton.alpha = if (canSwitch) 1f else 0.45f
        }
    }

    private fun changeCurrentServer(direction: Int = 1) {
        val channel = currentChannel ?: return
        val sources = channelSourceOptions(channel)
        if (sources.size < 2) return
        val activeUrl = playback.currentSourceUrl()
        val currentIndex = activeUrl?.let { url -> sources.indexOfFirst { it.url == url } } ?: -1
        val nextIndex = if (currentIndex < 0) {
            if (direction < 0) sources.lastIndex else 0
        } else (currentIndex + direction).mod(sources.size)
        val next = sources[nextIndex]
        getPreferences(MODE_PRIVATE).edit()
            .putInt(manualSourcePreferenceKey(channel), next.url.hashCode()).apply()
        playChannel(channel, next.url)
    }

    private fun showServerSelection() {
        val channel = currentChannel ?: return
        val sources = channelSourceOptions(channel)
        if (sources.isEmpty()) return
        val options = arrayOf("Automatic (recommended)") +
            sources.indices.map { "Server ${it + 1}" }.toTypedArray()
        android.app.AlertDialog.Builder(this)
            .setTitle("Choose server")
            .setItems(options) { _, which ->
                val key = manualSourcePreferenceKey(channel)
                if (which == 0) {
                    getPreferences(MODE_PRIVATE).edit().remove(key).apply()
                    playChannel(channel, null)
                } else {
                    val selected = sources[which - 1]
                    getPreferences(MODE_PRIVATE).edit()
                        .putInt(key, selected.url.hashCode()).apply()
                    playChannel(channel, selected.url)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun playChannel(channel: TvChannel, preferredSourceUrl: String? = savedManualSource(channel)) {
        if (::search.isInitialized && search.visibility == View.VISIBLE) {
            search.setText("")
            search.clearFocus()
            search.visibility = View.GONE
            val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.hideSoftInputFromWindow(search.windowToken, 0)
        }
        currentChannel = channel
        currentName.text = channel.name
        status.text = if (preferredSourceUrl == null) "Starting • Automatic source selection…" else "Starting • Manual source…"
        refreshServerButton()
        playback.play(channel, preferredSourceUrl)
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
        var dialog: android.app.AlertDialog? = null
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(12))
            background = rounded(0xFF080F19.toInt(), 22, 0xFF1B7775.toInt(), 1)
        }
        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(8), dp(10))
            background = rounded(0xFF102B35.toInt(), 15, 0x5535DECF, 1)
        }
        heading.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(label("PLAYON OPTIONS", 10, teal, true))
            addView(label("Quick actions", 18, white, true))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        heading.addView(button("✕", 20, white) { dialog?.dismiss() },
            LinearLayout.LayoutParams(dp(42), dp(42)))
        content.addView(heading, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })

        fun action(title: String, subtitle: String, glyph: String, run: () -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(7), dp(12), dp(7))
                background = rounded(0xFF111D2A.toInt(), 13, 0x4420BFAF, 1)
                isClickable = true
                isFocusable = true
                setOnClickListener { dialog?.dismiss(); run() }
            }
            row.addView(label(glyph, 20, teal, true), LinearLayout.LayoutParams(dp(38), dp(40)))
            row.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(label(title, 13, white, true))
                addView(label(subtitle, 10, muted))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(label("›", 21, teal))
            content.addView(row, LinearLayout.LayoutParams(-1, dp(54)).apply { bottomMargin = dp(6) })
        }
        action("Refresh Playlist", "Reload the channel list", "↻") { loadPlaylist() }
        action("Stream Monitor", "View playback and source diagnostics", "◉") { showStreamMonitor() }
        action("Settings", "Player and app preferences", "⚙") { showSettings() }
        action("About PlayON", "Project, developer and privacy", "ⓘ") { showAbout() }

        dialog = android.app.AlertDialog.Builder(this).setView(content).create()
        dialog?.show()
        dialog?.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog?.window?.setLayout((resources.displayMetrics.widthPixels * 0.84f).toInt(), -2)
    }

    private fun showNavigationMenu() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(12))
            background = rounded(0xFF080F19.toInt(), 24, 0xFF1B7775.toInt(), 1)
        }
        var dialog: android.app.AlertDialog? = null
        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(10), dp(12))
            background = rounded(0xFF102B35.toInt(), 18, 0x5535DECF, 1)
        }
        val headingText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        headingText.addView(label("PLAYON MENU", 11, teal, true))
        headingText.addView(label("PlayON 2.0", 22, white, true))
        headingText.addView(label("Your Live TV experience", 12, pale))
        heading.addView(headingText, LinearLayout.LayoutParams(0, -2, 1f))
        heading.addView(button("✕", 22, white) { dialog?.dismiss() },
            LinearLayout.LayoutParams(dp(42), dp(42)))
        content.addView(heading, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        fun item(title: String, subtitle: String, glyph: String, action: () -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = rounded(0xFF111D2A.toInt(), 14, 0x4420BFAF, 1)
                isClickable = true
                isFocusable = true
                setOnClickListener { dialog?.dismiss(); action() }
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
        item("Display Mode", "Automatic, Mobile or Android TV layout", "▣") { showDisplayModeDialog() }
        item("PlayON Remote", "Remote and keyboard help", "⌘") { showRemoteHelp() }
        item("Stream Monitor", "Playback and source diagnostics", "◉") { showStreamMonitor() }
        item("Settings", "Player and app preferences", "⚙") { showSettings() }
        item("Check for Updates", "Download the latest PlayON app version", "⬇") { checkForPlayOnUpdate() }
        item("About PlayON", "Project, developer and privacy", "ⓘ") { showAbout() }
        dialog = android.app.AlertDialog.Builder(this).setView(content).create()
        dialog?.show()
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
            "\nLast failure: " + (if (::playback.isInitialized) playback.failureReason().ifBlank { "None" } else "None")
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
        row("Check for Updates", "Find and install the latest PlayON version", "CHECK") {
            checkForPlayOnUpdate()
        }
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

    private fun checkForPlayOnUpdate(silentIfCurrent: Boolean = false, force: Boolean = true) {
        if (!silentIfCurrent) Toast.makeText(this, "Checking for PlayON updates…", Toast.LENGTH_SHORT).show()
        updater.check(force = force) { result ->
            result.onSuccess { update ->
                if (update == null) {
                    if (!silentIfCurrent) android.app.AlertDialog.Builder(this)
                        .setTitle("No new PlayON release")
                        .setMessage("No newer public PlayON release was found yet.")
                        .setPositiveButton("OK", null).show()
                } else {
                    android.app.AlertDialog.Builder(this)
                        .setTitle("PlayON update available")
                        .setMessage("Version ${update.version} is ready. Download and install it now?")
                        .setNegativeButton("Later", null)
                        .setPositiveButton("Update") { _, _ -> updater.download(update) }
                        .show()
                }
            }.onFailure { error ->
                android.app.AlertDialog.Builder(this)
                    .setTitle("Update check failed")
                    .setMessage(error.message ?: "Could not contact the PlayON update service.")
                    .setPositiveButton("OK", null).show()
            }
        }
    }

    private fun showAbout() {
        val about = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(20), dp(22), dp(12))
            background = rounded(0xFF080F19.toInt(), 22, 0xFF1B7775.toInt(), 1)
        }
        about.addView(label("PlayON 2.0", 25, teal, true))
        about.addView(label("SMART LIVE TV PLAYER", 11, pale, true).apply { setPadding(0, dp(3), 0, dp(14)) })
        about.addView(label("CREATED & DEVELOPED BY", 10, muted, true))
        about.addView(label("Avijeet Kumar Roy", 18, white, true).apply { setPadding(0, dp(2), 0, dp(14)) })
        about.addView(label("ABOUT THE PROJECT", 10, teal, true))
        about.addView(label("A native Android IPTV player built with AndroidX Media3 ExoPlayer. Browse channels, manage playlists and favourites, and monitor playback.", 12, white).apply { setPadding(0, dp(5), 0, dp(14)) })
        about.addView(label("PRIVACY", 10, teal, true))
        about.addView(label("PlayON does not collect or transmit personal user information. Favourites and app preferences, including the selected playlist URL, are stored locally on this device. Playlist and stream requests connect to the servers hosting that content.", 12, white).apply { setPadding(0, dp(5), 0, dp(14)) })
        about.addView(label("CONTENT & RESPONSIBILITY", 10, teal, true))
        about.addView(label("PlayON is a player, not a broadcaster or content provider. Use playlists and streams you own or are authorized to access.", 12, white).apply { setPadding(0, dp(5), 0, dp(10)) })
        android.app.AlertDialog.Builder(this).setView(about).setPositiveButton("OK", null).show()
            .apply { window?.setBackgroundDrawableResource(android.R.color.transparent) }
    }

    private fun isTelevisionDevice(): Boolean {
        val leanback = packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)
        val uiMode = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_TYPE_MASK
        return leanback || uiMode == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
    }

    private fun channelColumnCount(): Int {
        if (tvMode) return if (resources.configuration.screenWidthDp >= 1200) 6 else 5
        return if (resources.configuration.smallestScreenWidthDp >= 600) 4 else 3
    }

    private fun applySystemUiForDisplayMode() {
        window.decorView.systemUiVisibility = if (tvMode) {
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        } else {
            View.SYSTEM_UI_FLAG_VISIBLE
        }
    }

    private fun applyDisplayMode(mode: String) {
        displayMode = mode
        tvMode = when (mode) {
            "TV" -> true
            "MOBILE" -> false
            else -> isTelevisionDevice()
        }
        getPreferences(MODE_PRIVATE).edit().putString("display_mode", mode).apply()
        applySystemUiForDisplayMode()
        if (::grid.isInitialized) {
            (grid.layoutManager as? GridLayoutManager)?.spanCount = channelColumnCount()
            if (::channelAdapter.isInitialized) channelAdapter.setTvMode(tvMode)
            grid.requestLayout()
            if (tvMode && grid.childCount == 0) grid.post { grid.getChildAt(0)?.requestFocus() }
        }
        Toast.makeText(this, when (mode) {
            "AUTO" -> if (tvMode) "Auto mode: Android TV layout" else "Auto mode: Mobile layout"
            "TV" -> "TV Mode enabled"
            else -> "Mobile Mode enabled"
        }, Toast.LENGTH_SHORT).show()
    }

    private fun showDisplayModeDialog() {
        val current = displayMode
        val options = arrayOf("Auto detect device", "Mobile Mode", "TV Mode")
        val selected = when (current) { "MOBILE" -> 1; "TV" -> 2; else -> 0 }
        android.app.AlertDialog.Builder(this)
            .setTitle("Choose PlayON display mode")
            .setSingleChoiceItems(options, selected) { dialog, which ->
                applyDisplayMode(when (which) { 1 -> "MOBILE"; 2 -> "TV"; else -> "AUTO" })
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showRemoteHelp() {
        android.app.AlertDialog.Builder(this).setTitle("PlayON Remote")
            .setMessage("Use D-pad to move between channel cards and OK/Enter to play the focused channel. Back exits fullscreen.")
            .setPositiveButton("Enable TV Mode") { _, _ -> applyDisplayMode("TV") }
            .setNegativeButton("Close", null).show()
    }
    private fun playbackReady(): Boolean = ::playback.isInitialized && playback.isPlaying()

    private fun revealControls() {
        if (!::controlsOverlay.isInitialized) return
        controlsOverlay.visibility = View.VISIBLE
        if (::fullscreenButton.isInitialized) fullscreenButton.visibility = View.VISIBLE
        if (fullscreen && ::landscapeServerPanel.isInitialized) {
            landscapeServerPanel.visibility = View.VISIBLE
        }
        controlsHandler.removeCallbacks(hideControls)
        controlsHandler.postDelayed(hideControls, 3_000)
    }

    private fun toggleControls() {
        if (!::controlsOverlay.isInitialized) return
        val anyVisible = controlsOverlay.visibility == View.VISIBLE ||
            (::fullscreenButton.isInitialized && fullscreenButton.visibility == View.VISIBLE) ||
            (fullscreen && ::landscapeServerPanel.isInitialized && landscapeServerPanel.visibility == View.VISIBLE)
        if (anyVisible) {
            controlsHandler.removeCallbacks(hideControls)
            controlsOverlay.visibility = View.GONE
            if (::fullscreenButton.isInitialized) fullscreenButton.visibility = View.GONE
            if (fullscreen && ::landscapeServerPanel.isInitialized) landscapeServerPanel.visibility = View.GONE
        } else revealControls()
    }

    private fun toggleFullscreen() {
        if (!::rootContainer.isInitialized || !::pageContainer.isInitialized || !::playerStage.isInitialized) return
        if (!fullscreen) {
            // Phones switch to landscape; Android TV keeps its native orientation.
            requestedOrientation = if (tvMode) ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            pageContainer.removeView(playerStage)
            pageContainer.visibility = View.GONE
            rootContainer.addView(playerStage, LinearLayout.LayoutParams(-1, -1))
            fullscreen = true
            if (::landscapeServerPanel.isInitialized) landscapeServerPanel.visibility = View.VISIBLE
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        } else {
            rootContainer.removeView(playerStage)
            pageContainer.addView(playerStage, 1, normalStageParams)
            pageContainer.visibility = View.VISIBLE
            fullscreen = false
            if (::landscapeServerPanel.isInitialized) landscapeServerPanel.visibility = View.GONE
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
            requestedOrientation = if (tvMode) ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && fullscreen) { toggleFullscreen(); return true }
        return super.onKeyDown(keyCode, event)
    }

    private fun showExitConfirmation() {
        if (isFinishing || isDestroyed) return

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(22), dp(22), dp(22), dp(18))
            background = rounded(0xFF081321.toInt(), 24, 0xFF20CDBB.toInt(), 1)
        }
        val iconTile = ImageView(this).apply {
            setImageResource(R.drawable.playon_logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "PlayON logo"
            background = rounded(0xFF12313B.toInt(), 18, 0x6635DECF, 1)
            setPadding(dp(5), dp(5), dp(5), dp(5))
        }
        panel.addView(iconTile, LinearLayout.LayoutParams(dp(58), dp(58)).apply {
            gravity = Gravity.CENTER
            bottomMargin = dp(14)
        })
        panel.addView(label("Leaving PlayON?", 21, white, true).apply {
            gravity = Gravity.CENTER
        })
        panel.addView(label("Are you sure you want to exit?", 13, muted).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(7), 0, dp(20))
        })
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val dialog = android.app.AlertDialog.Builder(this).setView(panel).create()
        val no = button("NO, STAY", 12, white) { dialog.dismiss() }.apply {
            background = rounded(0xFF17283A.toInt(), 12, 0xFF35536A.toInt(), 1)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val yes = button("YES, EXIT", 12, 0xFF06131B.toInt()) {
            dialog.dismiss()
            // onDestroy releases the native player and stops background work.
            finish()
        }.apply {
            background = rounded(0xFF35DECF.toInt(), 12)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        actions.addView(no, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })
        actions.addView(yes, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(6) })
        panel.addView(actions)
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.86f).toInt(), -2)
    }

    @Deprecated("Use the Android back dispatcher")
    override fun onBackPressed() {
        if (fullscreen) {
            toggleFullscreen()
        } else {
            showExitConfirmation()
        }
    }

    override fun onResume() {
        super.onResume()
        if (::updater.isInitialized) {
            updater.resumePendingInstall()
            // A throttled foreground check catches releases published while PlayON was closed.
            checkForPlayOnUpdate(silentIfCurrent = true, force = false)
        }
    }

    override fun onStop() {
        // Stop live playback as soon as PlayON leaves the foreground. This also
        // disables automatic source retries while the app is in the background.
        if (::playback.isInitialized) playback.pause()
        super.onStop()
    }

    override fun onDestroy() {
        if (::updater.isInitialized) updater.unregister()
        controlsHandler.removeCallbacks(hideControls)
        if (::playback.isInitialized) playback.release()
        io.shutdownNow()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onDestroy()
    }

    companion object {
        private const val PLAYLIST_URL =
            "https://playon-playlist-gateway.playon2.workers.dev/playlist?name=PlayON.m3u"
    }
}