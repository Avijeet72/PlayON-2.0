package com.playon.app

import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import coil.ImageLoader
import coil.decode.SvgDecoder
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private val PlayOnBackground = Color(0xFF000000)
private val PlayOnSurface = Color(0xFF0B0D18)
private val PlayOnSurface2 = Color(0xFF101827)
private val PlayOnBorder = Color(0xFF263241)
private val PlayOnTeal = Color(0xFF39D6C3)
private val PlayOnBlue = Color(0xFF168BFF)
private val PlayOnText = Color(0xFFE6F7F7)
private val PlayOnMuted = Color(0xFF94A3B8)
private const val DEFAULT_PLAYLIST = "https://raw.githubusercontent.com/Avijeet72/my-playlist/refs/heads/main/PlayON.m3u"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, true)
        window.statusBarColor = android.graphics.Color.rgb(13, 15, 20)
        window.navigationBarColor = android.graphics.Color.rgb(8, 8, 7)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = 0
        setContent { PlayONApp() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayONApp() {
    val context = LocalContext.current
    val repository = remember { PlaylistRepository() }
    val player = remember {
        ExoPlayer.Builder(context).build().apply {
            playWhenReady = true
            repeatMode = Player.REPEAT_MODE_OFF
        }
    }
    var channels by remember { mutableStateOf<List<TvChannel>>(emptyList()) }
    var selected by remember { mutableIntStateOf(-1) }
    var playlistUrl by remember { mutableStateOf(DEFAULT_PLAYLIST) }
    var search by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("Loading playlist…") }
    var loading by remember { mutableStateOf(false) }
    var showPlaylistEditor by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showRemoteDialog by remember { mutableStateOf(false) }
    var remoteStatus by remember { mutableStateOf("Create a secure remote session") }
    var remotePairing by remember { mutableStateOf<RemotePairingInfo?>(null) }
    var isPlayerFullscreen by remember { mutableStateOf(false) }
    var favoritesOnly by remember { mutableStateOf(false) }
    var activeCategory by remember { mutableStateOf("ALL") }
    var activeServer by remember { mutableStateOf("Server 1 - Main") }
    var favorites by remember { mutableStateOf(setOf<String>()) }
    val scope = rememberCoroutineScope()
    val remoteHost = remember { RemoteHostManager() }
    val imageLoader = remember(context) {
        ImageLoader.Builder(context).components { add(SvgDecoder.Factory()) }.build()
    }
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val isTv = remember(configuration) {
        !context.packageManager.hasSystemFeature("android.hardware.touchscreen") ||
            context.resources.configuration.smallestScreenWidthDp >= 600
    }

    fun playChannel(index: Int) {
        val channel = channels.getOrNull(index) ?: return
        selected = index
        val item = MediaItem.Builder()
            .setUri(channel.streamUrl)
            .apply {
                when {
                    channel.streamUrl.contains(".m3u8", true) -> setMimeType(MimeTypes.APPLICATION_M3U8)
                    channel.streamUrl.contains(".mpd", true) -> setMimeType(MimeTypes.APPLICATION_MPD)
                }
            }
            .build()
        player.setMediaItem(item)
        player.prepare()
        player.play()
        status = "Connecting · ${channel.name}"
    }

    fun setPlayerFullscreen(enabled: Boolean) {
        isPlayerFullscreen = enabled
        val activity = context as? Activity ?: return
        activity.requestedOrientation = if (enabled) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        if (enabled) controller.hide(WindowInsetsCompat.Type.systemBars())
        else controller.show(WindowInsetsCompat.Type.systemBars())
    }

    fun handleRemoteCommand(message: JSONObject) {
        if (message.optString("type") != "command") return
        when (message.optString("action")) {
            "previous" -> if (selected > 0) playChannel(selected - 1)
            "next" -> if (selected + 1 < channels.size) playChannel(selected + 1)
            "toggle" -> if (player.isPlaying) player.pause() else player.play()
            "pause" -> player.pause()
            "mute" -> player.volume = 0f
            "unmute" -> player.volume = 1f
            "volumeUp" -> player.volume = (player.volume + 0.05f).coerceAtMost(1f)
            "volumeDown" -> player.volume = (player.volume - 0.05f).coerceAtLeast(0f)
            "setVolume" -> player.volume = message.optDouble("value", player.volume.toDouble()).toFloat().coerceIn(0f, 1f)
            "fullscreen" -> setPlayerFullscreen(!isPlayerFullscreen)
            "jumpChannel" -> {
                val number = message.optInt("channelNumber", 0)
                if (number in 1..channels.size) playChannel(number - 1)
            }
            "playIndex" -> playChannel(message.optInt("index", -1))
            "searchChannels" -> {
                val query = message.optString("query").trim()
                val results = JSONArray()
                channels.forEachIndexed { index, channel ->
                    if (channel.name.contains(query, ignoreCase = true)) {
                        results.put(JSONObject().put("name", channel.name).put("index", index))
                    }
                }
                remoteHost.send(JSONObject().put("type", "channelResults").put("results", results))
            }
        }
    }

    fun startRemoteSession() {
        showRemoteDialog = true
        remotePairing = null
        remoteStatus = "Creating a secure remote session…"
        remoteHost.create(
            onReady = { info -> Handler(Looper.getMainLooper()).post {
                remotePairing = info
                remoteStatus = "Remote ready · Scan the QR code with another device"
            } },
            onMessage = { message -> Handler(Looper.getMainLooper()).post { handleRemoteCommand(message) } },
            onStatus = { message -> Handler(Looper.getMainLooper()).post { remoteStatus = message } }
        )
    }

    fun loadPlaylist() {
        scope.launch {
            loading = true
            status = "Connecting to playlist server…"
            try {
                val loaded = repository.load(playlistUrl.trim())
                channels = loaded
                selected = -1
                status = if (loaded.isEmpty()) "No channels found in this playlist" else "${loaded.size} channels ready"
                if (loaded.isNotEmpty()) playChannel(0)
            } catch (error: Exception) {
                status = error.message ?: "Could not load playlist"
            } finally {
                loading = false
            }
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                status = when (playbackState) {
                    Player.STATE_BUFFERING -> "Buffering…"
                    Player.STATE_READY -> "LIVE · Connected"
                    Player.STATE_ENDED -> "Stream ended"
                    else -> status
                }
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                status = "Stream unavailable · Try another channel"
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    LaunchedEffect(Unit) { loadPlaylist() }
    LaunchedEffect(remotePairing, selected, status, isPlayerFullscreen) {
        while (remotePairing != null) {
            remoteHost.sendState(
                channel = channels.getOrNull(selected)?.name ?: "No channel",
                server = "Native Android",
                paused = !player.isPlaying,
                muted = player.volume <= 0f,
                volume = player.volume,
                fullscreen = isPlayerFullscreen
            )
            delay(1000)
        }
    }
    DisposableEffect(remoteHost) { onDispose { remoteHost.close() } }
    BackHandler(enabled = isPlayerFullscreen) { setPlayerFullscreen(false) }
    BackHandler(enabled = showPlaylistEditor || showMenu || favoritesOnly) {
        when {
            showPlaylistEditor -> showPlaylistEditor = false
            showMenu -> showMenu = false
            else -> favoritesOnly = false
        }
    }

    MaterialTheme(
        colorScheme = darkColorScheme(
            background = PlayOnBackground,
            surface = PlayOnSurface,
            primary = PlayOnTeal,
            secondary = PlayOnBlue,
            onBackground = PlayOnText,
            onSurface = PlayOnText
        )
    ) {
        Surface(Modifier.fillMaxSize(), color = PlayOnBackground) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().height(60.dp).background(Color.Black).padding(horizontal = 6.dp)
                        .border(width = 1.dp, color = Color(0xFF20242B)),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { showMenu = true }, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Default.Menu, "Open menu", tint = PlayOnTeal, modifier = Modifier.size(25.dp))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AsyncImage(
                            model = "https://raw.githubusercontent.com/Avijeet72/PlayON-2.0/redesign-dev/PlayON.svg",
                            imageLoader = imageLoader,
                            contentDescription = "PlayON logo",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.size(36.dp)
                        )
                        Text("PlayON", color = Color(0xFFE6F7F7), fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = .4.sp, maxLines = 1)
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = { search = search.ifBlank { " " } }, modifier = Modifier.size(48.dp).background(PlayOnSurface, CircleShape)) {
                        Icon(Icons.Default.Search, "Search", tint = Color(0xFFB5F5EB), modifier = Modifier.size(21.dp))
                    }
                    Spacer(Modifier.width(7.dp))
                    OutlinedButton(onClick = { startRemoteSession() }, border = BorderStroke(1.dp, Color(0xFF2BC69E)), colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF9AF2D8)), contentPadding = PaddingValues(horizontal = 9.dp, vertical = 6.dp)) {
                        Text("Remote", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    Box {
                        IconButton(onClick = { showOverflowMenu = true }, modifier = Modifier.size(42.dp)) {
                            Icon(Icons.Default.MoreVert, "More options", tint = PlayOnTeal, modifier = Modifier.size(25.dp))
                        }
                        DropdownMenu(expanded = showOverflowMenu, onDismissRequest = { showOverflowMenu = false }) {
                            DropdownMenuItem(text = { Text("PlayON Remote") }, onClick = { showOverflowMenu = false; startRemoteSession() })
                            DropdownMenuItem(text = { Text("Playlist Server") }, onClick = { showOverflowMenu = false; showPlaylistEditor = true })
                            DropdownMenuItem(text = { Text("Favourites") }, onClick = { showOverflowMenu = false; favoritesOnly = !favoritesOnly })
                            DropdownMenuItem(text = { Text("Refresh Playlist") }, onClick = { showOverflowMenu = false; loadPlaylist() })
                        }
                    }
                }

                if (showMenu) {
                    AlertDialog(
                        onDismissRequest = { showMenu = false },
                        containerColor = PlayOnSurface,
                        title = { Text("PlayON", color = PlayOnTeal, fontWeight = FontWeight.Bold) },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { showMenu = false; showPlaylistEditor = true }) { Text("Playlist Server") }
                                TextButton(onClick = { showMenu = false; favoritesOnly = !favoritesOnly }) { Text("Favourites") }
                                TextButton(onClick = { showMenu = false; loadPlaylist() }) { Text("Refresh Playlist") }
                                TextButton(onClick = { showMenu = false; startRemoteSession() }) { Text("PlayON Remote") }
                                Text("Native Android · Phone & TV", color = PlayOnMuted, fontSize = 12.sp)
                            }
                        },
                        confirmButton = { TextButton(onClick = { showMenu = false }) { Text("Close") } }
                    )
                }

                if (showPlaylistEditor) {
                    AlertDialog(
                        onDismissRequest = { showPlaylistEditor = false },
                        containerColor = PlayOnSurface,
                        title = { Text("Playlist Server", color = PlayOnTeal) },
                        text = {
                            OutlinedTextField(
                                value = playlistUrl,
                                onValueChange = { playlistUrl = it },
                                label = { Text("M3U / M3U8 URL") },
                                singleLine = false,
                                minLines = 2,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = PlayOnTeal,
                                    focusedLabelColor = PlayOnTeal,
                                    cursorColor = PlayOnTeal
                                )
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = { showPlaylistEditor = false; loadPlaylist() }) { Text("Connect") }
                        },
                        dismissButton = { TextButton(onClick = { showPlaylistEditor = false }) { Text("Cancel") } }
                    )
                }

                Column(
                    Modifier.fillMaxSize().padding(horizontal = if (isTv) 18.dp else 0.dp)
                ) {
                    Spacer(Modifier.height(if (isTv) 8.dp else 0.dp))
                    Box(
                        Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                            .background(Color.Black, RoundedCornerShape(if (isTv) 10.dp else 0.dp))
                            .border(if (isTv) 1.dp else 0.dp, PlayOnBorder, RoundedCornerShape(if (isTv) 10.dp else 0.dp))
                    ) {
                        AndroidView(
                            factory = { viewContext ->
                                PlayerView(viewContext).apply {
                                    useController = true
                                    controllerAutoShow = true
                                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                                    setPlayer(player)
                                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                                }
                            },
                            update = { it.player = player },
                            modifier = Modifier.fillMaxSize()
                        )
                        IconButton(
                            onClick = { setPlayerFullscreen(true) },
                            modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)
                                .background(Color.Black.copy(alpha = .62f), CircleShape).size(38.dp)
                        ) { Text("⛶", color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold) }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = if (isTv) 3.dp else 16.dp, vertical = if (isTv) 9.dp else 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                channels.getOrNull(selected)?.name ?: "Choose a channel",
                                color = Color(0xFF9AF2D8), fontWeight = FontWeight.Bold, fontSize = if (isTv) 16.sp else 16.sp,
                                maxLines = 1
                            )
                            Text(status, color = PlayOnMuted, fontSize = 10.sp, maxLines = 1)
                        }
                        TextButton(onClick = { if (selected > 0) playChannel(selected - 1) }) { Text("‹", color = PlayOnTeal, fontSize = 23.sp) }
                        TextButton(onClick = { if (selected + 1 < channels.size) playChannel(selected + 1) }) { Text("›", color = PlayOnTeal, fontSize = 23.sp) }
                    }

                    Row(
                        Modifier.fillMaxWidth().height(42.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(24.dp)
                    ) {
                        listOf("ALL", "BANGLA", "INDIAN", "NEWS", "SPORTS", "ENTERTAINMENT").forEach { item ->
                            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { activeCategory = item }) {
                                Text(item, color = if (activeCategory == item) PlayOnTeal else Color(0xFF9CA3AF), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.height(7.dp))
                                Box(Modifier.width(30.dp).height(2.dp).background(if (activeCategory == item) PlayOnTeal else Color.Transparent))
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("All Channels", color = Color(0xFF9AF2D8), fontSize = 21.sp, fontWeight = FontWeight.ExtraBold)
                        Spacer(Modifier.weight(1f))
                        Text("${channels.size} CHANNELS", color = Color(0xFFB9C4D2), fontSize = 10.sp, modifier = Modifier.background(PlayOnSurface, RoundedCornerShape(9.dp)).padding(horizontal = 12.dp, vertical = 10.dp))
                    }
                    OutlinedTextField(
                        value = search,
                        onValueChange = { search = it },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp).heightIn(min = 56.dp, max = 60.dp),
                        placeholder = { Text("Search channels...", color = Color(0xFF8A94A5)) },
                        leadingIcon = { Icon(Icons.Default.Search, null, tint = PlayOnTeal) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = {}),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = PlayOnTeal,
                            unfocusedBorderColor = PlayOnBorder,
                            focusedTextColor = PlayOnText,
                            unfocusedTextColor = PlayOnText,
                            cursorColor = PlayOnTeal
                        )
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("Server 1 - Main" to channels.size, "Server 2 - Bypass" to 0, "Server 3 - BDIX" to 0, "Server 4 - BD IPTV" to 0, "Server 5 - Multiple" to 0).forEach { (serverName, count) ->
                            val active = activeServer == serverName
                            TextButton(onClick = { activeServer = serverName }, modifier = Modifier.background(if (active) Color(0xFF0C625C) else PlayOnSurface, RoundedCornerShape(10.dp)).border(1.dp, if (active) PlayOnTeal else Color(0xFF303744), RoundedCornerShape(10.dp)), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp)) {
                                Text("$serverName  $count", color = if (active) Color.White else Color(0xFFD0D5DF), fontSize = 11.sp, maxLines = 1)
                            }
                        }
                    }
                    Spacer(Modifier.height(5.dp))
                    val visibleChannels = channels.withIndex().filter { (_, channel) ->
                        (!favoritesOnly || favorites.contains(channel.streamUrl)) &&
                            channel.name.contains(search.trim(), ignoreCase = true) &&
                            (activeCategory == "ALL" || channel.group.contains(activeCategory, ignoreCase = true) || (activeCategory == "BANGLA" && channel.group.contains("Bangla", true)))
                    }
                    if (loading) {
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = PlayOnTeal, trackColor = PlayOnSurface2)
                    }
                    if (channels.isEmpty() && !loading) {
                        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(status, color = PlayOnMuted)
                                TextButton(onClick = { loadPlaylist() }) { Icon(Icons.Default.Refresh, null); Text(" Retry") }
                            }
                        }
                    } else {
                        LazyVerticalGrid(
                            columns = if (isTv) GridCells.Adaptive(minSize = 190.dp) else GridCells.Fixed(2),
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            contentPadding = PaddingValues(bottom = 18.dp),
                            horizontalArrangement = Arrangement.spacedBy(if (isTv) 12.dp else 8.dp),
                            verticalArrangement = Arrangement.spacedBy(if (isTv) 12.dp else 10.dp)
                        ) {
                            itemsIndexed(visibleChannels, key = { _, item -> item.value.streamUrl }) { _, indexed ->
                                val channelIndex = indexed.index
                                val channel = indexed.value
                                ChannelCard(
                                    channel = channel,
                                    imageLoader = imageLoader,
                                    selected = selected == channelIndex,
                                    favorite = favorites.contains(channel.streamUrl),
                                    onClick = { playChannel(channelIndex) },
                                    onFavorite = {
                                        favorites = if (favorites.contains(channel.streamUrl)) favorites - channel.streamUrl
                                        else favorites + channel.streamUrl
                                    }
                                )
                            }
                        }
                    }
                }
            }
            if (showRemoteDialog) {
                val qrBitmap = remember(remotePairing) {
                    remotePairing?.let { info ->
                        try {
                            val link = "https://playon-2-0.pages.dev/remote.html?room=${info.room}&pin=${info.pin}"
                            val matrix = QRCodeWriter().encode(link, BarcodeFormat.QR_CODE, 280, 280)
                            Bitmap.createBitmap(280, 280, Bitmap.Config.ARGB_8888).apply {
                                for (x in 0 until 280) for (y in 0 until 280) {
                                    setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
                                }
                            }
                        } catch (_: Exception) { null }
                    }
                }
                AlertDialog(
                    onDismissRequest = { showRemoteDialog = false },
                    containerColor = PlayOnSurface,
                    title = { Text("PlayON Remote", color = PlayOnTeal, fontWeight = FontWeight.Bold) },
                    text = {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(remoteStatus, color = PlayOnMuted, fontSize = 12.sp)
                            if (remotePairing != null) {
                                if (qrBitmap != null) Image(bitmap = qrBitmap.asImageBitmap(), contentDescription = "Remote pairing QR code", modifier = Modifier.size(180.dp))
                                Text("ROOM ID", color = PlayOnMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                Text(remotePairing!!.room, color = PlayOnText, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                Text("6-DIGIT PAIRING CODE", color = PlayOnMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                Text(remotePairing!!.pin, color = PlayOnTeal, fontSize = 25.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 4.sp)
                                Text("Scan with another device or open the PlayON Remote page.", color = PlayOnMuted, fontSize = 11.sp)
                            }
                        }
                    },
                    confirmButton = { TextButton(onClick = { showRemoteDialog = false }) { Text("Close") } },
                    dismissButton = { TextButton(onClick = { remoteHost.close(); remotePairing = null; showRemoteDialog = false; remoteStatus = "Remote disconnected" }) { Text("Stop Remote") } }
                )
            }
            if (isPlayerFullscreen) {
                Dialog(
                    onDismissRequest = { setPlayerFullscreen(false) },
                    properties = DialogProperties(usePlatformDefaultWidth = false)
                ) {
                    Box(Modifier.fillMaxSize().background(Color.Black)) {
                        AndroidView(
                            factory = { viewContext ->
                                PlayerView(viewContext).apply {
                                    useController = true
                                    controllerAutoShow = true
                                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                                    setPlayer(player)
                                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                                }
                            },
                            update = { it.player = player },
                            modifier = Modifier.fillMaxSize()
                        )
                        IconButton(
                            onClick = { setPlayerFullscreen(false) },
                            modifier = Modifier.align(Alignment.TopEnd).padding(14.dp)
                                .background(Color.Black.copy(alpha = .62f), CircleShape).size(44.dp)
                        ) { Text("✕", color = Color.White, fontSize = 21.sp) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChannelCard(
    channel: TvChannel,
    imageLoader: ImageLoader,
    selected: Boolean,
    favorite: Boolean,
    onClick: () -> Unit,
    onFavorite: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val active = selected || focused
    Box(
        Modifier.fillMaxWidth()
            .height(if (active) 150.dp else 142.dp)
            .background(
                Brush.linearGradient(
                    if (active) listOf(Color(0xFF073D3A), Color(0xFF10152A))
                    else listOf(Color(0xFF0B0D18), Color(0xFF0A0C16))
                ),
                RoundedCornerShape(17.dp)
            )
            .border(
                if (active) 2.dp else 1.dp,
                if (active) PlayOnTeal else Color(0xFF303744),
                RoundedCornerShape(17.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .focusable()
            .padding(horizontal = 7.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        IconButton(
            onClick = onFavorite,
            modifier = Modifier.align(Alignment.TopEnd).size(30.dp)
        ) {
            Icon(
                if (favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                contentDescription = if (favorite) "Remove favourite" else "Add favourite",
                tint = if (favorite) Color(0xFFFF647C) else Color(0xFF9ADFD7),
                modifier = Modifier.size(23.dp)
            )
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 3.dp)
        ) {
            if (!channel.logoUrl.isNullOrBlank()) {
                AsyncImage(
                    model = channel.logoUrl,
                    imageLoader = imageLoader,
                    contentDescription = channel.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(70.dp).background(Color.White, RoundedCornerShape(8.dp)).padding(5.dp)
                )
            } else {
                Box(
                    Modifier.size(70.dp).background(
                        Brush.linearGradient(listOf(Color(0xFF071B2A), Color(0xFF06111E))), RoundedCornerShape(9.dp)
                    ).border(1.dp, PlayOnTeal.copy(alpha = .8f), RoundedCornerShape(9.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.PlayArrow, null, tint = PlayOnTeal, modifier = Modifier.size(35.dp))
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                channel.name,
                color = Color(0xFF9AE6D8),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
            if (selected) {
                Spacer(Modifier.height(5.dp))
                Text(
                    "• NOW PLAYING",
                    color = Color.White,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 1.sp,
                    modifier = Modifier.background(Color(0xFF087D87), RoundedCornerShape(20.dp)).padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }
    }
}
