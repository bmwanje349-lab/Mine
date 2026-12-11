package com.bmwanje.mineplayer

import android.Manifest
import android.content.ComponentName
import android.content.ContentUris
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private data class Track(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val uri: Uri,
    val artworkUri: Uri?
)

@UnstableApi
class MainActivity : ComponentActivity() {
    private var controller by mutableStateOf<MediaController?>(null)
    private var tracks by mutableStateOf<List<Track>>(emptyList())
    private var currentTitle by mutableStateOf("Nothing playing")
    private var currentArtist by mutableStateOf("Choose a song from your library")
    private var currentArtworkUri by mutableStateOf<Uri?>(null)
    private var playing by mutableStateOf(false)
    private var shuffle by mutableStateOf(false)
    private var repeatMode by mutableIntStateOf(Player.REPEAT_MODE_OFF)
    private var positionMs by mutableLongStateOf(0L)
    private var durationMs by mutableLongStateOf(0L)
    private var spatialAir by mutableFloatStateOf(SpatialAirControl.percent)
    private var searchQuery by mutableStateOf("")
    private var playlists by mutableStateOf<Map<String, List<Long>>>(emptyMap())
    private var controllerFuture: ListenableFuture<MediaController>? = null

    private val audioPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) loadTracks()
    }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = updatePlaybackState()
        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) = updatePlaybackState()
        override fun onIsPlayingChanged(isPlaying: Boolean) = updatePlaybackState()
        override fun onPlaybackStateChanged(playbackState: Int) = updatePlaybackState()
        override fun onPlayerError(error: PlaybackException) {
            currentTitle = "Playback failed"
            currentArtist = "${error.errorCodeName}: ${error.message ?: "Unsupported or unreadable audio"}"
            playing = false
        }
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) { shuffle = shuffleModeEnabled }
        override fun onRepeatModeChanged(mode: Int) { repeatMode = mode }
    }

    private val ticker = object : Runnable {
        override fun run() {
            updatePlaybackState()
            handler.postDelayed(this, 350L)
        }
    }
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadPlaylists()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFF9ABEFF), secondary = Color(0xFFB7C9E8),
                background = Color(0xFF090E18), surface = Color(0xFF151E2D)
            )) {
                MinePlayerScreen(
                    tracks = tracks,
                    playlists = playlists,
                    onCreatePlaylist = { createPlaylist(it) },
                    onRefresh = { loadTracks() },
                    onAddToPlaylist = { track, name -> addToPlaylist(track, name) },
                    currentTitle = currentTitle,
                    currentArtist = currentArtist,
                    currentArtworkUri = currentArtworkUri,
                    playing = playing,
                    shuffle = shuffle,
                    repeatMode = repeatMode,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    spatialAir = spatialAir,
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    onPlay = { track, queue -> playTrack(track, queue) },
                    onToggle = { togglePlayback() },
                    onPrevious = { controller?.seekToPreviousMediaItem() },
                    onNext = { controller?.seekToNextMediaItem() },
                    onShuffle = { controller?.let { p -> p.shuffleModeEnabled = !p.shuffleModeEnabled } },
                    onRepeat = { controller?.let { p -> p.repeatMode = when (p.repeatMode) {
                        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                        else -> Player.REPEAT_MODE_OFF
                    } } },
                    onSeek = { fraction -> if (durationMs > 0) controller?.seekTo((durationMs * fraction).toLong()) },
                    onSpatialAir = { spatialAir = it; SpatialAirControl.set(it) }
                )
            }
        }
        connectPlaybackService()
        requestAudioAccess()
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        handler.post(ticker)
    }

    override fun onResume() {
        super.onResume()
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
            else Manifest.permission.READ_EXTERNAL_STORAGE
        if (ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED) loadTracks()
    }

    private fun loadPlaylists() {
        val raw = getSharedPreferences("mine_player_library", MODE_PRIVATE).getString("playlists", "{}") ?: "{}"
        playlists = try {
            val json = JSONObject(raw)
            buildMap {
                val keys = json.keys()
                while (keys.hasNext()) {
                    val name = keys.next()
                    val values = json.optJSONArray(name) ?: JSONArray()
                    put(name, (0 until values.length()).mapNotNull { index ->
                        values.optLong(index).takeIf { it > 0L }
                    })
                }
            }
        } catch (_: Exception) { emptyMap() }
    }

    private fun savePlaylists(updated: Map<String, List<Long>>) {
        val json = JSONObject()
        updated.forEach { (name, ids) -> json.put(name, JSONArray(ids)) }
        getSharedPreferences("mine_player_library", MODE_PRIVATE).edit()
            .putString("playlists", json.toString()).apply()
        playlists = updated
    }

    private fun createPlaylist(rawName: String) {
        val name = rawName.trim().take(60)
        if (name.isBlank() || playlists.keys.any { it.equals(name, ignoreCase = true) }) return
        savePlaylists(playlists + (name to emptyList()))
    }

    private fun addToPlaylist(track: Track, name: String) {
        val existing = playlists[name] ?: return
        if (track.id !in existing) savePlaylists(playlists + (name to (existing + track.id)))
    }

    private fun connectPlaybackService() {
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            try {
                controller = future.get().also { player ->
                    player.addListener(listener)
                    updatePlaybackState()
                }
            } catch (_: Exception) {
                currentTitle = "Player could not start"
                currentArtist = "Close and reopen the app to reconnect."
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun requestAudioAccess() {
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
            else Manifest.permission.READ_EXTERNAL_STORAGE
        if (ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED) loadTracks()
        else audioPermission.launch(permission)
    }

    private fun loadTracks() {
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.DURATION
        )
        val found = mutableListOf<Track>()
        try {
            contentResolver.query(
                collection, projection,
                "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} > 0",
                null, "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val albumId = cursor.getLong(albumIdCol)
                    val artistValue = cursor.getString(artistCol)?.trim()
                    val artwork = if (albumId > 0) Uri.withAppendedPath(
                        Uri.parse("content://media/external/audio/albumart"), albumId.toString()
                    ) else null
                    found += Track(
                        id = id,
                        title = cursor.getString(titleCol)?.takeIf { it.isNotBlank() } ?: "Unknown title",
                        artist = artistValue?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: "Unknown artist",
                        album = cursor.getString(albumCol)?.takeIf { it.isNotBlank() && it != "<unknown>" } ?: "Unknown album",
                        durationMs = cursor.getLong(durationCol),
                        uri = ContentUris.withAppendedId(collection, id),
                        artworkUri = artwork
                    )
                }
            }
            tracks = found
        } catch (_: SecurityException) {
            tracks = emptyList()
        }
    }

    private fun playTrack(track: Track, queueTracks: List<Track> = tracks) {
        val player = controller ?: return
        val index = queueTracks.indexOfFirst { it.id == track.id }
        if (index < 0) return
        val queue = queueTracks.map { song ->
            val metadata = MediaMetadata.Builder()
                .setTitle(song.title).setArtist(song.artist).setAlbumTitle(song.album)
                .apply { song.artworkUri?.let { setArtworkUri(it) } }
                .build()
            MediaItem.Builder().setMediaId(song.id.toString()).setUri(song.uri)
                .setMediaMetadata(metadata).build()
        }
        player.setMediaItems(queue, index, C.TIME_UNSET)
        player.prepare()
        player.play()
        updatePlaybackState()
    }

    private fun togglePlayback() {
        val player = controller ?: return
        if (player.isPlaying) player.pause()
        else if (player.mediaItemCount > 0) player.play()
        else tracks.firstOrNull()?.let { playTrack(it) }
        updatePlaybackState()
    }

    private fun updatePlaybackState() {
        val player = controller ?: return
        currentTitle = player.mediaMetadata.title?.toString()?.takeIf { it.isNotBlank() } ?: "Nothing playing"
        currentArtist = player.mediaMetadata.artist?.toString()?.takeIf { it.isNotBlank() } ?: "Choose a song from your library"
        val currentId = player.currentMediaItem?.mediaId?.toLongOrNull()
        currentArtworkUri = tracks.firstOrNull { it.id == currentId }?.artworkUri
        playing = player.isPlaying
        shuffle = player.shuffleModeEnabled
        repeatMode = player.repeatMode
        val duration = player.duration
        durationMs = if (duration != C.TIME_UNSET && duration > 0) duration else 0L
        positionMs = player.currentPosition.coerceAtLeast(0L).let { if (durationMs > 0) it.coerceAtMost(durationMs) else it }
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        controller?.removeListener(listener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controller = null
        super.onDestroy()
    }
}

