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
import android.provider.OpenableColumns
import android.view.WindowManager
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import coil.request.ImageRequest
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
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.atomic.AtomicBoolean

private const val DEFAULT_BROWSER_UA =
    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

// --- Data Models ---
enum class AppScreen { HOME, PLAYER }

data class SavedPlaylist(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val url: String = "",
    val localFilePath: String = "",
    val localContent: String = "",
    val epgUrl: String = ""
)

data class Channel(
    val name: String,
    val url: String,
    val group: String = "General",
    val tvgId: String = "",
    val logoUrl: String = "",
    val userAgent: String = "",
    val referer: String = ""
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

    // Home screen state preserved across back navigation
    var selectedChip by remember { mutableStateOf("ALL") }
    var homeSearchQuery by remember { mutableStateOf("") }
    val homeListState = rememberLazyListState()

    // Permanent Global Favorites
    var favoriteChannels by remember { mutableStateOf(loadFavoriteChannels(prefs)) }
    val favoriteUrls = remember(favoriteChannels) { favoriteChannels.map { it.url }.toSet() }

    var statusMessage by remember { mutableStateOf("Playlist add karein") }

    // Player launch state
    var playerChannelList by remember { mutableStateOf(emptyList<Channel>()) }
    var playerTitle by remember { mutableStateOf("All Channels") }
    var initialChannelIndex by remember { mutableIntStateOf(0) }

    // Load active playlist & EPG (Only when playlist changes)
    LaunchedEffect(activePlaylist?.id) {
        if (selectedChip != "FAVORITES") {
            selectedChip = "ALL"
        }
        homeSearchQuery = ""
        if (homeListState.layoutInfo.totalItemsCount > 0) {
            homeListState.scrollToItem(0)
        }

        val pl = activePlaylist ?: run {
            allChannels = emptyList()
            statusMessage = "Koi playlist select nahi hai"
            return@LaunchedEffect
        }
        statusMessage = "Loading..."

        val loadResult = withContext(Dispatchers.IO) {
            try {
                when {
                    pl.localFilePath.isNotBlank() -> {
                        val file = File(pl.localFilePath)
                        if (file.exists()) {
                            Pair(file.readText(Charsets.UTF_8), null)
                        } else {
                            Pair("", "Local M3U file nahi mili")
                        }
                    }
                    pl.localContent.isNotBlank() -> {
                        Pair(pl.localContent, null)
                    }
                    pl.url.isNotBlank() -> {
                        fetchTextWithStatus(pl.url)
                    }
                    else -> Pair("", "URL ya file khali hai")
                }
            } catch (e: Exception) {
                Pair("", "Read error: ${e.message}")
            }
        }

        val rawM3u = loadResult.first
        val err = loadResult.second

        if (rawM3u.isBlank()) {
            allChannels = emptyList()
            statusMessage = err ?: "Playlist load nahi hui"
            Toast.makeText(context, statusMessage, Toast.LENGTH_LONG).show()
        } else {
            val parsed = withContext(Dispatchers.IO) { parseM3u(rawM3u) }
            allChannels = parsed
            statusMessage = if (parsed.isEmpty()) "0 channels (M3U format galat hai)" else "${parsed.size} channels"
        }

        if (pl.epgUrl.isNotBlank()) {
            epgMap = withContext(Dispatchers.IO) {
                val xmlRes = fetchTextWithStatus(pl.epgUrl)
                parseCurrentEpg(xmlRes.first)
            }
        } else {
            epgMap = emptyMap()
        }
    }

    fun toggleFavorite(channel: Channel) {
        val exists = favoriteChannels.any { it.url == channel.url }
        val updated = if (exists) {
            favoriteChannels.filterNot { it.url == channel.url }
        } else {
            favoriteChannels + channel
        }
        favoriteChannels = updated
        saveFavoriteChannels(prefs, updated)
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
            favoriteChannels = favoriteChannels,
            favoriteUrls = favoriteUrls,
            epgMap = epgMap,
            statusMessage = statusMessage,
            selectedChip = selectedChip,
            onSelectChip = { selectedChip = it },
            searchQuery = homeSearchQuery,
            onSearchQueryChange = { homeSearchQuery = it },
            listState = homeListState,
            onSelectPlaylist = { activePlaylist = it },
            onAddPlaylist = { newPl ->
                val updated = playlists + newPl
                playlists = updated
                savePlaylists(prefs, updated)
                activePlaylist = newPl
                Toast.makeText(context, "${newPl.name} add ho gayi!", Toast.LENGTH_SHORT).show()
            },
            onDeletePlaylist = { pl ->
                if (pl.localFilePath.isNotBlank()) {
                    try { File(pl.localFilePath).delete() } catch (_: Exception) {}
                }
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
// REUSABLE CHANNEL LOGO BOX
// =========================================================================
@Composable
fun ChannelLogo(logoUrl: String, channelName: String) {
    val context = LocalContext.current
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Default.LiveTv,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
            modifier = Modifier.size(18.dp)
        )

        if (logoUrl.isNotBlank()) {
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(logoUrl)
                    .crossfade(true)
                    .build(),
                contentDescription = channelName,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(2.dp)
            )
        }
    }
}

