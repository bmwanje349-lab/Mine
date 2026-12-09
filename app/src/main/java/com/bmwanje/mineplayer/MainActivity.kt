package com.bmwanje.mineplayer

import android.Manifest
import android.content.ComponentName
import android.content.ContentUris
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import java.util.Locale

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
    private var playing by mutableStateOf(false)
    private var shuffle by mutableStateOf(false)
    private var repeatMode by mutableIntStateOf(Player.REPEAT_MODE_OFF)
    private var positionMs by mutableLongStateOf(0L)
    private var durationMs by mutableLongStateOf(0L)
    private var spatialAir by mutableFloatStateOf(SpatialAirControl.percent)
    private var searchQuery by mutableStateOf("")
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
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFF9ABEFF), secondary = Color(0xFFB7C9E8),
                background = Color(0xFF090E18), surface = Color(0xFF151E2D)
            )) {
                MinePlayerScreen(
                    tracks = tracks,
                    currentTitle = currentTitle,
                    currentArtist = currentArtist,
                    playing = playing,
                    shuffle = shuffle,
                    repeatMode = repeatMode,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    spatialAir = spatialAir,
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    onPlay = { playTrack(it) },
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

    private fun playTrack(track: Track) {
        val player = controller ?: return
        val index = tracks.indexOfFirst { it.id == track.id }
        if (index < 0) return
        val queue = tracks.map { song ->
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
    tracks: List<Track>, currentTitle: String, currentArtist: String, playing: Boolean,
    shuffle: Boolean, repeatMode: Int, positionMs: Long, durationMs: Long,
    spatialAir: Float, query: String, onQueryChange: (String) -> Unit,
    onPlay: (Track) -> Unit, onToggle: () -> Unit, onPrevious: () -> Unit,
    onNext: () -> Unit, onShuffle: () -> Unit, onRepeat: () -> Unit,
    onSeek: (Float) -> Unit, onSpatialAir: (Float) -> Unit
) {
    var isSeeking by remember { mutableStateOf(false) }
    var seekPreview by remember { mutableFloatStateOf(0f) }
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
            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("YOUR LIBRARY", style = MaterialTheme.typography.labelLarge, letterSpacing = 1.2.sp)
                Spacer(Modifier.weight(1f))
                Text("${filtered.size} ${if (filtered.size == 1) "TRACK" else "TRACKS"}", style = MaterialTheme.typography.labelSmall, color = Color(0xFF8494AC))
            }
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 12.dp)) {
                items(filtered, key = { it.id }) { track ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onPlay(track) }.padding(vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(shape = RoundedCornerShape(10.dp), color = Color(0xFF1B2940), modifier = Modifier.size(42.dp)) {
                            Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.MusicNote, null, tint = MaterialTheme.colorScheme.primary) }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text("${track.artist}  ·  ${track.album}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = Color(0xFF8D9CB2))
                        }
                        Text(formatTime(track.durationMs), style = MaterialTheme.typography.labelSmall, color = Color(0xFF8291A8))
                    }
                    HorizontalDivider(color = Color(0xFF1C293B))
                }
                if (filtered.isEmpty()) {
                    item {
                        Text(
                            if (tracks.isEmpty()) "No music found. Add audio files to your device and refresh the library." else "No matching tracks.",
                            modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
                            color = Color(0xFF9BAAC0), style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }
            Card(
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF151F30))
            ) {
                Column(Modifier.padding(horizontal = 15.dp, vertical = 13.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Surface(shape = RoundedCornerShape(12.dp), color = Color(0xFF223451), modifier = Modifier.size(48.dp)) {
                            Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.MusicNote, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(27.dp)) }
                        }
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
}

private fun formatTime(milliseconds: Long): String {
    val seconds = (milliseconds.coerceAtLeast(0L) / 1000L)
    return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
