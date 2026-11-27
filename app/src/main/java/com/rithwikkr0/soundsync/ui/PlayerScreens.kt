package com.rithwikkr0.soundsync.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.SubcomposeAsyncImage
import com.rithwikkr0.soundsync.R
import com.rithwikkr0.soundsync.data.Song
import com.rithwikkr0.soundsync.playback.PlaybackState
import com.rithwikkr0.soundsync.playback.RepeatMode
import com.rithwikkr0.soundsync.session.GroupState
import com.rithwikkr0.soundsync.session.LocalTrack
import com.rithwikkr0.soundsync.session.Role
import java.util.Locale

@Composable
fun Hero(title: Int, body: Int, icon: ImageVector) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp))
        .background(Brush.horizontalGradient(listOf(colors.primaryContainer, colors.surfaceContainer)))
        .padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.headlineMedium, color = colors.onPrimaryContainer)
            Text(stringResource(body), style = MaterialTheme.typography.bodyMedium, color = colors.onPrimaryContainer)
        }
        Spacer(Modifier.width(12.dp))
        Icon(icon, null, Modifier.size(42.dp), tint = colors.primary)
    }
}

@Composable
fun EmptyState(icon: ImageVector, title: Int, body: Int, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(vertical = 28.dp, horizontal = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(icon, null, Modifier.size(38.dp), tint = MaterialTheme.colorScheme.primary)
        Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(body), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private enum class LibrarySort(val label: Int) {
    TITLE(R.string.sort_title), ARTIST(R.string.sort_artist), RECENT(R.string.sort_recent)
}

@Composable
fun LibraryScreen(vm: SoundViewModel, mediaAllowed: Boolean, ask: () -> Unit, import: () -> Unit) {
    val catalog by vm.librarySongs.collectAsStateWithLifecycle()
    val loading by vm.loadingLibrary.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(LibrarySort.TITLE.name) }
    var selected by rememberSaveable(stateSaver = androidx.compose.runtime.saveable.listSaver(
        save = { it }, restore = { it.toList() }
    )) { mutableStateOf<List<String>>(emptyList()) }
    var sorting by remember { mutableStateOf(false) }
    val songs = remember(catalog, query, sort) {
        val filtered = catalog.filter { song ->
            listOf(song.title, song.artist, song.album).any { it.contains(query.trim(), ignoreCase = true) }
        }
        when (LibrarySort.valueOf(sort)) {
            LibrarySort.TITLE -> filtered.sortedBy { it.title.lowercase() }
            LibrarySort.ARTIST -> filtered.sortedWith(compareBy({ it.artist.lowercase() }, { it.title.lowercase() }))
            LibrarySort.RECENT -> filtered.sortedByDescending { it.added }
        }
    }
    fun submit(play: Boolean) {
        val selection = songs.filter { it.id in selected } + catalog.filter { song ->
            song.id in selected && songs.none { it.id == song.id }
        }
        vm.playback { add(selection, play) }
        selected = emptyList()
    }
    fun select(song: Song) {
        selected = if (song.id in selected) selected - song.id else selected + song.id
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Hero(R.string.library, R.string.library_copy, Icons.Rounded.LibraryMusic)
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(query, { query = it }, Modifier.weight(1f),
                    label = { Text(stringResource(R.string.search_music)) }, singleLine = true,
                    leadingIcon = { Icon(Icons.Rounded.Search, null) })
                Box {
                    IconButton({ sorting = true }) { Icon(Icons.AutoMirrored.Rounded.Sort, stringResource(R.string.sort)) }
                    DropdownMenu(sorting, { sorting = false }) {
                        LibrarySort.entries.forEach { option ->
                            DropdownMenuItem(text = { Text(stringResource(option.label)) }, onClick = {
                                sort = option.name
                                sorting = false
                            })
                        }
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(import, Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Add, null)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.import_files))
                }
                if (!mediaAllowed) TextButton(ask, Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.allow_audio))
                }
            }
        }
        if (selected.isNotEmpty()) item {
            Card {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Text(pluralStringResource(R.plurals.selected_count, selected.size, selected.size), style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button({ submit(false) }) { Text(stringResource(R.string.add_queue)) }
                        OutlinedButton({ submit(true) }) { Text(stringResource(R.string.play_now)) }
                    }
                }
            }
        }
        if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (!loading && songs.isEmpty()) item {
            EmptyState(Icons.Rounded.MusicNote,
                if (query.isBlank()) R.string.library_empty else R.string.search_empty,
                if (query.isBlank()) R.string.library_empty_copy else R.string.search_empty_copy)
        }
        items(songs, key = { it.id }) { song ->
            SongRow(song, selected = song.id in selected, onClick = { select(song) }) {
                IconButton({ vm.playback { add(listOf(song), true) } }) {
                    Icon(Icons.Rounded.PlayArrow, stringResource(R.string.play_now))
                }
            }
        }
    }
}

