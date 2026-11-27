package com.rithwikkr0.soundsync.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import com.rithwikkr0.soundsync.R
import com.rithwikkr0.soundsync.data.Song
import com.rithwikkr0.soundsync.session.GroupState
import com.rithwikkr0.soundsync.session.LocalTrack
import com.rithwikkr0.soundsync.session.SongAction

@Composable
fun HostLibraryScreen(vm: SoundViewModel, group: GroupState) {
    var query by rememberSaveable { mutableStateOf("") }
    var byArtist by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var preparing by rememberSaveable { mutableStateOf<String?>(null) }
    val target = preparing
    val playback = if (target == null) null else vm.player.collectAsStateWithLifecycle().value
    val started = target != null && playback?.song?.id == target && playback.playing
    val failed = target?.let { group.localTracks[it]?.failed } == true
    LaunchedEffect(target, started, failed, group.guestQueue) {
        if (target != null) {
            if (!started && !failed && group.guestQueue) delay(30_000)
            preparing = null
        }
    }
    val visible = remember(group.catalog, query, byArtist) {
        val primary: (Song) -> String = if (byArtist) Song::artist else Song::title
        group.catalog.asSequence()
            .filter { it.title.contains(query, true) || it.artist.contains(query, true) || it.album.contains(query, true) }
            .sortedWith(compareBy({ primary(it).lowercase() }, { it.title.lowercase() }))
            .toList()
    }
    group.catalog.find { it.id == selected }?.let { song ->
        AlertDialog(onDismissRequest = { selected = null }, title = { Text(song.title) },
            text = {
                Column {
                    if (!group.guestQueue) Text(stringResource(R.string.queue_controls_disabled))
                    SongAction.entries.forEach { action ->
                        TextButton(
                            onClick = {
                                if (action == SongAction.PLAY) preparing = song.id
                                vm.playback { requestHostSong(song.id, action) }
                                selected = null
                            },
                            enabled = group.guestQueue,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(when (action) {
                                SongAction.PLAY -> R.string.play_now
                                SongAction.NEXT -> R.string.play_next
                                SongAction.ADD -> R.string.add_queue
                            }))
                        }
                    }
                }
            }, confirmButton = { TextButton({ selected = null }) { Text(stringResource(R.string.cancel)) } })
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Text(stringResource(R.string.host_library), style = MaterialTheme.typography.headlineSmall)
            if (preparing != null) {
                Text(stringResource(R.string.preparing_song), style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            OutlinedTextField(query, { query = it }, label = { Text(stringResource(R.string.search_host_library)) },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!byArtist, { byArtist = false }, label = { Text(stringResource(R.string.sort_title)) })
                FilterChip(byArtist, { byArtist = true }, label = { Text(stringResource(R.string.sort_artist)) })
            }
        }
        if (!group.catalogLoaded) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        else if (visible.isEmpty()) item {
            Text(stringResource(if (query.isEmpty()) R.string.host_library_empty else R.string.search_empty))
        }
        items(visible, key = Song::id) { song ->
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable { selected = song.id }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val details = listOf(song.artist, song.album, duration(song.durationMs)).filter(String::isNotBlank)
                    Text(details.joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall)
                }
                TrackStatus(group.localTracks[song.id], catalog = true)
            }
        }
    }
}

@Composable
internal fun TrackStatus(status: LocalTrack?, catalog: Boolean = false) {
    val label = when {
        status?.ready == true -> stringResource(if (catalog) R.string.track_ready else R.string.on_this_phone)
        status?.failed == true -> stringResource(R.string.track_failed)
        status?.percent != null -> stringResource(R.string.track_downloading, status.percent)
        else -> stringResource(if (catalog) R.string.not_on_phone else R.string.track_waiting)
    }
    Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.secondaryContainer) {
        Text(label, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall)
    }
}

