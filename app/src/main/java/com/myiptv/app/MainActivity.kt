package com.myiptv.app

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.FileOutputStream
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.atomic.AtomicBoolean

// --- Data Models ---
enum class AppScreen { HOME, PLAYER }

data class SavedPlaylist(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val url: String = "",
    val localContent: String = "",
    val epgUrl: String = ""
)

data class Channel(
    val name: String,
    val url: String,
    val group: String = "General",
    val tvgId: String = ""
)

data class TrackOption(
    val label: String,
    val groupIndex: Int,
    val trackIndex: Int,
    val isSelected: Boolean
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val prefs = remember { getSharedPreferences("iptv_prefs", Context.MODE_PRIVATE) }
            var isDarkMode by remember { mutableStateOf(prefs.getBoolean("dark_mode", true)) }

            val colorScheme = if (isDarkMode) darkColorScheme(
                primary = Color(0xFF38BDF8),
                background = Color(0xFF0F172A),
                surface = Color(0xFF1E293B)
            ) else lightColorScheme(
                primary = Color(0xFF0284C7),
                background = Color(0xFFF8FAFC),
                surface = Color(0xFFFFFFFF)
            )

            MaterialTheme(colorScheme = colorScheme) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    IptvRootApp(
                        isDarkMode = isDarkMode,
                        onToggleTheme = {
                            isDarkMode = !isDarkMode
                            prefs.edit().putBoolean("dark_mode", isDarkMode).apply()
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun IptvRootApp(isDarkMode: Boolean, onToggleTheme: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("iptv_prefs", Context.MODE_PRIVATE) }

    var currentScreen by remember { mutableStateOf(AppScreen.HOME) }
    var playlists by remember { mutableStateOf(loadPlaylists(prefs)) }
    var activePlaylist by remember { mutableStateOf<SavedPlaylist?>(playlists.firstOrNull()) }
    var allChannels by remember { mutableStateOf(emptyList<Channel>()) }
    var epgMap by remember { mutableStateOf(emptyMap<String, String>()) }
    var favoriteUrls by remember { mutableStateOf(loadFavorites(prefs)) }
    var statusMessage by remember { mutableStateOf("Playlist add karein") }

    // Player launch state
    var playerChannelList by remember { mutableStateOf(emptyList<Channel>()) }
    var playerTitle by remember { mutableStateOf("All Channels") }
    var initialChannelIndex by remember { mutableIntStateOf(0) }

    // Load active playlist & EPG
    LaunchedEffect(activePlaylist) {
        val pl = activePlaylist ?: run {
            allChannels = emptyList()
            statusMessage = "Koi playlist select nahi hai"
            return@LaunchedEffect
        }
        statusMessage = "Channels load ho rahe hain..."
        allChannels = withContext(Dispatchers.IO) {
            val rawM3u = if (pl.localContent.isNotBlank()) pl.localContent else fetchTextFromUrl(pl.url)
            parseM3u(rawM3u)
        }
        statusMessage = if (allChannels.isEmpty()) "Koi channel nahi mila" else "${allChannels.size} channels loaded"

        if (pl.epgUrl.isNotBlank()) {
            epgMap = withContext(Dispatchers.IO) {
                val xml = fetchTextFromUrl(pl.epgUrl)
                parseCurrentEpg(xml)
            }
        } else {
            epgMap = emptyMap()
        }
    }

    fun toggleFavorite(url: String) {
        val updated = if (favoriteUrls.contains(url)) favoriteUrls - url else favoriteUrls + url
        favoriteUrls = updated
        saveFavorites(prefs, updated)
    }

    fun openPlayer(list: List<Channel>, title: String, startIndex: Int = 0) {
        if (list.isEmpty()) {
            Toast.makeText(context, "Koi channel available nahi hai", Toast.LENGTH_SHORT).show()
            return
        }
        playerChannelList = list
        playerTitle = title
        initialChannelIndex = startIndex.coerceIn(0, list.lastIndex)
        currentScreen = AppScreen.PLAYER
    }

    if (currentScreen == AppScreen.HOME) {
        HomeManagerScreen(
            isDarkMode = isDarkMode,
            onToggleTheme = onToggleTheme,
            playlists = playlists,
            activePlaylist = activePlaylist,
            allChannels = allChannels,
            favoriteUrls = favoriteUrls,
            statusMessage = statusMessage,
            onSelectPlaylist = { activePlaylist = it },
            onAddPlaylist = { newPl ->
                val updated = playlists + newPl
                playlists = updated
                savePlaylists(prefs, updated)
                activePlaylist = newPl
            },
            onDeletePlaylist = { pl ->
                val updated = playlists.filterNot { it.id == pl.id }
                playlists = updated
                savePlaylists(prefs, updated)
                if (activePlaylist?.id == pl.id) activePlaylist = updated.firstOrNull()
            },
            onToggleFavorite = ::toggleFavorite,
            onOpenPlayer = ::openPlayer
        )
    } else {
        PlayerScreen(
            isDarkMode = isDarkMode,
            onToggleTheme = onToggleTheme,
            title = playerTitle,
            channels = playerChannelList,
            initialIndex = initialChannelIndex,
            epgMap = epgMap,
            favoriteUrls = favoriteUrls,
            onToggleFavorite = ::toggleFavorite,
            onBack = { currentScreen = AppScreen.HOME }
        )
    }
}

// =========================================================================
// SCREEN 1: HOME MANAGER (Playlists, Categories, Favorites, M3U Export, Recordings)
// =========================================================================
@Composable
fun HomeManagerScreen(
    isDarkMode: Boolean,
    onToggleTheme: () -> Unit,
    playlists: List<SavedPlaylist>,
    activePlaylist: SavedPlaylist?,
    allChannels: List<Channel>,
    favoriteUrls: Set<String>,
    statusMessage: String,
    onSelectPlaylist: (SavedPlaylist) -> Unit,
    onAddPlaylist: (SavedPlaylist) -> Unit,
    onDeletePlaylist: (SavedPlaylist) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onOpenPlayer: (List<Channel>, String, Int) -> Unit
) {
    val context = LocalContext.current
    var selectedTab by remember { mutableIntStateOf(0) }
    var showAddDialog by remember { mutableStateOf(false) }
    var searchCategory by remember { mutableStateOf("") }
    var recordings by remember { mutableStateOf(loadRecordingFiles(context)) }

    val categories = remember(allChannels, searchCategory) {
        allChannels.groupBy { it.group.ifBlank { "General" } }
            .toList()
            .filter { searchCategory.isBlank() || it.first.contains(searchCategory, ignoreCase = true) }
            .sortedBy { it.first }
    }

    val favoriteChannels = remember(allChannels, favoriteUrls) {
        allChannels.filter { favoriteUrls.contains(it.url) }
    }

    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // Top Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Tv, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("My IPTV Pro", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text(statusMessage, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
            }
            FilledTonalButton(
                onClick = { showAddDialog = true },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Add M3U", fontSize = 12.sp)
            }
            IconButton(onClick = onToggleTheme) {
                Icon(if (isDarkMode) Icons.Default.LightMode else Icons.Default.DarkMode, contentDescription = "Theme")
            }
        }

        // Saved Playlists Strip
        if (playlists.isNotEmpty()) {
            LazyRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(playlists) { pl ->
                    val isSelected = pl.id == activePlaylist?.id
                    InputChip(
                        selected = isSelected,
                        onClick = { onSelectPlaylist(pl) },
                        label = { Text(pl.name, maxLines = 1) },
                        trailingIcon = {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Delete",
                                modifier = Modifier.size(16.dp).clickable { onDeletePlaylist(pl) }
                            )
                        }
                    )
                }
            }
        } else {
            Card(
                modifier = Modifier.fillMaxWidth().padding(12.dp).clickable { showAddDialog = true },
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f))
            ) {
                Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.PlaylistAdd, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(10.dp))
                    Text("Shuru karne ke liye apni pehli M3U Playlist add karein", fontWeight = FontWeight.Medium)
                }
            }
        }

        // Quick Action Row: Open All Channels + Export All
        if (allChannels.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { onOpenPlayer(allChannels, activePlaylist?.name ?: "All Channels", 0) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Icon(Icons.Default.PlayCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Play All (${allChannels.size})", fontSize = 13.sp)
                }
                OutlinedButton(
                    onClick = {
                        val msg = exportM3uToDownloads(context, "${activePlaylist?.name ?: "Playlist"}_All", allChannels)
                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    },
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Save M3U", fontSize = 12.sp)
                }
            }
        }

        // Tabs: Categories | Favorites | Recordings
        TabRow(selectedTabIndex = selectedTab) {
            Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("Categories (${categories.size})", fontSize = 12.sp) })
            Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("Favorites (${favoriteChannels.size})", fontSize = 12.sp) })
            Tab(selected = selectedTab == 2, onClick = {
                selectedTab = 2
                recordings = loadRecordingFiles(context)
            }, text = { Text("Recordings", fontSize = 12.sp) })
        }

        when (selectedTab) {
            0 -> {
                // Categories Tab
                OutlinedTextField(
                    value = searchCategory,
                    onValueChange = { searchCategory = it },
                    placeholder = { Text("Category search karein...", fontSize = 13.sp) },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(10.dp)
                )

                LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    items(categories) { (catName, catChannels) ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                                .clickable { onOpenPlayer(catChannels, catName, 0) },
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(catName, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${catChannels.size} channels", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
                                }
                                // Download Category as M3U
                                IconButton(onClick = {
                                    val msg = exportM3uToDownloads(context, catName, catChannels)
                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                }) {
                                    Icon(Icons.Default.Download, contentDescription = "Download Category M3U", tint = MaterialTheme.colorScheme.primary)
                                }
                                Icon(Icons.Default.ChevronRight, contentDescription = null)
                            }
                        }
                    }
                }
            }

            1 -> {
                // Favorites Tab
                if (favoriteChannels.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { onOpenPlayer(favoriteChannels, "Favorites", 0) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("Play Favorites")
                        }
                        FilledTonalButton(
                            onClick = {
                                val msg = exportM3uToDownloads(context, "My_Favorites", favoriteChannels)
                                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                            }
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Download M3U", fontSize = 12.sp)
                        }
                    }
                }

                if (favoriteChannels.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("Abhi koi Favorite channel nahi hai.\nPlayer me ❤️ dabakar add karein.", fontSize = 14.sp)
                    }
                } else {
                    LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        itemsIndexed(favoriteChannels) { idx, ch ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenPlayer(favoriteChannels, "Favorites", idx) }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(ch.name, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                                    Text(ch.group, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                                }
                                IconButton(onClick = { onToggleFavorite(ch.url) }) {
                                    Icon(Icons.Default.Favorite, contentDescription = "Remove Favorite", tint = Color(0xFFEF4444))
                                }
                            }
                            HorizontalDivider(thickness = 0.5.dp)
                        }
                    }
                }
            }

            2 -> {
                // Recordings Tab
                if (recordings.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("Abhi koi recording nahi hai.\nPlayer me REC button dabakar record karein.", fontSize = 14.sp)
                    }
                } else {
                    LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        items(recordings) { file ->
                            val sizeMb = String.format(Locale.US, "%.1f MB", file.length() / (1024f * 1024f))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val recChannel = Channel(name = file.name, url = Uri.fromFile(file).toString(), group = "Recording")
                                        onOpenPlayer(listOf(recChannel), "Recording", 0)
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.VideoFile, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(file.name, fontWeight = FontWeight.Medium, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(sizeMb, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                                }
                                IconButton(onClick = {
                                    file.delete()
                                    recordings = loadRecordingFiles(context)
                                }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete", tint = Color.Red)
                                }
                            }
                            HorizontalDivider(thickness = 0.5.dp)
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AddPlaylistDialog(
            onDismiss = { showAddDialog = false },
            onSave = {
                onAddPlaylist(it)
                showAddDialog = false
            }
        )
    }
}