@Composable
fun QueueScreen(vm: SoundViewModel, playback: PlaybackState, group: GroupState) {
    val guest = group.role == Role.GUEST
    val editable = !guest || group.guestQueue
    val list = rememberLazyListState()
    var dragged by remember { mutableStateOf<String?>(null) }
    var hovering by remember { mutableStateOf<String?>(null) }
    var clear by rememberSaveable { mutableStateOf(false) }
    if (clear) AlertDialog(onDismissRequest = { clear = false },
        title = { Text(stringResource(R.string.clear_queue)) },
        text = { Text(stringResource(R.string.clear_queue_copy)) },
        confirmButton = { TextButton({ vm.playback { clear() }; clear = false }) { Text(stringResource(R.string.clear)) } },
        dismissButton = { TextButton({ clear = false }) { Text(stringResource(R.string.cancel)) } })
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!editable) item { Text(stringResource(R.string.queue_controls_disabled)) }
        item { Hero(R.string.queue, R.string.queue_copy, Icons.AutoMirrored.Rounded.QueueMusic) }
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(playback.shuffle, { vm.playback { shuffle() } },
                    { Text(stringResource(R.string.shuffle)) }, enabled = !guest, leadingIcon = { Icon(Icons.Rounded.Shuffle, null) })
                FilterChip(playback.repeat != RepeatMode.OFF, { vm.playback { repeat() } },
                    { Text(stringResource(playback.repeat.label())) }, enabled = !guest)
                Spacer(Modifier.weight(1f))
                TextButton({ clear = true }, enabled = !guest && playback.queue.isNotEmpty()) { Text(stringResource(R.string.clear)) }
            }
        }
        if (playback.queue.isEmpty()) item {
            EmptyState(Icons.AutoMirrored.Rounded.QueueMusic, R.string.queue_empty, R.string.queue_empty_copy)
        }
        itemsIndexed(playback.queue, key = { _, song -> song.id }) { index, song ->
            var menu by remember { mutableStateOf(false) }
            SongRow(song, playback.song?.id == song.id || song.id == hovering,
                { vm.playback { playAt(index) } }, enabled = editable, status = {
                    TrackStatus(if (guest) group.localTracks[song.id] else LocalTrack(ready = true))
                }) {
                val reorderDescription = stringResource(R.string.drag_reorder, song.title)
                Icon(Icons.Rounded.DragHandle, reorderDescription,
                    Modifier.size(48.dp).padding(11.dp).pointerInput(song.id, editable) {
                        if (!editable) return@pointerInput
                        var y = 0f
                        var target: String? = null
                        var after = false
                        var origin = -1
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                val row = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == song.id }
                                y = (row?.let { it.offset + it.size / 2 } ?: 0).toFloat()
                                origin = row?.index ?: -1
                                dragged = song.id
                                hovering = null
                                target = null
                            },
                            onDrag = { change, amount ->
                                change.consume()
                                y += amount.y
                                val row = list.layoutInfo.visibleItemsInfo.firstOrNull {
                                    it.key is String && it.key != dragged && y >= it.offset && y < it.offset + it.size
                                }
                                if (row != null) {
                                    target = row.key as? String
                                    after = row.index > origin
                                    hovering = target
                                }
                            },
                            onDragCancel = { dragged = null; hovering = null },
                            onDragEnd = {
                                target?.let { vm.playback { moveBetween(song.id, it, after) } }
                                dragged = null
                                hovering = null
                            },
                        )
                    }, tint = if (editable) MaterialTheme.colorScheme.onSurfaceVariant else
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f))
                Box {
                    IconButton({ menu = true }, enabled = editable) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.queue_actions)) }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.move_up)) },
                            onClick = { vm.playback { move(index, index - 1) }; menu = false }, enabled = index > 0)
                        DropdownMenuItem(text = { Text(stringResource(R.string.move_down)) },
                            onClick = { vm.playback { move(index, index + 1) }; menu = false }, enabled = index < playback.queue.lastIndex)
                        DropdownMenuItem(text = { Text(stringResource(R.string.remove)) },
                            onClick = { vm.playback { remove(song) }; menu = false })
                    }
                }
            }
        }
    }
}