// =========================================================================
// SCREEN 1: HOME MANAGER (All + Categories Popup Button | Favorites)
// =========================================================================
@Composable
fun HomeManagerScreen(
    isDarkMode: Boolean,
    onToggleTheme: () -> Unit,
    playlists: List<SavedPlaylist>,
    activePlaylist: SavedPlaylist?,
    allChannels: List<Channel>,
    favoriteChannels: List<Channel>,
    favoriteUrls: Set<String>,
    epgMap: Map<String, String>,
    statusMessage: String,
    selectedChip: String,
    onSelectChip: (String) -> Unit,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    listState: LazyListState,
    onSelectPlaylist: (SavedPlaylist) -> Unit,
    onAddPlaylist: (SavedPlaylist) -> Unit,
    onDeletePlaylist: (SavedPlaylist) -> Unit,
    onToggleFavorite: (Channel) -> Unit,
    onOpenPlayer: (List<Channel>, String, Int) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showAddDialog by remember { mutableStateOf(false) }
    var showCategoryDialog by remember { mutableStateOf(false) }

    val categoryCounts = remember(allChannels) {
        allChannels.groupBy { it.group.ifBlank { "General" } }
            .map { (name, list) -> name to list.size }
            .sortedBy { it.first }
    }

    val chipChannels = remember(allChannels, favoriteChannels, selectedChip) {
        when (selectedChip) {
            "ALL" -> allChannels
            "FAVORITES" -> favoriteChannels
            else -> allChannels.filter { it.group.ifBlank { "General" } == selectedChip }
        }
    }

    val displayedChannels = remember(chipChannels, searchQuery) {
        if (searchQuery.isBlank()) chipChannels
        else chipChannels.filter {
            it.name.contains(searchQuery, ignoreCase = true) ||
                it.group.contains(searchQuery, ignoreCase = true)
        }
    }

    val currentChipTitle = when (selectedChip) {
        "ALL" -> activePlaylist?.name ?: "All Channels"
        "FAVORITES" -> "Favorites"
        else -> selectedChip
    }

    fun changeChip(newChip: String) {
        onSelectChip(newChip)
        if (listState.layoutInfo.totalItemsCount > 0) {
            scope.launch { listState.scrollToItem(0) }
        }
    }

    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // 1. Slim Top Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Tv, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
            Text("My IPTV Pro", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Spacer(Modifier.width(6.dp))
            Text(
                text = "($statusMessage)",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            IconButton(onClick = { showAddDialog = true }, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Default.AddCircle, contentDescription = "Add M3U", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
            }
            IconButton(onClick = onToggleTheme, modifier = Modifier.size(34.dp)) {
                Icon(
                    if (isDarkMode) Icons.Default.LightMode else Icons.Default.DarkMode,
                    contentDescription = "Theme",
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        // 2. Saved Playlists Strip
        if (playlists.isNotEmpty()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(playlists) { pl ->
                    val isSelected = pl.id == activePlaylist?.id
                    InputChip(
                        selected = isSelected,
                        onClick = { onSelectPlaylist(pl) },
                        modifier = Modifier.height(30.dp),
                        label = { Text(pl.name, fontSize = 12.sp, maxLines = 1) },
                        trailingIcon = {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Delete",
                                modifier = Modifier.size(14.dp).clickable { onDeletePlaylist(pl) }
                            )
                        }
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f), RoundedCornerShape(8.dp))
                    .clickable { showAddDialog = true }
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.PlaylistAdd, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("Shuru karne ke liye M3U Playlist add karein (+)", fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }

        // 3. Fixed Row: All (+ Categories Popup Button) | Favorites
        val isCategoryActive = selectedChip != "ALL" && selectedChip != "FAVORITES"
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = selectedChip != "FAVORITES",
                onClick = {
                    if (selectedChip == "ALL") {
                        showCategoryDialog = true
                    } else {
                        changeChip("ALL")
                    }
                },
                modifier = Modifier.weight(1f).height(34.dp),
                label = {
                    Text(
                        text = if (isCategoryActive) "$selectedChip (${chipChannels.size})"
                        else "All (${allChannels.size})",
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            )

            FilledTonalButton(
                onClick = { showCategoryDialog = true },
                modifier = Modifier.height(34.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                shape = RoundedCornerShape(8.dp)
            ) {
                Icon(Icons.Default.Category, contentDescription = "Categories", modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(2.dp))
                Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp))
            }

            FilterChip(
                selected = selectedChip == "FAVORITES",
                onClick = { changeChip("FAVORITES") },
                modifier = Modifier.height(34.dp),
                leadingIcon = {
                    Icon(
                        Icons.Default.Favorite,
                        contentDescription = null,
                        tint = if (selectedChip == "FAVORITES") Color(0xFFEF4444) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                        modifier = Modifier.size(14.dp)
                    )
                },
                label = { Text("Favorites (${favoriteChannels.size})", fontSize = 12.sp, maxLines = 1) }
            )
        }

        // 4. Compact Search Bar + Download Current Chip as M3U
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(34.dp)
                    .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(6.dp))
                BasicTextField(
                    value = searchQuery,
                    onValueChange = { onSearchQueryChange(it) },
                    singleLine = true,
                    textStyle = LocalTextStyle.current.copy(color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp),
                    modifier = Modifier.weight(1f),
                    decorationBox = { innerTextField ->
                        if (searchQuery.isEmpty()) {
                            Text(
                                "Search in $currentChipTitle (${displayedChannels.size})...",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        innerTextField()
                    }
                )
                if (searchQuery.isNotEmpty()) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "Clear",
                        modifier = Modifier.size(16.dp).clickable { onSearchQueryChange("") }
                    )
                }
            }

            FilledTonalButton(
                onClick = {
                    val msg = exportM3uToDownloads(context, currentChipTitle, displayedChannels)
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                },
                modifier = Modifier.height(34.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                shape = RoundedCornerShape(8.dp)
            ) {
                Icon(Icons.Default.Download, contentDescription = "Save M3U", modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("M3U", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }

        HorizontalDivider(thickness = 0.6.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f))

        // 5. Open Compact Channel List with Logos
        if (displayedChannels.isEmpty()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(
                    text = if (selectedChip == "FAVORITES") "Abhi koi Favorite channel nahi hai.\nChannel ke aage ❤️ dabakar add karein."
                    else statusMessage,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                    textAlign = TextAlign.Center
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth()
            ) {
                itemsIndexed(displayedChannels) { idx, channel ->
                    val isFav = favoriteUrls.contains(channel.url)
                    val epgNow = epgMap[channel.tvgId] ?: epgMap[channel.name]

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenPlayer(displayedChannels, currentChipTitle, idx) }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ChannelLogo(logoUrl = channel.logoUrl, channelName = channel.name)
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = channel.name,
                                fontWeight = FontWeight.Medium,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val subtitle = if (!epgNow.isNullOrBlank()) "${channel.group} • $epgNow" else channel.group
                            Text(
                                text = subtitle,
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(onClick = { onToggleFavorite(channel) }, modifier = Modifier.size(28.dp)) {
                            Icon(
                                if (isFav) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                contentDescription = "Fav",
                                tint = if (isFav) Color(0xFFEF4444) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    HorizontalDivider(thickness = 0.4.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                }
            }
        }
    }

    if (showAddDialog) {
        AddPlaylistDialog(
            defaultPlaylistNumber = playlists.size + 1,
            onDismiss = { showAddDialog = false },
            onSave = {
                onAddPlaylist(it)
                showAddDialog = false
            }
        )
    }

    if (showCategoryDialog) {
        CategoryPickerDialog(
            totalChannels = allChannels.size,
            categories = categoryCounts,
            selectedChip = selectedChip,
            onSelect = { chosen ->
                changeChip(chosen)
                showCategoryDialog = false
            },
            onDismiss = { showCategoryDialog = false }
        )
    }
}

// =========================================================================
// SCREEN 2: COMPACT PLAYER (Custom Headers + Error Overlay + Auto-Scroll + Wake-Lock)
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
    onToggleFavorite: (Channel) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val scope = rememberCoroutineScope()
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    var currentIndex by remember { mutableIntStateOf(initialIndex) }
    var isPlaying by remember { mutableStateOf(false) }
    var isBuffering by remember { mutableStateOf(false) }
    var playerError by remember { mutableStateOf<String?>(null) }
    var isFullscreen by remember { mutableStateOf(false) }
    var showOverlayControls by remember { mutableStateOf(true) }
    var searchQuery by remember { mutableStateOf("") }

    val playerListState = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex.coerceAtLeast(0))

    var volumePercent by remember { mutableFloatStateOf(100f) }
    var brightnessLevel by remember {
        mutableFloatStateOf(
            (activity?.window?.attributes?.screenBrightness ?: 0.5f).let { if (it < 0f) 0.5f else it }
        )
    }
    var gestureHudText by remember { mutableStateOf<String?>(null) }
    var hudJob by remember { mutableStateOf<Job?>(null) }

    var isRecording by remember { mutableStateOf(false) }
    var recordingSeconds by remember { mutableIntStateOf(0) }
    val recordingFlag = remember { AtomicBoolean(false) }
    var recordingJob by remember { mutableStateOf<Job?>(null) }

    var showAudioDialog by remember { mutableStateOf(false) }
    var showQualityDialog by remember { mutableStateOf(false) }

    // Custom HTTP DataSource Factory for User-Agent & Referer support
    val httpDataSourceFactory = remember {
        DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(20000)
            .setUserAgent(DEFAULT_BROWSER_UA)
    }

    val exoPlayer = remember {
        val dataSourceFactory = DefaultDataSource.Factory(context, httpDataSourceFactory)
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .build()
    }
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

        scope.launch {
            while (isRecording) {
                delay(1000)
                recordingSeconds++
            }
        }

        recordingJob = scope.launch(Dispatchers.IO) {
            val savedFile = recordLiveStream(context, ch, recordingFlag)
            withContext(Dispatchers.Main) {
                isRecording = false
                if (savedFile != null && savedFile.length() > 0) {
                    copyRecordingToDownloads(context, savedFile)
                    Toast.makeText(context, "Downloads/MyIPTV_Recordings/${savedFile.name}", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(context, "Recording fail hui (stream unsupported)", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun playAt(index: Int) {
        if (index in channels.indices) {
            stopRecording()
            playerError = null
            isBuffering = true
            currentIndex = index

            val ch = channels[index]
            val ua = ch.userAgent.ifBlank { DEFAULT_BROWSER_UA }
            httpDataSourceFactory.setUserAgent(ua)

            val headers = mutableMapOf<String, String>()
            if (ch.referer.isNotBlank()) {
                headers["Referer"] = ch.referer
                try {
                    val uri = URI(ch.referer)
                    if (!uri.scheme.isNullOrBlank() && !uri.host.isNullOrBlank()) {
                        headers["Origin"] = "${uri.scheme}://${uri.host}"
                    }
                } catch (_: Exception) {}
            }
            httpDataSourceFactory.setDefaultRequestProperties(headers)

            exoPlayer.setMediaItem(MediaItem.fromUri(ch.url))
            exoPlayer.prepare()
            exoPlayer.playWhenReady = true
        }
    }

    val currentChannel = channels.getOrNull(currentIndex)
    val isCurrentFav = currentChannel?.url?.let { favoriteUrls.contains(it) } == true
    val filteredChannels = remember(channels, searchQuery) {
        if (searchQuery.isBlank()) channels
        else channels.filter { it.name.contains(searchQuery, ignoreCase = true) || it.group.contains(searchQuery, ignoreCase = true) }
    }

    LaunchedEffect(Unit) {
        playAt(initialIndex)
    }

    LaunchedEffect(currentIndex, isFullscreen, searchQuery) {
        if (!isFullscreen && currentIndex in channels.indices) {
            val targetIdx = if (searchQuery.isBlank()) {
                currentIndex
            } else {
                filteredChannels.indexOf(channels[currentIndex])
            }
            if (targetIdx >= 0) {
                playerListState.scrollToItem(targetIdx)
            }
        }
    }

    DisposableEffect(isPlaying) {
        if (isPlaying) {
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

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
            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = (playbackState == Player.STATE_BUFFERING)
                if (playbackState == Player.STATE_READY) {
                    playerError = null
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                isBuffering = false
                playerError = getFriendlyPlayerError(error)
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

    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (!isFullscreen) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(38.dp)
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { stopRecording(); onBack() }, modifier = Modifier.size(32.dp)) {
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
                IconButton(onClick = onToggleTheme, modifier = Modifier.size(32.dp)) {
                    Icon(
                        if (isDarkMode) Icons.Default.LightMode else Icons.Default.DarkMode,
                        contentDescription = "Theme",
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        Box(
            modifier = if (isFullscreen) {
                Modifier.fillMaxSize().background(Color.Black)
            } else {
                Modifier.fillMaxWidth().height(190.dp).background(Color.Black)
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
                        keepScreenOn = true
                    }
                },
                update = { view ->
                    view.keepScreenOn = isPlaying
                },
                modifier = Modifier.fillMaxSize()
            )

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

            // Gesture HUD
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

            // Loading Spinner
            if (isBuffering && playerError == null && gestureHudText == null) {
                CircularProgressIndicator(
                    color = Color(0xFF38BDF8),
                    strokeWidth = 3.dp,
                    modifier = Modifier.align(Alignment.Center).size(36.dp)
                )
            }

            // Channel Error Overlay (Karan + Retry / Next Button)
            playerError?.let { errMsg ->
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 16.dp)
                        .background(Color.Black.copy(alpha = 0.85f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        Icons.Default.ErrorOutline,
                        contentDescription = "Error",
                        tint = Color(0xFFEF4444),
                        modifier = Modifier.size(26.dp)
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = errMsg,
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { playAt(currentIndex) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                            modifier = Modifier.height(30.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Retry", fontSize = 11.sp)
                        }
                        if (currentIndex < channels.lastIndex) {
                            OutlinedButton(
                                onClick = { playAt(currentIndex + 1) },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                modifier = Modifier.height(30.dp)
                            ) {
                                Text("Next", fontSize = 11.sp, color = Color.White)
                            }
                        }
                    }
                }
            }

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

        if (!isFullscreen) {
            Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().height(36.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { if (currentIndex > 0) playAt(currentIndex - 1) }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.SkipPrevious, contentDescription = "Prev", modifier = Modifier.size(22.dp))
                        }
                        FilledIconButton(
                            onClick = { if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play() },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = "Play", modifier = Modifier.size(20.dp))
                        }
                        IconButton(onClick = { if (currentIndex < channels.lastIndex) playAt(currentIndex + 1) }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.SkipNext, contentDescription = "Next", modifier = Modifier.size(22.dp))
                        }
                        IconButton(onClick = { toggleRecording() }, modifier = Modifier.size(32.dp)) {
                            Icon(
                                if (isRecording) Icons.Default.StopCircle else Icons.Default.FiberManualRecord,
                                contentDescription = "Record",
                                tint = if (isRecording) Color.Red else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        IconButton(onClick = { showAudioDialog = true }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.Audiotrack, contentDescription = "Audio", modifier = Modifier.size(20.dp))
                        }
                        IconButton(onClick = { showQualityDialog = true }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.HighQuality, contentDescription = "Quality", modifier = Modifier.size(20.dp))
                        }
                        IconButton(
                            onClick = { currentChannel?.let { onToggleFavorite(it) } },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                if (isCurrentFav) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                contentDescription = "Fav",
                                tint = if (isCurrentFav) Color(0xFFEF4444) else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        IconButton(onClick = { setFullscreen(true) }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.Fullscreen, contentDescription = "Fullscreen", modifier = Modifier.size(22.dp))
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth().height(24.dp).padding(horizontal = 4.dp),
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

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 3.dp)
                    .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(6.dp))
                BasicTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    singleLine = true,
                    textStyle = LocalTextStyle.current.copy(color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp),
                    modifier = Modifier.weight(1f).padding(vertical = 2.dp),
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

            LazyColumn(
                state = playerListState,
                modifier = Modifier.weight(1f).fillMaxWidth()
            ) {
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
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ChannelLogo(logoUrl = channel.logoUrl, channelName = channel.name)
                        Spacer(Modifier.width(10.dp))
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
                        IconButton(onClick = { onToggleFavorite(channel) }, modifier = Modifier.size(28.dp)) {
                            Icon(
                                if (isFav) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                contentDescription = "Fav",
                                tint = if (isFav) Color(0xFFEF4444) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    HorizontalDivider(thickness = 0.4.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                }
            }
        }
    }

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
// DIALOGS: CATEGORY PICKER & ADD PLAYLIST
// =========================================================================

@Composable
fun CategoryPickerDialog(
    totalChannels: Int,
    categories: List<Pair<String, Int>>,
    selectedChip: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var catSearch by remember { mutableStateOf("") }
    val filtered = remember(categories, catSearch) {
        if (catSearch.isBlank()) categories
        else categories.filter { it.first.contains(catSearch, ignoreCase = true) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Categories (${categories.size})", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(36.dp)
                        .background(MaterialTheme.colorScheme.background, RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(6.dp))
                    BasicTextField(
                        value = catSearch,
                        onValueChange = { catSearch = it },
                        singleLine = true,
                        textStyle = LocalTextStyle.current.copy(color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp),
                        modifier = Modifier.weight(1f),
                        decorationBox = { inner ->
                            if (catSearch.isEmpty()) {
                                Text("Category search karein...", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                            }
                            inner()
                        }
                    )
                    if (catSearch.isNotEmpty()) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Clear",
                            modifier = Modifier.size(16.dp).clickable { catSearch = "" }
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))

                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    if (catSearch.isBlank()) {
                        item {
                            val isAll = selectedChip == "ALL"
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        if (isAll) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                                        else Color.Transparent,
                                        RoundedCornerShape(6.dp)
                                    )
                                    .clickable { onSelect("ALL") }
                                    .padding(horizontal = 10.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "All Channels",
                                    fontWeight = if (isAll) FontWeight.Bold else FontWeight.Medium,
                                    fontSize = 14.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                Text("$totalChannels", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                                if (isAll) {
                                    Spacer(Modifier.width(6.dp))
                                    Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                }
                            }
                            HorizontalDivider(thickness = 0.5.dp)
                        }
                    }

                    items(filtered) { (catName, count) ->
                        val isSel = selectedChip == catName
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    if (isSel) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                                    else Color.Transparent,
                                    RoundedCornerShape(6.dp)
                                )
                                .clickable { onSelect(catName) }
                                .padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = catName,
                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text("$count", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                            if (isSel) {
                                Spacer(Modifier.width(6.dp))
                                Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                            }
                        }
                        HorizontalDivider(thickness = 0.4.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Band karein") }
        }
    )
}

@Composable
fun AddPlaylistDialog(
    defaultPlaylistNumber: Int,
    onDismiss: () -> Unit,
    onSave: (SavedPlaylist) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val playlistId = remember { UUID.randomUUID().toString() }

    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var epgUrl by remember { mutableStateOf("") }
    var savedLocalFilePath by remember { mutableStateOf("") }
    var pickedFileStatus by remember { mutableStateOf("") }
    var isReadingFile by remember { mutableStateOf(false) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let { selectedUri ->
            isReadingFile = true
            pickedFileStatus = "M3U file read ho rahi hai..."
            scope.launch(Dispatchers.IO) {
                try {
                    val displayName = getFileDisplayName(context, selectedUri)
                    val outFile = File(context.filesDir, "playlist_$playlistId.m3u")
                    context.contentResolver.openInputStream(selectedUri)?.use { inp ->
                        FileOutputStream(outFile).use { out ->
                            inp.copyTo(out)
                        }
                    }
                    val sizeKb = (outFile.length() / 1024L).coerceAtLeast(1L)
                    withContext(Dispatchers.Main) {
                        savedLocalFilePath = outFile.absolutePath
                        if (name.isBlank() && displayName.isNotBlank()) {
                            name = displayName.substringBeforeLast(".")
                        }
                        pickedFileStatus = "File ready: $displayName ($sizeKb KB)"
                        isReadingFile = false
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        savedLocalFilePath = ""
                        pickedFileStatus = "File read error: ${e.message}"
                        isReadingFile = false
                    }
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Nayi Playlist Add Karein") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Playlist ka Naam (Optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("M3U URL (ya niche file chunein)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = { filePicker.launch(arrayOf("*/*")) },
                    enabled = !isReadingFile,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(if (isReadingFile) "File Load Ho Rahi Hai..." else "Phone se .M3U File Chunein")
                }
                if (pickedFileStatus.isNotBlank()) {
                    Text(pickedFileStatus, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                }
                OutlinedTextField(
                    value = epgUrl,
                    onValueChange = { epgUrl = it },
                    label = { Text("EPG XMLTV URL (Optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                enabled = !isReadingFile,
                onClick = {
                    val cleanUrl = url.trim()
                    if (cleanUrl.isBlank() && savedLocalFilePath.isBlank()) {
                        Toast.makeText(context, "Pehle M3U URL daalein ya file select karein", Toast.LENGTH_SHORT).show()
                        return@Button
                    }
                    val finalName = name.trim().ifBlank { "Playlist $defaultPlaylistNumber" }
                    onSave(
                        SavedPlaylist(
                            id = playlistId,
                            name = finalName,
                            url = if (savedLocalFilePath.isBlank()) cleanUrl else "",
                            localFilePath = savedLocalFilePath,
                            epgUrl = epgUrl.trim()
                        )
                    )
                }
            ) { Text("Save Karein") }
        },
        dismissButton = {
            TextButton(onClick = {
                if (savedLocalFilePath.isNotBlank()) {
                    try { File(savedLocalFilePath).delete() } catch (_: Exception) {}
                }
                onDismiss()
            }) { Text("Cancel") }
        }
    )
}

fun getFileDisplayName(context: Context, uri: Uri): String {
    var result = "playlist.m3u"
    try {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) {
                result = cursor.getString(idx) ?: result
            }
        }
    } catch (_: Exception) {}
    return result
}

// =========================================================================
// ERROR REASON HELPER, NETWORK, M3U EXPORT, RECORDING & PARSING
// =========================================================================

@OptIn(UnstableApi::class)
fun getFriendlyPlayerError(error: PlaybackException): String {
    val cause = error.cause
    if (cause is HttpDataSource.InvalidResponseCodeException) {
        return when (cause.responseCode) {
            401 -> "Channel ke liye Login/Token zaroori hai (HTTP 401)"
            403 -> "Channel blocked ya Geo-restricted hai (HTTP 403)"
            404 -> "Channel offline hai ya link nahi mila (HTTP 404)"
            410 -> "Channel ka link expire ho gaya hai (HTTP 410)"
            429 -> "Server par zyada load/limit hai (HTTP 429)"
            in 500..599 -> "IPTV server down hai (HTTP ${cause.responseCode})"
            else -> "Server error (HTTP ${cause.responseCode})"
        }
    }

    return when (error.errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ->
            "Internet ya server se connection nahi bana"
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
            "Server response timeout ho gaya (Slow network)"
        PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED ->
            "HTTP stream blocked hai (Cleartext error)"
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ->
            "Stream ka link ya video file kharab hai"
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ->
            "Ye stream format player me supported nahi hai"
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED ->
            "Video/Audio codec phone par support nahi kar raha"
        PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
        PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED,
        PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED ->
            "Ye channel DRM encrypted/protected hai"
        PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW ->
            "Live stream ruk gayi, Retry dabayein"
        else ->
            "Channel play nahi hua (${error.errorCodeName})"
    }
}

fun fetchTextWithStatus(
    urlStr: String,
    userAgent: String = DEFAULT_BROWSER_UA,
    referer: String = ""
): Pair<String, String?> {
    if (urlStr.isBlank()) return Pair("", "URL khali hai")
    return try {
        var currentUrl = urlStr.trim()
        if (!currentUrl.startsWith("http://", ignoreCase = true) && !currentUrl.startsWith("https://", ignoreCase = true)) {
            currentUrl = "http://$currentUrl"
        }

        var redirects = 0
        while (redirects < 5) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 25000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", userAgent.ifBlank { DEFAULT_BROWSER_UA })
                if (referer.isNotBlank()) {
                    setRequestProperty("Referer", referer)
                }
                setRequestProperty("Accept", "*/*")
                setRequestProperty("Accept-Encoding", "identity")
            }

            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) return Pair("", "Redirect error ($code)")
                currentUrl = URI(currentUrl).resolve(loc).toString()
                redirects++
                continue
            }

            if (code !in 200..299) {
                conn.disconnect()
                return Pair("", "Server error: HTTP $code")
            }

            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            conn.disconnect()
            return Pair(text, null)
        }
        Pair("", "Too many redirects")
    } catch (e: Exception) {
        Pair("", "Link error: ${e.localizedMessage ?: "Network failed"}")
    }
}

fun exportM3uToDownloads(context: Context, baseName: String, channels: List<Channel>): String {
    if (channels.isEmpty()) return "Export karne ke liye koi channel nahi hai"
    val safeName = baseName.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(40).ifBlank { "playlist" }
    val fileName = "${safeName}_${System.currentTimeMillis() / 1000}.m3u"

    val sb = StringBuilder("#EXTM3U\n")
    channels.forEach { ch ->
        sb.append("#EXTINF:-1 tvg-id=\"${ch.tvgId}\" tvg-logo=\"${ch.logoUrl}\" group-title=\"${ch.group}\",${ch.name}\n")
        if (ch.userAgent.isNotBlank()) {
            sb.append("#EXTVLCOPT:http-user-agent=${ch.userAgent}\n")
        }
        if (ch.referer.isNotBlank()) {
            sb.append("#EXTVLCOPT:http-referrer=${ch.referer}\n")
        }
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

fun recordLiveStream(context: Context, channel: Channel, isRecording: AtomicBoolean): File? {
    val dir = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir
    val safeName = channel.name.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(25).ifBlank { "REC" }
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    val outFile = File(dir, "${safeName}_$stamp.ts")
    val streamUrl = channel.url
    val ua = channel.userAgent.ifBlank { DEFAULT_BROWSER_UA }
    val ref = channel.referer

    return try {
        if (streamUrl.contains(".m3u8", ignoreCase = true)) {
            var mediaPlaylistUrl = streamUrl
            val firstText = fetchTextWithStatus(streamUrl, ua, ref).first
            if (firstText.contains("#EXT-X-STREAM-INF")) {
                val variantLine = firstText.lines().firstOrNull { it.isNotBlank() && !it.startsWith("#") }
                if (!variantLine.isNullOrBlank()) {
                    mediaPlaylistUrl = URI(streamUrl).resolve(variantLine.trim()).toString()
                }
            }
            val downloadedSegments = LinkedHashSet<String>()
            FileOutputStream(outFile).use { fos ->
                while (isRecording.get()) {
                    val playlistText = fetchTextWithStatus(mediaPlaylistUrl, ua, ref).first
                    val segLines = playlistText.lines().filter { it.isNotBlank() && !it.startsWith("#") }
                    for (seg in segLines) {
                        if (!isRecording.get()) break
                        val segUrl = try { URI(mediaPlaylistUrl).resolve(seg.trim()).toString() } catch (_: Exception) { seg.trim() }
                        if (downloadedSegments.add(segUrl)) {
                            try {
                                val conn = (URL(segUrl).openConnection() as HttpURLConnection).apply {
                                    connectTimeout = 8000
                                    readTimeout = 10000
                                    setRequestProperty("User-Agent", ua)
                                    if (ref.isNotBlank()) setRequestProperty("Referer", ref)
                                }
                                conn.inputStream.use { inp -> inp.copyTo(fos) }
                            } catch (_: Exception) {}
                        }
                    }
                    Thread.sleep(2000)
                }
            }
        } else {
            val conn = (URL(streamUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10000
                readTimeout = 15000
                setRequestProperty("User-Agent", ua)
                if (ref.isNotBlank()) setRequestProperty("Referer", ref)
            }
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

fun parseM3u(content: String): List<Channel> {
    val list = mutableListOf<Channel>()
    val lines = content.removePrefix("\uFEFF").lines()
    var currentName = ""
    var currentGroup = "General"
    var currentTvgId = ""
    var currentLogo = ""
    var currentUserAgent = ""
    var currentReferer = ""

    for (rawLine in lines) {
        val line = rawLine.trim()
        if (line.startsWith("#EXTINF", ignoreCase = true)) {
            currentTvgId = Regex("""tvg-id="([^"]*)"""").find(line)?.groupValues?.get(1) ?: ""
            currentLogo = Regex("""tvg-logo="([^"]*)"""").find(line)?.groupValues?.get(1) ?: ""
            currentGroup = Regex("""group-title="([^"]*)"""").find(line)?.groupValues?.get(1) ?: "General"
            val inlineUa = Regex("""http-user-agent="([^"]*)"""").find(line)?.groupValues?.get(1) ?: ""
            val inlineRef = Regex("""http-referr?er="([^"]*)"""").find(line)?.groupValues?.get(1) ?: ""
            if (inlineUa.isNotBlank()) currentUserAgent = inlineUa
            if (inlineRef.isNotBlank()) currentReferer = inlineRef
            currentName = line.substringAfterLast(",", "").trim()
        } else if (line.startsWith("#EXTVLCOPT:", ignoreCase = true)) {
            val opt = line.substringAfter(":").trim()
            when {
                opt.startsWith("http-user-agent=", ignoreCase = true) -> {
                    currentUserAgent = opt.substringAfter("=").trim()
                }
                opt.startsWith("http-referrer=", ignoreCase = true) ||
                    opt.startsWith("http-referer=", ignoreCase = true) -> {
                    currentReferer = opt.substringAfter("=").trim()
                }
            }
        } else if (line.isNotEmpty() && !line.startsWith("#")) {
            var cleanUrl = line
            var ua = currentUserAgent
            var ref = currentReferer

            if (line.contains("|")) {
                cleanUrl = line.substringBefore("|").trim()
                val paramsPart = line.substringAfter("|")
                paramsPart.split("&").forEach { pair ->
                    val key = pair.substringBefore("=").trim().lowercase(Locale.US)
                    val rawVal = pair.substringAfter("=", "").trim()
                    val decodedVal = try { URLDecoder.decode(rawVal, "UTF-8") } catch (_: Exception) { rawVal }
                    when (key) {
                        "user-agent" -> if (decodedVal.isNotBlank()) ua = decodedVal
                        "referer", "referrer" -> if (decodedVal.isNotBlank()) ref = decodedVal
                    }
                }
            }

            val finalName = currentName.ifBlank { "Channel ${list.size + 1}" }
            list.add(
                Channel(
                    name = finalName,
                    url = cleanUrl,
                    group = currentGroup.ifBlank { "General" },
                    tvgId = currentTvgId,
                    logoUrl = currentLogo,
                    userAgent = ua,
                    referer = ref
                )
            )
            currentName = ""
            currentGroup = "General"
            currentTvgId = ""
            currentLogo = ""
            currentUserAgent = ""
            currentReferer = ""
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
        obj.put("localFilePath", it.localFilePath)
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
                    localFilePath = o.optString("localFilePath"),
                    localContent = o.optString("localContent"),
                    epgUrl = o.optString("epgUrl")
                )
            )
        }
    } catch (_: Exception) {}
    return list
}

fun saveFavoriteChannels(prefs: android.content.SharedPreferences, list: List<Channel>) {
    val arr = JSONArray()
    list.forEach {
        val obj = JSONObject()
        obj.put("name", it.name)
        obj.put("url", it.url)
        obj.put("group", it.group)
        obj.put("tvgId", it.tvgId)
        obj.put("logoUrl", it.logoUrl)
        obj.put("userAgent", it.userAgent)
        obj.put("referer", it.referer)
        arr.put(obj)
    }
    prefs.edit().putString("saved_favorite_channels", arr.toString()).apply()
}

fun loadFavoriteChannels(prefs: android.content.SharedPreferences): List<Channel> {
    val raw = prefs.getString("saved_favorite_channels", null) ?: return emptyList()
    val list = mutableListOf<Channel>()
    try {
        val arr = JSONArray(raw)
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            list.add(
                Channel(
                    name = o.optString("name"),
                    url = o.optString("url"),
                    group = o.optString("group", "General"),
                    tvgId = o.optString("tvgId"),
                    logoUrl = o.optString("logoUrl"),
                    userAgent = o.optString("userAgent"),
                    referer = o.optString("referer")
                )
            )
        }
    } catch (_: Exception) {}
    return list
}