// =========================================================================
// SCREEN 2: COMPACT PLAYER (Fullscreen + Swipe Gestures + Recording + 6+ Channels Visible)
// =========================================================================
@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    isDarkMode: Boolean,
    onToggleTheme: () -> Unit,
    title: String,
    channels: List<Channel>,
    initialIndex: Int,
    epgMap: Map<String, String>,
    favoriteUrls: Set<String>,
    onToggleFavorite: (String) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val scope = rememberCoroutineScope()
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    var currentIndex by remember { mutableIntStateOf(initialIndex) }
    var isPlaying by remember { mutableStateOf(false) }
    var isFullscreen by remember { mutableStateOf(false) }
    var showOverlayControls by remember { mutableStateOf(true) }
    var searchQuery by remember { mutableStateOf("") }

    // Volume (0..200%) & Brightness (0.05..1.0)
    var volumePercent by remember { mutableFloatStateOf(100f) }
    var brightnessLevel by remember {
        mutableFloatStateOf(
            (activity?.window?.attributes?.screenBrightness ?: 0.5f).let { if (it < 0f) 0.5f else it }
        )
    }
    var gestureHudText by remember { mutableStateOf<String?>(null) }
    var hudJob by remember { mutableStateOf<Job?>(null) }

    // Recording State
    var isRecording by remember { mutableStateOf(false) }
    var recordingSeconds by remember { mutableIntStateOf(0) }
    val recordingFlag = remember { AtomicBoolean(false) }
    var recordingJob by remember { mutableStateOf<Job?>(null) }

    // Dialogs
    var showAudioDialog by remember { mutableStateOf(false) }
    var showQualityDialog by remember { mutableStateOf(false) }

    // ExoPlayer + LoudnessEnhancer
    val exoPlayer = remember { ExoPlayer.Builder(context).build() }
    var loudnessEnhancer by remember { mutableStateOf<LoudnessEnhancer?>(null) }

    fun showHud(msg: String) {
        gestureHudText = msg
        hudJob?.cancel()
        hudJob = scope.launch {
            delay(1200)
            gestureHudText = null
        }
    }

    fun applyVolume(percent: Float) {
        val clamped = percent.coerceIn(0f, 200f)
        volumePercent = clamped
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (clamped <= 100f) {
            val targetVol = ((clamped / 100f) * maxVol).toInt().coerceIn(0, maxVol)
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
            try {
                loudnessEnhancer?.setTargetGain(0)
                loudnessEnhancer?.enabled = false
            } catch (_: Exception) {}
        } else {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, maxVol, 0)
            val boostMb = ((clamped - 100f) * 15f).toInt()
            try {
                if (loudnessEnhancer == null && exoPlayer.audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
                    loudnessEnhancer = LoudnessEnhancer(exoPlayer.audioSessionId)
                }
                loudnessEnhancer?.setTargetGain(boostMb)
                loudnessEnhancer?.enabled = true
            } catch (_: Exception) {}
        }
    }

    fun applyBrightness(level: Float) {
        val clamped = level.coerceIn(0.05f, 1f)
        brightnessLevel = clamped
        activity?.window?.let { win ->
            val lp = win.attributes
            lp.screenBrightness = clamped
            win.attributes = lp
        }
    }

    fun setFullscreen(enable: Boolean) {
        isFullscreen = enable
        val act = activity ?: return
        act.requestedOrientation = if (enable) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        val controller = WindowCompat.getInsetsController(act.window, act.window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (enable) {
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    fun stopRecording() {
        if (!isRecording) return
        recordingFlag.set(false)
        isRecording = false
    }

    fun toggleRecording() {
        if (isRecording) {
            stopRecording()
            Toast.makeText(context, "Recording save ho gayi!", Toast.LENGTH_SHORT).show()
            return
        }
        val ch = channels.getOrNull(currentIndex) ?: return
        if (!ch.url.startsWith("http")) {
            Toast.makeText(context, "Sirf live HTTP/M3U8 streams record ho sakte hain", Toast.LENGTH_SHORT).show()
            return
        }
        recordingFlag.set(true)
        isRecording = true
        recordingSeconds = 0
        Toast.makeText(context, "Recording shuru ho gayi...", Toast.LENGTH_SHORT).show()

        // Timer coroutine
        scope.launch {
            while (isRecording) {
                delay(1000)
                recordingSeconds++
            }
        }

        // Stream recorder coroutine
        recordingJob = scope.launch(Dispatchers.IO) {
            val savedFile = recordLiveStream(context, ch.name, ch.url, recordingFlag)
            withContext(Dispatchers.Main) {
                isRecording = false
                if (savedFile != null && savedFile.length() > 0) {
                    copyRecordingToDownloads(context, savedFile)
                    Toast.makeText(context, "Saved: ${savedFile.name}", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(context, "Recording fail hui (stream unsupported)", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun playAt(index: Int) {
        if (index in channels.indices) {
            stopRecording()
            currentIndex = index
            exoPlayer.setMediaItem(MediaItem.fromUri(channels[index].url))
            exoPlayer.prepare()
            exoPlayer.playWhenReady = true
        }
    }

    // Play initial channel
    LaunchedEffect(Unit) {
        playAt(initialIndex)
    }

    // Handle hardware Back button
    BackHandler {
        if (isFullscreen) {
            setFullscreen(false)
        } else {
            stopRecording()
            onBack()
        }
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                if (audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
                    try {
                        loudnessEnhancer?.release()
                        loudnessEnhancer = LoudnessEnhancer(audioSessionId)
                        applyVolume(volumePercent)
                    } catch (_: Exception) {}
                }
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            stopRecording()
            recordingJob?.cancel()
            setFullscreen(false)
            exoPlayer.removeListener(listener)
            try { loudnessEnhancer?.release() } catch (_: Exception) {}
            exoPlayer.release()
        }
    }

    val currentChannel = channels.getOrNull(currentIndex)
    val isCurrentFav = currentChannel?.url?.let { favoriteUrls.contains(it) } == true
    val filteredChannels = remember(channels, searchQuery) {
        if (searchQuery.isBlank()) channels
        else channels.filter { it.name.contains(searchQuery, ignoreCase = true) || it.group.contains(searchQuery, ignoreCase = true) }
    }

    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // Compact Top Bar (Hidden in Fullscreen)
        if (!isFullscreen) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { stopRecording(); onBack() }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.ArrowBack, contentDescription = "Back", modifier = Modifier.size(20.dp))
                }
                Text(
                    text = "$title (${channels.size})",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(start = 4.dp)
                )
                IconButton(onClick = onToggleTheme, modifier = Modifier.size(34.dp)) {
                    Icon(
                        if (isDarkMode) Icons.Default.LightMode else Icons.Default.DarkMode,
                        contentDescription = "Theme",
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        // Video Player Box with Swipe Gestures (Left = Brightness, Right = Volume 0-200%)
        Box(
            modifier = if (isFullscreen) {
                Modifier.fillMaxSize().background(Color.Black)
            } else {
                Modifier.fillMaxWidth().height(195.dp).background(Color.Black)
            }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { showOverlayControls = !showOverlayControls },
                        onDoubleTap = { setFullscreen(!isFullscreen) }
                    )
                }
                .pointerInput(Unit) {
                    detectVerticalDragGestures { change, dragAmount ->
                        change.consume()
                        val isLeftSide = change.position.x < size.width / 2f
                        if (isLeftSide) {
                            val delta = -dragAmount / size.height
                            applyBrightness(brightnessLevel + delta)
                            showHud("Brightness: ${(brightnessLevel * 100).toInt()}%")
                        } else {
                            val delta = (-dragAmount / size.height) * 200f
                            applyVolume(volumePercent + delta)
                            showHud("Volume: ${volumePercent.toInt()}%")
                        }
                    }
                }
        ) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        player = exoPlayer
                        useController = false
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            // Top Channel + EPG Overlay
            if (showOverlayControls && currentChannel != null) {
                val epgNow = epgMap[currentChannel.tvgId] ?: epgMap[currentChannel.name]
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(currentChannel.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1)
                        if (!epgNow.isNullOrBlank()) {
                            Text("EPG: $epgNow", color = Color(0xFF38BDF8), fontSize = 10.sp, maxLines = 1)
                        }
                    }
                    if (isRecording) {
                        val mm = recordingSeconds / 60
                        val ss = recordingSeconds % 60
                        Text(
                            text = String.format(Locale.US, "● REC %02d:%02d", mm, ss),
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .background(Color(0xFFDC2626), RoundedCornerShape(4.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            // Gesture HUD (Brightness / Volume indicator)
            gestureHudText?.let { hud ->
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .background(Color.Black.copy(alpha = 0.75f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Text(hud, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
            }

            // Fullscreen Overlay Controls Bar
            if (isFullscreen && showOverlayControls) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.65f))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { if (currentIndex > 0) playAt(currentIndex - 1) }) {
                        Icon(Icons.Default.SkipPrevious, contentDescription = "Prev", tint = Color.White)
                    }
                    IconButton(onClick = { if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play() }) {
                        Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = "Play", tint = Color.White)
                    }
                    IconButton(onClick = { if (currentIndex < channels.lastIndex) playAt(currentIndex + 1) }) {
                        Icon(Icons.Default.SkipNext, contentDescription = "Next", tint = Color.White)
                    }
                    IconButton(onClick = { toggleRecording() }) {
                        Icon(
                            if (isRecording) Icons.Default.StopCircle else Icons.Default.FiberManualRecord,
                            contentDescription = "Rec",
                            tint = if (isRecording) Color.Red else Color.White
                        )
                    }
                    IconButton(onClick = { showAudioDialog = true }) {
                        Icon(Icons.Default.Audiotrack, contentDescription = "Audio", tint = Color.White)
                    }
                    IconButton(onClick = { showQualityDialog = true }) {
                        Icon(Icons.Default.HighQuality, contentDescription = "Quality", tint = Color.White)
                    }
                    IconButton(onClick = { setFullscreen(false) }) {
                        Icon(Icons.Default.FullscreenExit, contentDescription = "Exit Fullscreen", tint = Color.White)
                    }
                }
            }
        }

        // Portrait Controls + Compact Channel List (At least 6-8 channels visible)
        if (!isFullscreen) {
            // Single Compact Controls Row
            Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().height(38.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { if (currentIndex > 0) playAt(currentIndex - 1) }, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.SkipPrevious, contentDescription = "Prev", modifier = Modifier.size(22.dp))
                        }
                        FilledIconButton(
                            onClick = { if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play() },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = "Play", modifier = Modifier.size(20.dp))
                        }
                        IconButton(onClick = { if (currentIndex < channels.lastIndex) playAt(currentIndex + 1) }, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.SkipNext, contentDescription = "Next", modifier = Modifier.size(22.dp))
                        }
                        IconButton(onClick = { toggleRecording() }, modifier = Modifier.size(34.dp)) {
                            Icon(
                                if (isRecording) Icons.Default.StopCircle else Icons.Default.FiberManualRecord,
                                contentDescription = "Record",
                                tint = if (isRecording) Color.Red else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        IconButton(onClick = { showAudioDialog = true }, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.Audiotrack, contentDescription = "Audio", modifier = Modifier.size(20.dp))
                        }
                        IconButton(onClick = { showQualityDialog = true }, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.HighQuality, contentDescription = "Quality", modifier = Modifier.size(20.dp))
                        }
                        IconButton(
                            onClick = { currentChannel?.url?.let { onToggleFavorite(it) } },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                if (isCurrentFav) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                contentDescription = "Fav",
                                tint = if (isCurrentFav) Color(0xFFEF4444) else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        IconButton(onClick = { setFullscreen(true) }, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.Fullscreen, contentDescription = "Fullscreen", modifier = Modifier.size(22.dp))
                        }
                    }

                    // Slim Volume 0-200% Bar
                    Row(
                        modifier = Modifier.fillMaxWidth().height(26.dp).padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.VolumeUp,
                            contentDescription = "Vol",
                            modifier = Modifier.size(16.dp),
                            tint = if (volumePercent > 100f) Color(0xFFF59E0B) else MaterialTheme.colorScheme.primary
                        )
                        Slider(
                            value = volumePercent,
                            onValueChange = { applyVolume(it) },
                            valueRange = 0f..200f,
                            modifier = Modifier.weight(1f).padding(horizontal = 6.dp)
                        )
                        Text(
                            text = "${volumePercent.toInt()}%",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (volumePercent > 100f) Color(0xFFF59E0B) else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            // Compact Search Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(6.dp))
                androidx.compose.foundation.text.BasicTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    singleLine = true,
                    textStyle = LocalTextStyle.current.copy(color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp),
                    modifier = Modifier.weight(1f).padding(vertical = 4.dp),
                    decorationBox = { innerTextField ->
                        if (searchQuery.isEmpty()) {
                            Text("Channel search karein...", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                        }
                        innerTextField()
                    }
                )
                if (searchQuery.isNotEmpty()) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "Clear",
                        modifier = Modifier.size(16.dp).clickable { searchQuery = "" }
                    )
                }
            }

            // Compact Channel List (Easily shows 6-8+ channels)
            LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
                itemsIndexed(filteredChannels) { _, channel ->
                    val actualIndex = channels.indexOf(channel)
                    val isSelected = actualIndex == currentIndex
                    val isFav = favoriteUrls.contains(channel.url)
                    val epgNow = epgMap[channel.tvgId] ?: epgMap[channel.name]

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                                else Color.Transparent
                            )
                            .clickable { playAt(actualIndex) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${actualIndex + 1}",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.width(26.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = channel.name,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (!epgNow.isNullOrBlank()) {
                                Text(epgNow, fontSize = 10.sp, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        IconButton(onClick = { onToggleFavorite(channel.url) }, modifier = Modifier.size(30.dp)) {
                            Icon(
                                if (isFav) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                contentDescription = "Fav",
                                tint = if (isFav) Color(0xFFEF4444) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    HorizontalDivider(thickness = 0.4.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))
                }
            }
        }
    }

    // Audio Dialog
    if (showAudioDialog) {
        val audioTracks = getTrackOptions(exoPlayer.currentTracks, C.TRACK_TYPE_AUDIO)
        AlertDialog(
            onDismissRequest = { showAudioDialog = false },
            title = { Text("Audio Language") },
            text = {
                if (audioTracks.isEmpty()) Text("Alag audio tracks available nahi hain.")
                else Column {
                    audioTracks.forEach { opt ->
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable {
                                val group = exoPlayer.currentTracks.groups[opt.groupIndex]
                                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                    .buildUpon()
                                    .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, opt.trackIndex))
                                    .build()
                                showAudioDialog = false
                            }.padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = opt.isSelected, onClick = null)
                            Spacer(Modifier.width(8.dp))
                            Text(opt.label)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showAudioDialog = false }) { Text("Close") } }
        )
    }

    // Quality Dialog
    if (showQualityDialog) {
        val videoTracks = getTrackOptions(exoPlayer.currentTracks, C.TRACK_TYPE_VIDEO)
        AlertDialog(
            onDismissRequest = { showQualityDialog = false },
            title = { Text("Video Quality") },
            text = {
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable {
                            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                .buildUpon()
                                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                                .build()
                            showQualityDialog = false
                        }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = videoTracks.none { it.isSelected }, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Auto (Recommended)")
                    }
                    videoTracks.forEach { opt ->
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable {
                                val group = exoPlayer.currentTracks.groups[opt.groupIndex]
                                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                    .buildUpon()
                                    .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, opt.trackIndex))
                                    .build()
                                showQualityDialog = false
                            }.padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = opt.isSelected, onClick = null)
                            Spacer(Modifier.width(8.dp))
                            Text(opt.label)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showQualityDialog = false }) { Text("Close") } }
        )
    }
}