@Composable
private fun SongRow(song: Song, selected: Boolean, onClick: () -> Unit, enabled: Boolean = true,
    status: @Composable () -> Unit = {}, actions: @Composable RowScope.() -> Unit) {
    val color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(color).clickable(enabled = enabled, onClick = onClick)
        .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Artwork(song, Modifier.size(48.dp))
        Column(Modifier.weight(1f).padding(horizontal = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(song.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val subtitle = listOf(song.artist.ifBlank { stringResource(R.string.unknown_artist) },
                duration(song.durationMs)).joinToString("  ·  ")
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            status()
        }
        actions()
    }
}

@Composable
fun Artwork(song: Song?, modifier: Modifier) {
    val shape = RoundedCornerShape(14.dp)
    if (song?.art != null) {
        SubcomposeAsyncImage(song.art, stringResource(R.string.album_art), modifier.clip(shape),
            contentScale = ContentScale.Crop, error = { WaveArt(Modifier.fillMaxSize()) },
            loading = { WaveArt(Modifier.fillMaxSize()) })
    } else WaveArt(modifier.clip(shape))
}

@Composable
private fun WaveArt(modifier: Modifier) {
    val tint = MaterialTheme.colorScheme.primary
    val background = MaterialTheme.colorScheme.primaryContainer
    val accent = MaterialTheme.colorScheme.secondary
    val wave = listOf(0.18f, 0.30f, 0.43f, 0.28f, 0.62f, 0.8f, 0.52f, 0.34f, 0.57f, 0.41f, 0.23f)
    Canvas(modifier.background(Brush.linearGradient(listOf(background, MaterialTheme.colorScheme.surfaceContainerHigh)))) {
        val stroke = size.width / 27
        wave.forEachIndexed { i, height ->
            val x = size.width * (0.14f + i * 0.072f)
            val extent = height * size.height * 0.34f
            drawLine(if (i > 6) accent else tint, Offset(x, center.y - extent), Offset(x, center.y + extent),
                stroke, StrokeCap.Round)
        }
    }
}

@Composable
fun MiniPlayer(state: PlaybackState, open: () -> Unit, canControl: Boolean, toggle: () -> Unit) {
    val song = state.song ?: return
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh).clickable(onClick = open)
        .padding(start = 14.dp, end = 8.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Artwork(song, Modifier.size(40.dp))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(song.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(song.artist.ifBlank { stringResource(R.string.unknown_artist) }, style = MaterialTheme.typography.bodySmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(toggle, enabled = canControl) {
            Icon(if (state.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                stringResource(if (state.playing) R.string.pause else R.string.play))
        }
    }
}

@Composable
fun NowPlaying(vm: SoundViewModel, state: PlaybackState, group: GroupState, back: () -> Unit, extra: @Composable () -> Unit = {}) {
    val guest = group.role == Role.GUEST
    val canControl = !guest || group.guestPlayback
    var dragging by remember(state.song?.id) { mutableStateOf<Float?>(null) }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
        .verticalScroll(rememberScrollState()).padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) }
            Text(stringResource(R.string.now_playing), style = MaterialTheme.typography.titleMedium)
        }
        Artwork(state.song, Modifier.widthIn(max = 360.dp).fillMaxWidth().aspectRatio(1f))
        Text(state.song?.title ?: stringResource(R.string.queue_empty), style = MaterialTheme.typography.headlineMedium)
        state.song?.let {
            Text(it.artist.ifBlank { stringResource(R.string.unknown_artist) }, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (state.waiting) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (!canControl) Text(stringResource(R.string.playback_controls_disabled), style = MaterialTheme.typography.bodySmall)
        Slider(dragging ?: state.position.coerceIn(0, state.duration).toFloat(), { dragging = it },
            Modifier.widthIn(max = 560.dp).fillMaxWidth(), enabled = canControl && state.duration > 0,
            valueRange = 0f..state.duration.coerceAtLeast(1).toFloat(), onValueChangeFinished = {
                dragging?.let { position -> vm.playback { seek(position.toLong()) } }
                dragging = null
            })
        Row(Modifier.widthIn(max = 560.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(duration(dragging?.toLong() ?: state.position))
            Text(duration(state.duration))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton({ vm.playback { shuffle() } }, enabled = !guest) {
                Icon(Icons.Rounded.Shuffle, stringResource(R.string.shuffle),
                    tint = if (state.shuffle) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton({ vm.playback { previous() } }, enabled = canControl) { Icon(Icons.Rounded.SkipPrevious, stringResource(R.string.previous)) }
            FilledIconButton({ vm.playback { toggle() } }, Modifier.size(66.dp), enabled = state.queue.isNotEmpty() && (canControl || group.resume)) {
                Icon(if (state.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    stringResource(if (state.playing) R.string.pause else R.string.play), Modifier.size(32.dp))
            }
            IconButton({ vm.playback { next() } }, enabled = canControl) { Icon(Icons.Rounded.SkipNext, stringResource(R.string.next)) }
            IconButton({ vm.playback { repeat() } }, enabled = !guest) {
                Icon(if (state.repeat == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                    stringResource(state.repeat.label()), tint = if (state.repeat == RepeatMode.OFF)
                        MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
            }
        }
        Row(Modifier.widthIn(max = 560.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Rounded.VolumeUp, stringResource(R.string.local_volume))
            Slider(state.volume, { volume -> vm.playback { volume(volume) } }, Modifier.weight(1f).padding(horizontal = 12.dp))
        }
        extra()
    }
}

private fun RepeatMode.label() = when (this) {
    RepeatMode.OFF -> R.string.repeat_off
    RepeatMode.ALL -> R.string.repeat_all
    RepeatMode.ONE -> R.string.repeat_one
}

internal fun duration(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return String.format(Locale.getDefault(), "%d:%02d", seconds / 60, seconds % 60)
}

