package com.rithwikkr0.soundsync.ui

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.IBinder
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.rithwikkr0.soundsync.R
import com.rithwikkr0.soundsync.data.Library
import com.rithwikkr0.soundsync.data.Settings
import com.rithwikkr0.soundsync.data.SettingsStore
import com.rithwikkr0.soundsync.data.Song
import com.rithwikkr0.soundsync.playback.PlaybackService
import com.rithwikkr0.soundsync.playback.PlaybackState
import com.rithwikkr0.soundsync.session.CacheUsage
import com.rithwikkr0.soundsync.session.GroupState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@OptIn(ExperimentalCoroutinesApi::class)
class SoundViewModel(private val app: Application) : AndroidViewModel(app) {
    private val library = Library(app)
    private val store = SettingsStore(app)
    private val libraryLock = Mutex()
    private val service = MutableStateFlow<PlaybackService?>(null)
    private val songs = MutableStateFlow<List<Song>>(emptyList())
    private val loading = MutableStateFlow(true)
    val librarySongs = songs.asStateFlow()
    val loadingLibrary = loading.asStateFlow()
    val settings = store.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val player = service.flatMapLatest { it?.state ?: flowOf(PlaybackState()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, PlaybackState())
    val group = service.flatMapLatest { it?.groupState ?: flowOf(GroupState()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, GroupState())
    val cache = service.flatMapLatest { it?.cacheState ?: flowOf(CacheUsage()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, CacheUsage())
    private val together = MutableStateFlow(false)
    val showTogether = together.asStateFlow()
    private val invite = MutableStateFlow<String?>(null)
    val incomingInvite = invite.asStateFlow()
    val messages = MutableSharedFlow<Pair<Int, List<Any>>>(extraBufferCapacity = 12)

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service.value = (binder as PlaybackService.LocalBinder).service
        }

        override fun onServiceDisconnected(name: ComponentName) { service.value = null }
    }
    private val bound = app.bindService(Intent(app, PlaybackService::class.java)
        .setAction(PlaybackService.ACTION_LOCAL), connection, Context.BIND_AUTO_CREATE)

    init {
        viewModelScope.launch {
            service.flatMapLatest { it?.messages ?: emptyFlow() }.collect { message(it) }
        }
    }

    fun openTogether() { together.value = true }
    fun consumeTogether() { together.value = false }
    fun openInvite(raw: String) { invite.value = raw }
    fun consumeInvite() { invite.value = null }

    fun message(id: Int, vararg arguments: Any) {
        messages.tryEmit(id to arguments.toList())
    }

    fun refresh(mediaAllowed: Boolean) {
        viewModelScope.launch {
            libraryLock.withLock { loadLibrary(mediaAllowed) }
        }
    }

    fun import(uris: List<Uri>, mediaAllowed: Boolean) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            libraryLock.withLock {
                loading.value = true
                runCatching { withContext(Dispatchers.IO) { library.import(uris) } }
                    .onSuccess { if (it > 0) message(R.string.import_error, it) }
                    .onFailure { message(R.string.library_error) }
                loadLibrary(mediaAllowed)
            }
        }
    }

    private suspend fun loadLibrary(mediaAllowed: Boolean) {
        loading.value = true
        runCatching { withContext(Dispatchers.IO) { library.songs(mediaAllowed) } }
            .onSuccess { songs.value = it }
            .onFailure { message(R.string.library_error) }
        loading.value = false
    }

    fun saveSettings(update: (Settings) -> Settings) {
        viewModelScope.launch { store.update(update) }
    }

    fun diagnosticsText() = service.value?.diagnosticsText()

    fun playback(action: PlaybackService.() -> Unit) {
        service.value?.action() ?: message(R.string.service_unavailable)
    }

    override fun onCleared() {
        if (bound) app.unbindService(connection)
    }
}

