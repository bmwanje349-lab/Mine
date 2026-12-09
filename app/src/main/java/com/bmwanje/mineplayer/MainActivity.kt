package com.bmwanje.mineplayer

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.common.util.UnstableApi

data class Track(val id: Long, val title: String, val artist: String, val uri: Uri)

@UnstableApi
class MineRenderersFactory(context: android.content.Context, private val processor: SpatialAirProcessor) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: android.content.Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean) =
        DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(processor)).build()
}

@UnstableApi
class MainActivity : ComponentActivity() {
    private lateinit var player: ExoPlayer
    private val spatial = SpatialAirProcessor()
    private var tracks by mutableStateOf<List<Track>>(emptyList())
    private var selected by mutableIntStateOf(-1)
    private var air by mutableFloatStateOf(60f)

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) loadTracks()
    }
    private fun requiredPermission() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        player = ExoPlayer.Builder(this, MineRenderersFactory(this, spatial)).build().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            setHandleAudioBecomingNoisy(true)
        }
        if (ContextCompat.checkSelfPermission(this, requiredPermission()) == PackageManager.PERMISSION_GRANTED) loadTracks()
        else permission.launch(requiredPermission())
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().padding(20.dp)) {
                        Text("MINE", style = MaterialTheme.typography.headlineMedium)
                        Text("LOCAL MUSIC PLAYER", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                        Spacer(Modifier.height(18.dp))
                        Text("LIBRARY  ·  ${tracks.size} TRACKS", style = MaterialTheme.typography.titleSmall)
                        LazyColumn(Modifier.weight(1f)) {
                            items(tracks, key = { it.id }) { track ->
                                Row(Modifier.fillMaxWidth().clickable { play(tracks.indexOf(track)) }.padding(vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.MusicNote, null, tint = MaterialTheme.colorScheme.primary)
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(track.title, maxLines = 1)
                                        Text(track.artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary, maxLines = 1)
                                    }
                                    if (selected >= 0 && tracks.getOrNull(selected)?.id == track.id) Text("PLAYING", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }
                                HorizontalDivider()
                            }
                        }
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp)) {
                                Text(tracks.getOrNull(selected)?.title ?: "Choose a song", style = MaterialTheme.typography.titleMedium, maxLines = 1)
                                Text(tracks.getOrNull(selected)?.artist ?: "Your music stays on this device", style = MaterialTheme.typography.bodySmall)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(onClick = { if (tracks.isNotEmpty()) play((selected - 1).coerceAtLeast(0)) }) { Icon(Icons.Default.SkipPrevious, "Previous") }
                                    IconButton(onClick = { if (player.isPlaying) player.pause() else player.play() }) {
                                        Icon(if (player.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, "Play or pause")
                                    }
                                    IconButton(onClick = { if (tracks.isNotEmpty()) play((selected + 1) % tracks.size) }) { Icon(Icons.Default.SkipNext, "Next") }
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("SPATIAL AIR", style = MaterialTheme.typography.labelLarge)
                            Spacer(Modifier.weight(1f))
                            Text("${air.toInt()}%")
                        }
                        Slider(value = air, onValueChange = { air = it; spatial.setSpatialAir(it) }, valueRange = 0f..100f)
                    }
                }
            }
        }
    }

    private fun loadTracks() {
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST)
        val found = mutableListOf<Track>()
        contentResolver.query(collection, projection, "${MediaStore.Audio.Media.IS_MUSIC} != 0", null, "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC")?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            while (c.moveToNext()) {
                val id = c.getLong(idCol)
                found += Track(id, c.getString(titleCol) ?: "Unknown title", c.getString(artistCol)?.takeUnless { it == "<unknown>" } ?: "Unknown artist",
                    Uri.withAppendedPath(collection, id.toString()))
            }
        }
        tracks = found
    }

    private fun play(index: Int) {
        if (index !in tracks.indices) return
        selected = index
        player.setMediaItem(MediaItem.fromUri(tracks[index].uri))
        player.prepare()
        player.play()
    }

    override fun onDestroy() {
        player.release()
        spatial.reset()
        super.onDestroy()
    }
}
