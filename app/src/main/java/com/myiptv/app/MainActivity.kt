package com.myiptv.app

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*

// --- Data Models ---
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

data class EpgProgram(
    val channelId: String,
    val title: String,
    val startMs: Long,
    val stopMs: Long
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
                    IptvMainScreen(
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

@OptIn(UnstableApi::class)
@Composable
fun IptvMainScreen(isDarkMode: Boolean, onToggleTheme: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("iptv_prefs", Context.MODE_PRIVATE) }
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    // Saved Playlists State
    var playlists by remember { mutableStateOf(loadPlaylists(prefs)) }
    var activePlaylist by remember { mutableStateOf<SavedPlaylist?>(playlists.firstOrNull()) }
    var channels by remember { mutableStateOf(emptyList<Channel>()) }
    var epgMap by remember { mutableStateOf(emptyMap<String, String>()) }
    var searchQuery by remember { mutableStateOf("") }
    var statusMessage by remember { mutableStateOf("Playlist add karein ya select karein") }

    // Player State
    var currentChannelIndex by remember { mutableIntStateOf(-1) }
    var isPlaying by remember { mutableStateOf(false) }
    var volumePercent by remember { mutableFloatStateOf(100f) }

    // Dialog States
    var showAddDialog by remember { mutableStateOf(false) }
    var showPlaylistsDialog by remember { mutableStateOf(false) }
    var showAudioDialog by remember { mutableStateOf(false) }
    var showQualityDialog by remember { mutableStateOf(false) }

    // ExoPlayer & LoudnessEnhancer (200% Volume Boost)
    val exoPlayer = remember { ExoPlayer.Builder(context).build() }
    var loudnessEnhancer by remember { mutableStateOf<LoudnessEnhancer?>(null) }

    fun applyVolume(percent: Float) {
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (percent <= 100f) {
            val targetVol = ((percent / 100f) * maxVol).toInt().coerceIn(0, maxVol)
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
            try {
                loudnessEnhancer?.setTargetGain(0)
                loudnessEnhancer?.enabled = false
            } catch (_: Exception) {}
        } else {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, maxVol, 0)
            val boostMb = ((percent - 100f) * 15f).toInt() // Up to +1500 mB boost
            try {
                if (loudnessEnhancer == null && exoPlayer.audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
                    loudnessEnhancer = LoudnessEnhancer(exoPlayer.audioSessionId)
                }
                loudnessEnhancer?.setTargetGain(boostMb)
                loudnessEnhancer?.enabled = true
            } catch (_: Exception) {}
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
            exoPlayer.removeListener(listener)
            try { loudnessEnhancer?.release() } catch (_: Exception) {}
            exoPlayer.release()
        }
    }

    // Load active playlist & EPG
    LaunchedEffect(activePlaylist) {
        val pl = activePlaylist ?: return@LaunchedEffect
        statusMessage = "Channels load ho rahe hain..."
        channels = withContext(Dispatchers.IO) {
            val rawM3u = if (pl.localContent.isNotBlank()) pl.localContent else fetchTextFromUrl(pl.url)
            parseM3u(rawM3u)
        }
        statusMessage = if (channels.isEmpty()) "Koi channel nahi mila" else "${channels.size} channels loaded"

        if (pl.epgUrl.isNotBlank()) {
            epgMap = withContext(Dispatchers.IO) {
                val xml = fetchTextFromUrl(pl.epgUrl)
                parseCurrentEpg(xml)
            }
        }
    }

    fun playChannelAt(index: Int) {
        if (index in channels.indices) {
            currentChannelIndex = index
            val ch = channels[index]
            exoPlayer.setMediaItem(MediaItem.fromUri(ch.url))
            exoPlayer.prepare()
            exoPlayer.playWhenReady = true
        }
    }

    val filteredChannels = remember(channels, searchQuery) {
        if (searchQuery.isBlank()) channels
        else channels.filter { it.name.contains(searchQuery, ignoreCase = true) || it.group.contains(searchQuery, ignoreCase = true) }
    }

    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // --- Top App Bar ---
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Tv, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text(
                text = activePlaylist?.name ?: "My IPTV Pro",
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            IconButton(onClick = { showPlaylistsDialog = true }) {
                Icon(Icons.Default.PlaylistPlay, contentDescription = "Saved Playlists")
            }
            IconButton(onClick = { showAddDialog = true }) {
                Icon(Icons.Default.Add, contentDescription = "Add Playlist")
            }
            IconButton(onClick = onToggleTheme) {
                Icon(
                    if (isDarkMode) Icons.Default.LightMode else Icons.Default.DarkMode,
                    contentDescription = "Theme"
                )
            }
        }

        // --- Video Player Area ---
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(230.dp)
                .background(Color.Black)
        ) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        player = exoPlayer
                        useController = false // Custom modern controls niche hain
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            // Current Channel Title Overlay
            if (currentChannelIndex in channels.indices) {
                val currentCh = channels[currentChannelIndex]
                val nowPlayingEpg = epgMap[currentCh.tvgId] ?: epgMap[currentCh.name]
                Column(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(currentCh.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    if (!nowPlayingEpg.isNullOrBlank()) {
                        Text("EPG: $nowPlayingEpg", color = Color(0xFF38BDF8), fontSize = 11.sp, maxLines = 1)
                    }
                }
            }
        }

        // --- Custom Player Controls (Prev, Play/Pause, Next, Audio, Quality) ---
        Surface(tonalElevation = 4.dp, modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = {
                        if (currentChannelIndex > 0) playChannelAt(currentChannelIndex - 1)
                    }) {
                        Icon(Icons.Default.SkipPrevious, contentDescription = "Prev Channel")
                    }

                    FilledIconButton(onClick = {
                        if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
                    }) {
                        Icon(
                            if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = "Play/Pause"
                        )
                    }

                    IconButton(onClick = {
                        if (currentChannelIndex < channels.lastIndex) playChannelAt(currentChannelIndex + 1)
                    }) {
                        Icon(Icons.Default.SkipNext, contentDescription = "Next Channel")
                    }

                    TextButton(onClick = { showAudioDialog = true }) {
                        Icon(Icons.Default.Audiotrack, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Audio", fontSize = 12.sp)
                    }

                    TextButton(onClick = { showQualityDialog = true }) {
                        Icon(Icons.Default.HighQuality, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Quality", fontSize = 12.sp)
                    }
                }

                // --- Volume Bar up to 200% ---
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.VolumeUp,
                        contentDescription = "Volume",
                        tint = if (volumePercent > 100f) Color(0xFFF59E0B) else MaterialTheme.colorScheme.primary
                    )
                    Slider(
                        value = volumePercent,
                        onValueChange = {
                            volumePercent = it
                            applyVolume(it)
                        },
                        valueRange = 0f..200f,
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                    )
                    Text(
                        text = "${volumePercent.toInt()}%",
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        color = if (volumePercent > 100f) Color(0xFFF59E0B) else MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }

        // --- Channel Search Bar ---
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("Channel search karein... ($statusMessage)", fontSize = 13.sp) },
            singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            shape = RoundedCornerShape(12.dp)
        )

        // --- Channel List ---
        LazyColumn(modifier = Modifier.weight(1f).fillMaxWidth()) {
            itemsIndexed(filteredChannels) { _, channel ->
                val actualIndex = channels.indexOf(channel)
                val isSelected = actualIndex == currentChannelIndex
                val epgNow = epgMap[channel.tvgId] ?: epgMap[channel.name]

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                        .clickable { playChannelAt(actualIndex) },
                    colors = CardDefaults.cardColors(
                        containerColor = if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)
                        else MaterialTheme.colorScheme.surface
                    )
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(channel.name, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(channel.group, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                            if (!epgNow.isNullOrBlank()) {
                                Text(" • $epgNow", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }

    // --- Dialog 1: Add New Playlist (URL or Local M3U File + EPG URL) ---
    if (showAddDialog) {
        AddPlaylistDialog(
            onDismiss = { showAddDialog = false },
            onSave = { newPl ->
                val updated = playlists + newPl
                playlists = updated
                savePlaylists(prefs, updated)
                activePlaylist = newPl
                showAddDialog = false
            }
        )
    }

    // --- Dialog 2: Saved Playlists Manager ---
    if (showPlaylistsDialog) {
        AlertDialog(
            onDismissRequest = { showPlaylistsDialog = false },
            title = { Text("Saved Playlists") },
            text = {
                if (playlists.isEmpty()) {
                    Text("Abhi koi playlist save nahi hai.")
                } else {
                    LazyColumn {
                        itemsIndexed(playlists) { _, pl ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        activePlaylist = pl
                                        showPlaylistsDialog = false
                                    }
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(pl.name, modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium)
                                IconButton(onClick = {
                                    val updated = playlists.filterNot { it.id == pl.id }
                                    playlists = updated
                                    savePlaylists(prefs, updated)
                                    if (activePlaylist?.id == pl.id) activePlaylist = updated.firstOrNull()
                                }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete", tint = Color.Red)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPlaylistsDialog = false }) { Text("Band karein") }
            }
        )
    }

    // --- Dialog 3: Multi-Audio Selector ---
    if (showAudioDialog) {
        val audioTracks = getTrackOptions(exoPlayer.currentTracks, C.TRACK_TYPE_AUDIO)
        AlertDialog(
            onDismissRequest = { showAudioDialog = false },
            title = { Text("Audio Language Chunein") },
            text = {
                if (audioTracks.isEmpty()) {
                    Text("Is channel me alag audio tracks nahi hain.")
                } else {
                    Column {
                        audioTracks.forEach { opt ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val group = exoPlayer.currentTracks.groups[opt.groupIndex]
                                        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                            .buildUpon()
                                            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, opt.trackIndex))
                                            .build()
                                        showAudioDialog = false
                                    }
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(selected = opt.isSelected, onClick = null)
                                Spacer(Modifier.width(8.dp))
                                Text(opt.label)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showAudioDialog = false }) { Text("Close") } }
        )
    }

    // --- Dialog 4: Video Quality Selector ---
    if (showQualityDialog) {
        val videoTracks = getTrackOptions(exoPlayer.currentTracks, C.TRACK_TYPE_VIDEO)
        AlertDialog(
            onDismissRequest = { showQualityDialog = false },
            title = { Text("Video Quality Chunein") },
            text = {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                    .buildUpon()
                                    .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                                    .build()
                                showQualityDialog = false
                            }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = videoTracks.none { it.isSelected }, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Auto (Recommended)")
                    }

                    videoTracks.forEach { opt ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    val group = exoPlayer.currentTracks.groups[opt.groupIndex]
                                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                        .buildUpon()
                                        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, opt.trackIndex))
                                        .build()
                                    showQualityDialog = false
                                }
                                .padding(vertical = 10.dp),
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
                Button(
                    onClick = { filePicker.launch(arrayOf("*/*")) },
                    modifier = Modifier.fillMaxWidth()
                ) {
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
            Button(
                onClick = {
                    if (name.isNotBlank() && (url.isNotBlank() || localContent.isNotBlank())) {
                        onSave(SavedPlaylist(name = name.trim(), url = url.trim(), localContent = localContent, epgUrl = epgUrl.trim()))
                    }
                }
            ) { Text("Save Karein") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

// --- Helper Functions ---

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
