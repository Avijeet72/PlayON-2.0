package com.playon.app

import android.os.Bundle
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.core.view.WindowCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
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
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.launch

private val PlayOnBackground = Color(0xFF080D14)
private val PlayOnSurface = Color(0xFF101C29)
private val PlayOnSurface2 = Color(0xFF142838)
private val PlayOnBorder = Color(0xFF164E63)
private val PlayOnTeal = Color(0xFF20D6C2)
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
    var favoritesOnly by remember { mutableStateOf(false) }
    var favorites by remember { mutableStateOf(setOf<String>()) }
    val scope = rememberCoroutineScope()
    val isTv = remember {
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
                    Modifier.fillMaxWidth().height(52.dp).background(Color(0xF20D0F14))
                        .border(width = 1.dp, color = PlayOnBorder.copy(alpha = .65f)),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { showMenu = true }, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Default.Menu, "Open menu", tint = PlayOnTeal, modifier = Modifier.size(25.dp))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 1.dp)) {
                        Text("Play", color = Color(0xFFE6F7F7), fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp)
                        Box(
                            Modifier.size(27.dp).background(
                                Brush.linearGradient(listOf(Color(0xFF67E8F9), PlayOnBlue)), CircleShape
                            ),
                            contentAlignment = Alignment.Center
                        ) { Icon(Icons.Default.PlayArrow, null, tint = Color(0xFF031724), modifier = Modifier.size(21.dp)) }
                        Text("N", color = Color(0xFF99F6E4), fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp)
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = { favoritesOnly = !favoritesOnly }, modifier = Modifier.size(38.dp)) {
                        Icon(Icons.Default.FavoriteBorder, "Favourites", tint = if (favoritesOnly) PlayOnTeal else PlayOnMuted, modifier = Modifier.size(20.dp))
                    }
                    IconButton(onClick = { showMenu = true }, modifier = Modifier.size(38.dp)) {
                        Icon(Icons.Default.MoreVert, "More", tint = PlayOnMuted, modifier = Modifier.size(22.dp))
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
                    Modifier.fillMaxSize().padding(horizontal = if (isTv) 18.dp else 6.dp)
                ) {
                    Spacer(Modifier.height(if (isTv) 10.dp else 2.dp))
                    Box(
                        Modifier.fillMaxWidth().aspectRatio(16f / 9f)
                            .background(Color.Black, RoundedCornerShape(if (isTv) 10.dp else 7.dp))
                            .border(1.dp, PlayOnBorder, RoundedCornerShape(if (isTv) 10.dp else 7.dp))
                    ) {
                        AndroidView(
                            factory = { viewContext ->
                                PlayerView(viewContext).apply {
                                    useController = true
                                    controllerAutoShow = false
                                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                                    setPlayer(player)
                                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                                }
                            },
                            update = { it.player = player },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = if (isTv) 9.dp else 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                channels.getOrNull(selected)?.name ?: "Choose a channel",
                                color = PlayOnText, fontWeight = FontWeight.Bold, fontSize = 16.sp,
                                maxLines = 1
                            )
                            Text(status, color = PlayOnMuted, fontSize = 10.sp, maxLines = 1)
                        }
                        TextButton(onClick = { if (selected > 0) playChannel(selected - 1) }) { Text("‹", color = PlayOnTeal, fontSize = 23.sp) }
                        TextButton(onClick = { if (selected + 1 < channels.size) playChannel(selected + 1) }) { Text("›", color = PlayOnTeal, fontSize = 23.sp) }
                    }

                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(if (favoritesOnly) "FAVOURITES" else "LIVE CHANNELS", color = PlayOnTeal, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.2.sp)
                        Spacer(Modifier.weight(1f))
                        Text("${channels.size} CHANNELS", color = PlayOnMuted, fontSize = 10.sp)
                    }
                    OutlinedTextField(
                        value = search,
                        onValueChange = { search = it },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp, max = 56.dp),
                        placeholder = { Text("Search channels", color = PlayOnMuted) },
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
                    val visibleChannels = channels.withIndex().filter { (_, channel) ->
                        (!favoritesOnly || favorites.contains(channel.streamUrl)) &&
                            channel.name.contains(search, ignoreCase = true)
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
                            columns = GridCells.Adaptive(minSize = if (isTv) 170.dp else 145.dp),
                            modifier = Modifier.fillMaxWidth().weight(1f),
                            contentPadding = PaddingValues(bottom = 18.dp),
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                            verticalArrangement = Arrangement.spacedBy(9.dp)
                        ) {
                            itemsIndexed(visibleChannels, key = { _, item -> item.value.streamUrl }) { _, indexed ->
                                val channelIndex = indexed.index
                                val channel = indexed.value
                                ChannelCard(
                                    channel = channel,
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
        }
    }
}

@Composable
private fun ChannelCard(
    channel: TvChannel,
    selected: Boolean,
    favorite: Boolean,
    onClick: () -> Unit,
    onFavorite: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val active = selected || focused
    Row(
        Modifier.fillMaxWidth().height(if (focused || selected) 86.dp else 82.dp)
            .background(
                Brush.linearGradient(
                    if (active) listOf(Color(0xFF123B49), Color(0xFF102A45))
                    else listOf(PlayOnSurface, Color(0xFF101923))
                ),
                RoundedCornerShape(10.dp)
            )
            .border(1.dp, if (active) PlayOnTeal else PlayOnBorder.copy(alpha = .7f), RoundedCornerShape(10.dp))
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .focusable()
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (!channel.logoUrl.isNullOrBlank()) {
            AsyncImage(
                model = channel.logoUrl,
                contentDescription = channel.name,
                modifier = Modifier.size(46.dp).background(Color(0xFF07111B), RoundedCornerShape(8.dp))
                    .padding(4.dp)
            )
        } else {
            Box(
                Modifier.size(46.dp).background(
                    Brush.linearGradient(listOf(PlayOnTeal.copy(alpha = .22f), PlayOnBlue.copy(alpha = .25f))),
                    RoundedCornerShape(8.dp)
                ),
                contentAlignment = Alignment.Center
            ) {
                Text(channel.name.take(1).uppercase(), color = PlayOnTeal, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
            }
        }
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text(channel.name, color = PlayOnText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
            Text(channel.group, color = PlayOnMuted, fontSize = 9.sp, maxLines = 1)
        }
        IconButton(onClick = onFavorite, modifier = Modifier.size(30.dp)) {
            Icon(
                if (favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                contentDescription = if (favorite) "Remove favourite" else "Add favourite",
                tint = if (favorite) PlayOnTeal else PlayOnMuted,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}