// =========================================================================
// DIALOGS & HELPER FUNCTIONS
// =========================================================================

@Composable
fun AddPlaylistDialog(onDismiss: () -> Unit, onSave: (SavedPlaylist) -> Unit) {
    val context = LocalContext.current
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var epgUrl by remember { mutableStateOf("") }
    var localContent by remember { mutableStateOf("") }
    var pickedFileName by remember { mutableStateOf("") }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let {
            try {
                localContent = context.contentResolver.openInputStream(it)?.bufferedReader()?.use { r -> r.readText() } ?: ""
                pickedFileName = "M3U File select ho gayi (${localContent.length} chars)"
            } catch (_: Exception) {
                pickedFileName = "File read karne me error aaya"
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Nayi Playlist Add Karein") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Playlist ka Naam") })
                OutlinedTextField(value = url, onValueChange = { url = it }, label = { Text("M3U URL (ya niche file chunein)") })
                Button(onClick = { filePicker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Phone se .M3U File Chunein")
                }
                if (pickedFileName.isNotBlank()) {
                    Text(pickedFileName, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                }
                OutlinedTextField(value = epgUrl, onValueChange = { epgUrl = it }, label = { Text("EPG XMLTV URL (Optional)") })
            }
        },
        confirmButton = {
            Button(onClick = {
                if (name.isNotBlank() && (url.isNotBlank() || localContent.isNotBlank())) {
                    onSave(SavedPlaylist(name = name.trim(), url = url.trim(), localContent = localContent, epgUrl = epgUrl.trim()))
                }
            }) { Text("Save Karein") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

fun exportM3uToDownloads(context: Context, baseName: String, channels: List<Channel>): String {
    if (channels.isEmpty()) return "Export karne ke liye koi channel nahi hai"
    val safeName = baseName.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(40).ifBlank { "playlist" }
    val fileName = "${safeName}_${System.currentTimeMillis() / 1000}.m3u"

    val sb = StringBuilder("#EXTM3U\n")
    channels.forEach { ch ->
        sb.append("#EXTINF:-1 tvg-id=\"${ch.tvgId}\" group-title=\"${ch.group}\",${ch.name}\n")
        sb.append("${ch.url}\n")
    }
    val contentBytes = sb.toString().toByteArray(Charsets.UTF_8)

    return try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "audio/x-mpegurl")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/MyIPTV")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                context.contentResolver.openOutputStream(uri)?.use { it.write(contentBytes) }
                "Downloads/MyIPTV/$fileName me save ho gaya!"
            } else {
                "File save karne me error aaya"
            }
        } else {
            val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
            val file = File(dir, fileName)
            file.writeBytes(contentBytes)
            "Saved: ${file.absolutePath}"
        }
    } catch (e: Exception) {
        "Export Error: ${e.message}"
    }
}

