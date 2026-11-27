package com.rithwikkr0.soundsync

import android.content.ComponentName
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val scheme = if (isSystemInDarkTheme()) darkColorScheme(primary = Color(0xff9ed5bf))
                else lightColorScheme(primary = Color(0xff28664f))
            MaterialTheme(colorScheme = scheme) { Surface { PlayerScreen() } }
        }
    }

    @Composable private fun PlayerScreen() {
        val library = remember { LocalLibrary(applicationContext) }
        var songs by remember { mutableStateOf(library.load()) }
        var player by remember { mutableStateOf<MediaController?>(null) }
        var message by remember { mutableStateOf("") }
        var importing by remember { mutableStateOf(false) }
        var query by rememberSaveable { mutableStateOf("") }
        var queue by rememberSaveable { mutableStateOf(false) }
        var revision by remember { mutableIntStateOf(0) }
        val scope = rememberCoroutineScope()
        DisposableEffect(Unit) {
            val token = SessionToken(this@MainActivity, ComponentName(this@MainActivity, PlaybackService::class.java))
            val future = MediaController.Builder(this@MainActivity, token).buildAsync()
            var active = true
            val listener = object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) { revision++ }
                override fun onPlayerError(error: PlaybackException) {
                    message = "Cannot play this file. Import it again if it moved."
                }
            }
            future.addListener({
                if (active) runCatching { future.get() }
                    .onSuccess { it.addListener(listener); player = it }
                    .onFailure { message = "Playback service could not connect." }
            }, androidx.core.content.ContextCompat.getMainExecutor(this@MainActivity))
            onDispose {
                active = false
                player?.removeListener(listener)
                MediaController.releaseFuture(future)
            }
        }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) scope.launch {
                importing = true
                val results = withContext(Dispatchers.IO) { uris.map { runCatching { library.import(it) } } }
                songs = (results.mapNotNull { it.getOrNull() } + songs).distinctBy { it.uri }
                library.save(songs)
                val failed = results.count { it.isFailure }
                message = if (failed > 0) "Could not import $failed file(s). Try a local MP3." else ""
                importing = false
            }
        }
        val controller = player
        val playlist = remember(controller, revision) {
            if (controller == null) emptyList() else List(controller.mediaItemCount) { controller.getMediaItemAt(it) }
        }
        Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 20.dp)) {
            Spacer(Modifier.height(20.dp))
            Text(androidx.compose.ui.res.stringResource(R.string.app_name), style = MaterialTheme.typography.labelLarge)
            Text(if (queue) "Play queue" else "Your library", style = MaterialTheme.typography.headlineLarge)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { picker.launch(arrayOf("audio/*")) }, enabled = !importing) {
                    Text(if (importing) "Importing…" else "Import songs")
                }
                TextButton(onClick = { queue = !queue }) { Text(if (queue) "Library" else "Queue (${playlist.size})") }
            }
            if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
            if (!queue) OutlinedTextField(query, { query = it }, label = { Text("Search titles") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            LazyColumn(Modifier.weight(1f)) {
                if (queue) {
                    if (playlist.isEmpty()) item { Text("Add a song from your library.", Modifier.padding(vertical = 16.dp)) }
                    items(playlist.size) { index ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton({ controller?.apply { seekToDefaultPosition(index); prepare(); play() } },
                                Modifier.weight(1f)) { Text(playlist[index].mediaMetadata.title.toString()) }
                            TextButton({ controller?.removeMediaItem(index) }) { Text("Remove") }
                        }
                    }
                } else {
                    val visible = songs.filter { it.title.contains(query, ignoreCase = true) }
                    if (visible.isEmpty()) item { Text(if (songs.isEmpty()) "Import an MP3 to start listening." else "No matching titles.",
                        Modifier.padding(vertical = 16.dp)) }
                    items(visible, key = { it.uri }) { song ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(song.title)
                                if (song.durationMs > 0) Text(time(song.durationMs), style = MaterialTheme.typography.labelMedium)
                            }
                            TextButton({ controller?.apply { setMediaItem(song.mediaItem()); prepare(); play() } },
                                enabled = controller != null) { Text("Play") }
                            TextButton({ controller?.addMediaItem(song.mediaItem()) }, enabled = controller != null) { Text("Queue") }
                        }
                        HorizontalDivider()
                    }
                }
            }
            if (controller != null && playlist.isNotEmpty()) Transport(controller, revision)
        }
    }
}

private fun time(ms: Long) = "%d:%02d".format(ms.coerceAtLeast(0) / 60000, ms.coerceAtLeast(0) / 1000 % 60)

@Composable private fun Transport(player: MediaController, revision: Int) {
    var position by remember { mutableLongStateOf(0) }
    var dragging by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(player, revision) {
        do { position = player.currentPosition; delay(350) } while (player.isPlaying)
    }
    val duration = player.duration.coerceAtLeast(0)
    HorizontalDivider()
    Text(player.currentMediaItem?.mediaMetadata?.title?.toString().orEmpty(), style = MaterialTheme.typography.titleLarge)
    Text("${time(position)} / ${time(duration)}")
    Slider(value = dragging ?: position.coerceIn(0L, duration).toFloat(), onValueChange = { dragging = it },
        valueRange = 0f..duration.coerceAtLeast(1L).toFloat(), enabled = duration > 0,
        onValueChangeFinished = { dragging?.let { player.seekTo(it.toLong()) }; dragging = null })
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton({ player.seekToPreviousMediaItem() }, enabled = player.hasPreviousMediaItem()) { Text("Prev") }
        Button({ if (player.isPlaying) player.pause() else {
            if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition(0)
            player.prepare(); player.play()
        } }) { Text(if (player.isPlaying) "Pause" else "Play") }
        TextButton({ player.seekToNextMediaItem() }, enabled = player.hasNextMediaItem()) { Text("Next") }
    }
    FilterChip(selected = player.shuffleModeEnabled, onClick = { player.shuffleModeEnabled = !player.shuffleModeEnabled },
        label = { Text("Shuffle") })
}