@Composable
private fun MinePlayerScreen(
    tracks: List<Track>, playlists: Map<String, List<Long>>,
    onCreatePlaylist: (String) -> Unit, onAddToPlaylist: (Track, String) -> Unit, onRefresh: () -> Unit,
    currentTitle: String, currentArtist: String, currentArtworkUri: Uri?, playing: Boolean,
    shuffle: Boolean, repeatMode: Int, positionMs: Long, durationMs: Long,
    spatialAir: Float, query: String, onQueryChange: (String) -> Unit,
    onPlay: (Track, List<Track>) -> Unit, onToggle: () -> Unit, onPrevious: () -> Unit,
    onNext: () -> Unit, onShuffle: () -> Unit, onRepeat: () -> Unit,
    onSeek: (Float) -> Unit, onSpatialAir: (Float) -> Unit
) {
    var isSeeking by remember { mutableStateOf(false) }
    var seekPreview by remember { mutableFloatStateOf(0f) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var selectedPlaylist by remember { mutableStateOf<String?>(null) }
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var newPlaylistName by remember { mutableStateOf("") }
    var pickerTrack by remember { mutableStateOf<Track?>(null) }
    val currentFraction = if (durationMs > 0) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
    val filtered = remember(tracks, query) {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) tracks else tracks.filter {
            it.title.lowercase(Locale.ROOT).contains(q) ||
                it.artist.lowercase(Locale.ROOT).contains(q) ||
                it.album.lowercase(Locale.ROOT).contains(q)
        }
    }
    Surface(Modifier.fillMaxSize(), color = Color(0xFF090E18)) {
        Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("MINE", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black, letterSpacing = 2.sp)
                Spacer(Modifier.width(10.dp))
                Text("SPATIAL AUDIO", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, letterSpacing = 1.5.sp)
            }
            Text("Your music. Opened up.", style = MaterialTheme.typography.bodyMedium, color = Color(0xFF9BAAC0))
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                value = query, onValueChange = onQueryChange,
                modifier = Modifier.fillMaxWidth(), singleLine = true,
                placeholder = { Text("Search songs, artists or albums") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = Color(0xFF29364B),
                    focusedContainerColor = Color(0xFF111A29), unfocusedContainerColor = Color(0xFF111A29)
                )
            )
            Spacer(Modifier.height(12.dp))
            TabRow(selectedTabIndex = selectedTab, containerColor = Color.Transparent, contentColor = MaterialTheme.colorScheme.primary) {
                Tab(selected = selectedTab == 0, onClick = { selectedTab = 0; selectedPlaylist = null }, text = { Text("Library") })
                Tab(selected = selectedTab == 1, onClick = { selectedTab = 1; selectedPlaylist = null }, text = { Text("Playlists (${playlists.size})") })
            }
            if (selectedTab == 0) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 12.dp)) {
                    Text("YOUR LIBRARY", style = MaterialTheme.typography.labelLarge, letterSpacing = 1.2.sp)
                    Spacer(Modifier.weight(1f))
                    Text("${filtered.size} TRACKS", style = MaterialTheme.typography.labelSmall, color = Color(0xFF8494AC))
                    IconButton(onClick = onRefresh) { Icon(Icons.Default.Refresh, "Refresh library", tint = Color(0xFF9BAAC0)) }
                }
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 12.dp)) {
                    items(filtered, key = { it.id }) { track ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                            TrackArtwork(track.artworkUri, Modifier.size(48.dp))
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f).clickable { onPlay(track, tracks) }) {
                                Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                Text("${track.artist}  ·  ${track.album}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = Color(0xFF8D9CB2))
                            }
                            Text(formatTime(track.durationMs), style = MaterialTheme.typography.labelSmall, color = Color(0xFF8291A8))
                            IconButton(onClick = { pickerTrack = track }) { Icon(Icons.Default.PlaylistAdd, "Add to playlist", tint = Color(0xFF9BAAC0)) }
                        }
                        HorizontalDivider(color = Color(0xFF1C293B))
                    }
                    if (filtered.isEmpty()) item {
                        Text(if (tracks.isEmpty()) "No music found. Add audio files to your device." else "No matching tracks.", modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp), color = Color(0xFF9BAAC0))
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (selectedPlaylist != null) IconButton(onClick = { selectedPlaylist = null }) { Icon(Icons.Default.ArrowBack, "Back to playlists") }
                    Text(selectedPlaylist ?: "YOUR PLAYLISTS", style = MaterialTheme.typography.labelLarge, letterSpacing = 1.sp)
                    Spacer(Modifier.weight(1f))
                    if (selectedPlaylist == null) IconButton(onClick = { showCreatePlaylist = true }) { Icon(Icons.Default.Add, "Create playlist") }
                }
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 12.dp)) {
                    if (selectedPlaylist == null) {
                        items(playlists.keys.sorted(), key = { it }) { name ->
                            val count = playlists[name]?.size ?: 0
                            Row(Modifier.fillMaxWidth().clickable { selectedPlaylist = name }.padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Surface(shape = RoundedCornerShape(10.dp), color = Color(0xFF1B2940), modifier = Modifier.size(48.dp)) {
                                    Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.MusicNote, null, tint = MaterialTheme.colorScheme.primary) }
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) { Text(name, fontWeight = FontWeight.SemiBold); Text("$count songs", color = Color(0xFF8D9CB2), style = MaterialTheme.typography.bodySmall) }
                            }
                            HorizontalDivider(color = Color(0xFF1C293B))
                        }
                        if (playlists.isEmpty()) item { Text("No playlists yet. Tap + to create one.", modifier = Modifier.padding(vertical = 24.dp), color = Color(0xFF9BAAC0)) }
                    } else {
                        val ids = playlists[selectedPlaylist].orEmpty().toSet()
                        val songs = tracks.filter { it.id in ids }
                        items(songs, key = { it.id }) { track ->
                            Row(Modifier.fillMaxWidth().clickable { onPlay(track, songs) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                TrackArtwork(track.artworkUri, Modifier.size(44.dp))
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) { Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(track.artist, color = Color(0xFF8D9CB2), style = MaterialTheme.typography.bodySmall) }
                                Text(formatTime(track.durationMs), style = MaterialTheme.typography.labelSmall, color = Color(0xFF8291A8))
                            }
                            HorizontalDivider(color = Color(0xFF1C293B))
                        }
                        if (songs.isEmpty()) item { Text("This playlist is empty. Add songs from Library using the playlist icon.", modifier = Modifier.padding(vertical = 24.dp), color = Color(0xFF9BAAC0)) }
                    }
                }
            }
            Card(
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF151F30))
            ) {
                Column(Modifier.padding(horizontal = 15.dp, vertical = 13.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TrackArtwork(currentArtworkUri, Modifier.size(54.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(currentTitle, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                            Text(currentArtist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = Color(0xFF9BAAC0))
                        }
                    }
                    Slider(
                        value = if (isSeeking) seekPreview else currentFraction,
                        onValueChange = { seekPreview = it; isSeeking = true },
                        onValueChangeFinished = { if (isSeeking) onSeek(seekPreview); isSeeking = false },
                        enabled = durationMs > 0,
                        modifier = Modifier.fillMaxWidth().height(30.dp)
                    )
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(formatTime(positionMs), style = MaterialTheme.typography.labelSmall, color = Color(0xFF8D9CB2))
                        Spacer(Modifier.weight(1f))
                        Text(formatTime(durationMs), style = MaterialTheme.typography.labelSmall, color = Color(0xFF8D9CB2))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onShuffle) { Icon(Icons.Default.Shuffle, "Shuffle", tint = if (shuffle) MaterialTheme.colorScheme.primary else Color(0xFF9BAAC0)) }
                        IconButton(onClick = onPrevious) { Icon(Icons.Default.SkipPrevious, "Previous", modifier = Modifier.size(30.dp)) }
                        FilledIconButton(onClick = onToggle, modifier = Modifier.size(52.dp)) {
                            Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (playing) "Pause" else "Play", modifier = Modifier.size(30.dp))
                        }
                        IconButton(onClick = onNext) { Icon(Icons.Default.SkipNext, "Next", modifier = Modifier.size(30.dp)) }
                        IconButton(onClick = onRepeat) {
                            Icon(if (repeatMode == Player.REPEAT_MODE_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                                "Repeat", tint = if (repeatMode != Player.REPEAT_MODE_OFF) MaterialTheme.colorScheme.primary else Color(0xFF9BAAC0))
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("SPATIAL AIR", style = MaterialTheme.typography.labelLarge, letterSpacing = 1.sp)
                Spacer(Modifier.weight(1f))
                Text("${spatialAir.toInt()}%", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            Slider(value = spatialAir, onValueChange = onSpatialAir, valueRange = 0f..100f)
            Text("Acoustic Elevation engine", style = MaterialTheme.typography.labelSmall, color = Color(0xFF77879F), modifier = Modifier.align(Alignment.CenterHorizontally))
        }
    }
    if (showCreatePlaylist) AlertDialog(
        onDismissRequest = { showCreatePlaylist = false },
        title = { Text("New playlist") },
        text = { OutlinedTextField(value = newPlaylistName, onValueChange = { newPlaylistName = it }, singleLine = true, label = { Text("Playlist name") }) },
        confirmButton = { TextButton(onClick = { onCreatePlaylist(newPlaylistName); newPlaylistName = ""; showCreatePlaylist = false }) { Text("Create") } },
        dismissButton = { TextButton(onClick = { showCreatePlaylist = false }) { Text("Cancel") } }
    )
    pickerTrack?.let { track -> AlertDialog(
        onDismissRequest = { pickerTrack = null },
        title = { Text("Add to playlist") },
        text = {
            Column {
                playlists.keys.sorted().forEach { name ->
                    TextButton(onClick = { onAddToPlaylist(track, name); pickerTrack = null }, modifier = Modifier.fillMaxWidth()) { Text(name) }
                }
                if (playlists.isEmpty()) Text("Create a playlist from the Playlists tab first.", color = Color(0xFF9BAAC0))
            }
        },
        confirmButton = { TextButton(onClick = { pickerTrack = null }) { Text("Close") } }
    ) }
}

@Composable
private fun TrackArtwork(uri: Uri?, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(initialValue = null, key1 = uri) {
        value = if (uri == null) null else withContext(Dispatchers.IO) {
            try { context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it)?.asImageBitmap() } }
            catch (_: Exception) { null }
        }
    }
    Surface(shape = RoundedCornerShape(10.dp), color = Color(0xFF1B2940), modifier = modifier) {
        if (bitmap != null) Image(bitmap = bitmap!!, contentDescription = "Album artwork", modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.MusicNote, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(25.dp)) }
    }
}

private fun formatTime(milliseconds: Long): String {
    val seconds = (milliseconds.coerceAtLeast(0L) / 1000L)
    return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