fun loadRecordingFiles(context: Context): List<File> {
    val dir = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: return emptyList()
    return dir.listFiles()?.filter { it.isFile && it.name.endsWith(".ts") }
        ?.sortedByDescending { it.lastModified() } ?: emptyList()
}

fun copyRecordingToDownloads(context: Context, sourceFile: File) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
    try {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, sourceFile.name)
            put(MediaStore.Downloads.MIME_TYPE, "video/mp2t")
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/MyIPTV_Recordings")
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return
        context.contentResolver.openOutputStream(uri)?.use { out ->
            sourceFile.inputStream().use { inp -> inp.copyTo(out) }
        }
    } catch (_: Exception) {}
}

fun recordLiveStream(context: Context, channelName: String, streamUrl: String, isRecording: AtomicBoolean): File? {
    val dir = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir
    val safeName = channelName.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(25).ifBlank { "REC" }
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    val outFile = File(dir, "${safeName}_$stamp.ts")

    return try {
        if (streamUrl.contains(".m3u8", ignoreCase = true)) {
            var mediaPlaylistUrl = streamUrl
            val firstText = fetchTextFromUrl(streamUrl)
            if (firstText.contains("#EXT-X-STREAM-INF")) {
                val variantLine = firstText.lines().firstOrNull { it.isNotBlank() && !it.startsWith("#") }
                if (!variantLine.isNullOrBlank()) {
                    mediaPlaylistUrl = URI(streamUrl).resolve(variantLine.trim()).toString()
                }
            }
            val downloadedSegments = LinkedHashSet<String>()
            FileOutputStream(outFile).use { fos ->
                while (isRecording.get()) {
                    val playlistText = fetchTextFromUrl(mediaPlaylistUrl)
                    val segLines = playlistText.lines().filter { it.isNotBlank() && !it.startsWith("#") }
                    for (seg in segLines) {
                        if (!isRecording.get()) break
                        val segUrl = try { URI(mediaPlaylistUrl).resolve(seg.trim()).toString() } catch (_: Exception) { seg.trim() }
                        if (downloadedSegments.add(segUrl)) {
                            try {
                                val conn = URL(segUrl).openConnection() as HttpURLConnection
                                conn.connectTimeout = 8000
                                conn.readTimeout = 10000
                                conn.inputStream.use { inp -> inp.copyTo(fos) }
                            } catch (_: Exception) {}
                        }
                    }
                    Thread.sleep(2000)
                }
            }
        } else {
            val conn = URL(streamUrl).openConnection() as HttpURLConnection
            conn.connectTimeout = 10000
            conn.readTimeout = 15000
            FileOutputStream(outFile).use { fos ->
                conn.inputStream.use { inp ->
                    val buffer = ByteArray(8192)
                    while (isRecording.get()) {
                        val read = inp.read(buffer)
                        if (read == -1) break
                        fos.write(buffer, 0, read)
                    }
                }
            }
        }
        outFile
    } catch (_: Exception) {
        if (outFile.exists() && outFile.length() == 0L) outFile.delete()
        null
    }
}

