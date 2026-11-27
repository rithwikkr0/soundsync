package com.rithwikkr0.soundsync.playback

import android.app.PendingIntent
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.rithwikkr0.soundsync.MainActivity
import com.rithwikkr0.soundsync.R
import com.rithwikkr0.soundsync.data.Song
import com.rithwikkr0.soundsync.session.GroupSession
import com.rithwikkr0.soundsync.session.GroupTransfer
import com.rithwikkr0.soundsync.session.Role
import com.rithwikkr0.soundsync.session.Invite
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class PlaybackState(
    val queue: List<Song> = emptyList(),
    val song: Song? = null,
    val playing: Boolean = false,
    val waiting: Boolean = false,
    val position: Long = 0,
    val duration: Long = 0,
    val volume: Float = 1f,
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
)

class PlaybackService : MediaSessionService() {
    private lateinit var session: MediaSession
    private lateinit var player: ExoPlayer
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val group by lazy { GroupSession(this, scope, { messages.tryEmit(it) }, ::onRole, ::onRemoteQueue) }
    val groupState get() = group.status
    private var remoteQueue = emptyList<Song>()
    private var remoteShuffle = false
    private var remoteRepeat = RepeatMode.OFF
    private val playback = MutableStateFlow(PlaybackState())
    val state = playback.asStateFlow()
    val messages = kotlinx.coroutines.flow.MutableSharedFlow<Int>(extraBufferCapacity = 8)
    private var originalQueue = emptyList<Song>()
    private var queue = emptyList<Song>()
    private var shuffle = false
    private var repeat = RepeatMode.OFF
    private var current: Song? = null
    private val binder = LocalBinder()

    inner class LocalBinder : Binder() {
        val service get() = this@PlaybackService
    }

    override fun onBind(intent: Intent?): IBinder? =
        if (intent?.action == ACTION_LOCAL) binder else super.onBind(intent)

    override fun onCreate() {
        super.onCreate()
        player = ExoPlayer.Builder(this).build().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            setHandleAudioBecomingNoisy(true)
            addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) {
                    if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) &&
                        player.playbackState == Player.STATE_ENDED
                    ) {
                        nextIndex(index(), queue.size, repeat, automatic = true)?.let { playAt(it) }
                    }
                    publish()
                }

                override fun onPlayerError(error: PlaybackException) {
                    messages.tryEmit(R.string.playback_error)
                }
            })
        }
        val activity = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        session = MediaSession.Builder(this, player).setSessionActivity(activity).build()
        scope.launch {
            while (isActive) {
                if (player.isPlaying) publish()
                delay(250)
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        group.close()
        scope.cancel()
        session.release()
        player.release()
        super.onDestroy()
    }

    private fun index() = queue.indexOfFirst { it.id == current?.id }

    private fun publish() {
        val guest = groupState.value.role == Role.GUEST
        playback.value = PlaybackState(if (guest) remoteQueue else queue, current, player.isPlaying,
            player.playWhenReady && player.playbackState == Player.STATE_BUFFERING,
            player.currentPosition, player.duration.takeIf { it > 0 } ?: current?.durationMs ?: 0,
            player.volume, if (guest) remoteShuffle else shuffle, if (guest) remoteRepeat else repeat)
        group.updateQueue(queue, current?.id, shuffle, repeat)
    }

    fun add(songs: List<Song>, playNow: Boolean = false) {
        if (songs.isEmpty() || !canEdit()) return
        val eligible = songs.filterNot { song -> queue.any { it.id == song.id } }.distinctBy { it.id }
        val newItems = eligible.take((GroupTransfer.MAX_QUEUE - queue.size).coerceAtLeast(0))
        if (newItems.size < eligible.size) messages.tryEmit(R.string.queue_limit)
        originalQueue = originalQueue + newItems
        queue = queue + if (shuffle) newItems.shuffled() else newItems
        if (playNow) playAt(queue.indexOfFirst { it.id == songs.first().id })
        publish()
    }

    fun move(from: Int, to: Int) {
        if (!canEdit()) return
        queue = queue.move(from, to)
        if (!shuffle) originalQueue = queue
        publish()
    }

    fun remove(song: Song) {
        if (!canEdit()) return
        val removeIndex = queue.indexOf(song)
        queue = queue.filterNot { it.id == song.id }
        originalQueue = originalQueue.filterNot { it.id == song.id }
        if (current?.id == song.id) {
            val wasPlaying = player.playWhenReady
            current = null
            player.clearMediaItems()
            val replacement = removeIndex.coerceAtMost(queue.lastIndex)
            if (replacement >= 0) load(queue[replacement], 0, wasPlaying)
        }
        publish()
    }

    fun clear() {
        if (!canEdit()) return
        queue = emptyList()
        originalQueue = emptyList()
        current = null
        player.clearMediaItems()
        publish()
    }

    fun shuffle() {
        if (!canEdit()) return
        shuffle = !shuffle
        queue = if (shuffle) queue.orderedShuffle(current) else originalQueue
        publish()
    }

    fun repeat() {
        if (!canEdit()) return
        repeat = repeat.next()
        publish()
    }

    fun playAt(index: Int) {
        if (!canEdit()) return
        queue.getOrNull(index)?.let { load(it, 0, true) }
    }

    private fun load(song: Song, position: Long, playing: Boolean) {
        current = song
        player.setMediaItem(song.mediaItem(), position)
        player.prepare()
        player.playWhenReady = playing
        publish()
    }

    fun toggle() {
        when {
            player.playWhenReady -> player.pause()
            current == null -> playAt(0)
            player.playbackState == Player.STATE_ENDED -> {
                player.seekTo(0)
                player.play()
            }
            else -> {
                player.prepare()
                player.play()
            }
        }
    }

    fun previous() {
        val index = index()
        if (player.currentPosition > 3000 || index <= 0) seek(0) else playAt(index - 1)
    }

    fun next() {
        nextIndex(index(), queue.size, repeat, automatic = false)?.let { playAt(it) }
    }

    fun seek(position: Long) { player.seekTo(position.coerceIn(0, state.value.duration)) }
    fun volume(value: Float) { player.volume = value.coerceIn(0f, 1f) }

    private fun canEdit(): Boolean {
        if (groupState.value.role != Role.GUEST) return true
        messages.tryEmit(R.string.host_queue_only)
        return false
    }

    private fun onRole(role: Role) {
        if (role == Role.GUEST) {
            player.pause()
            player.clearMediaItems()
            current = null
        }
        if (role == Role.SOLO) remoteQueue = emptyList()
        publish()
    }

    private fun onRemoteQueue(songs: List<Song>, shuffled: Boolean, mode: RepeatMode) {
        remoteQueue = songs
        remoteShuffle = shuffled
        remoteRepeat = mode
        publish()
    }

    fun hostGroup(name: String, capacity: Int, autoDelete: Boolean) = group.host(name, capacity, autoDelete)
    fun joinGroup(invite: Invite, name: String, autoDelete: Boolean) = group.join(invite, name, autoDelete)
    fun endGroup() = group.end()
    fun renewInvite() = group.renew()
    fun sessionAddress(ip: String) = group.selectAddress(ip)
    fun guestControls(allowed: Boolean) = group.allowGuestControls(allowed)

    companion object {
        const val ACTION_LOCAL = "com.rithwikkr0.soundsync.BIND_LOCAL"
    }
}