fun getTrackOptions(tracks: Tracks, trackType: Int): List<TrackOption> {
    val options = mutableListOf<TrackOption>()
    tracks.groups.forEachIndexed { gIndex, group ->
        if (group.type == trackType) {
            for (tIndex in 0 until group.length) {
                val format = group.getTrackFormat(tIndex)
                val label = if (trackType == C.TRACK_TYPE_VIDEO) {
                    "${format.height}p (${format.bitrate / 1000} kbps)"
                } else {
                    format.language?.uppercase() ?: format.label ?: "Audio Track ${options.size + 1}"
                }
                options.add(TrackOption(label, gIndex, tIndex, group.isTrackSelected(tIndex)))
            }
        }
    }
    return options
}

fun fetchTextFromUrl(urlStr: String): String {
    if (urlStr.isBlank()) return ""
    return try {
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        conn.connectTimeout = 10000
        conn.readTimeout = 15000
        conn.inputStream.bufferedReader().use { it.readText() }
    } catch (_: Exception) {
        ""
    }
}

fun parseM3u(content: String): List<Channel> {
    val list = mutableListOf<Channel>()
    val lines = content.lines()
    var currentName = "Unknown Channel"
    var currentGroup = "General"
    var currentTvgId = ""

    for (rawLine in lines) {
        val line = rawLine.trim()
        if (line.startsWith("#EXTINF")) {
            currentTvgId = Regex("""tvg-id="([^"]*)"""").find(line)?.groupValues?.get(1) ?: ""
            currentGroup = Regex("""group-title="([^"]*)"""").find(line)?.groupValues?.get(1) ?: "General"
            currentName = line.substringAfterLast(",", "Unknown Channel").trim()
        } else if (line.isNotEmpty() && !line.startsWith("#")) {
            list.add(Channel(name = currentName, url = line, group = currentGroup, tvgId = currentTvgId))
        }
    }
    return list
}

fun parseCurrentEpg(xmlContent: String): Map<String, String> {
    if (xmlContent.isBlank()) return emptyMap()
    val result = mutableMapOf<String, String>()
    val now = System.currentTimeMillis()
    val fmt = SimpleDateFormat("yyyyMMddHHmmss", Locale.US)

    try {
        val factory = XmlPullParserFactory.newInstance()
        val parser = factory.newPullParser()
        parser.setInput(StringReader(xmlContent))
        var event = parser.eventType
        var chId = ""
        var startMs = 0L
        var stopMs = 0L

        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "programme" -> {
                        chId = parser.getAttributeValue(null, "channel") ?: ""
                        val sStr = parser.getAttributeValue(null, "start")?.take(14) ?: ""
                        val eStr = parser.getAttributeValue(null, "stop")?.take(14) ?: ""
                        startMs = try { fmt.parse(sStr)?.time ?: 0L } catch (_: Exception) { 0L }
                        stopMs = try { fmt.parse(eStr)?.time ?: 0L } catch (_: Exception) { 0L }
                    }
                    "title" -> {
                        if (chId.isNotBlank() && now in startMs..stopMs) {
                            result[chId] = parser.nextText()
                        }
                    }
                }
            }
            event = parser.next()
        }
    } catch (_: Exception) {}
    return result
}

fun savePlaylists(prefs: android.content.SharedPreferences, list: List<SavedPlaylist>) {
    val arr = JSONArray()
    list.forEach {
        val obj = JSONObject()
        obj.put("id", it.id)
        obj.put("name", it.name)
        obj.put("url", it.url)
        obj.put("localContent", it.localContent)
        obj.put("epgUrl", it.epgUrl)
        arr.put(obj)
    }
    prefs.edit().putString("saved_playlists", arr.toString()).apply()
}

fun loadPlaylists(prefs: android.content.SharedPreferences): List<SavedPlaylist> {
    val raw = prefs.getString("saved_playlists", null) ?: return emptyList()
    val list = mutableListOf<SavedPlaylist>()
    try {
        val arr = JSONArray(raw)
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            list.add(
                SavedPlaylist(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    url = o.optString("url"),
                    localContent = o.optString("localContent"),
                    epgUrl = o.optString("epgUrl")
                )
            )
        }
    } catch (_: Exception) {}
    return list
}

fun saveFavorites(prefs: android.content.SharedPreferences, urls: Set<String>) {
    prefs.edit().putStringSet("fav_urls", urls).apply()
}

fun loadFavorites(prefs: android.content.SharedPreferences): Set<String> {
    return prefs.getStringSet("fav_urls", emptySet())?.toSet() ?: emptySet()
}
