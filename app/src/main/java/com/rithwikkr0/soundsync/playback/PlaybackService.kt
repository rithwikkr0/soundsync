package com.rithwikkr0.soundsync.playback

import android.Manifest
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.rithwikkr0.soundsync.MainActivity
import com.rithwikkr0.soundsync.R
import com.rithwikkr0.soundsync.data.SettingsStore
import com.rithwikkr0.soundsync.data.Song
import com.rithwikkr0.soundsync.session.CorrectionRecord
import com.rithwikkr0.soundsync.session.GroupSession
import com.rithwikkr0.soundsync.session.GroupTransfer
import com.rithwikkr0.soundsync.session.Invite
import com.rithwikkr0.soundsync.session.MessageType
import com.rithwikkr0.soundsync.session.Role
import com.rithwikkr0.soundsync.sync.CALIBRATION_ID
import com.rithwikkr0.soundsync.sync.Correction
import com.rithwikkr0.soundsync.sync.DriftController
import com.rithwikkr0.soundsync.sync.MILLIS
import com.rithwikkr0.soundsync.sync.PlaybackDeadline
import com.rithwikkr0.soundsync.sync.Timeline
import com.rithwikkr0.soundsync.sync.calibrationSong
import com.rithwikkr0.soundsync.sync.plan
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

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

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private lateinit var session: MediaSession
    private lateinit var player: ExoPlayer
    private lateinit var mediaCommands: SessionPlayer
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val playback = MutableStateFlow(PlaybackState())
    val state = playback.asStateFlow()
    val messages = MutableSharedFlow<Int>(extraBufferCapacity = 8)
    private val deadline = PlaybackDeadline()
    private val drift = DriftController()
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val settings by lazy { SettingsStore(applicationContext) }
    private val click by lazy { calibrationSong(this) }
    private val group by lazy {
        GroupSession(this, scope, { messages.tryEmit(it) }, ::onRole, ::onRemoteQueue,
            ::schedule, ::pauseLocal, { click }, ::handleGuest)
    }
    val groupState get() = group.status
    private val role get() = group.status.value.role
    private var previousRole = Role.SOLO
    private var scheduled = false
    private var upcoming: String? = null
    private var anchor: Timeline? = null
    private var correctionAt = 0L
    private var timingDevice = "manual"
    private var timingJob: Job? = null
    private var calibrationReturn: Timeline? = null
    private var originalQueue = emptyList<Song>()
    private var queue = emptyList<Song>()
    private var shuffle = false
    private var repeat = RepeatMode.OFF
    private var remoteQueue = emptyList<Song>()
    private var remoteShuffle = false
    private var remoteRepeat = RepeatMode.OFF
    private var current: Song? = null
    private val binder = LocalBinder()

    inner class LocalBinder : Binder() {
        val service get() = this@PlaybackService
    }

    override fun onBind(intent: Intent?): IBinder? =
        if (intent?.action == ACTION_LOCAL) binder else super.onBind(intent)

    private val deviceChanges = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) { refreshTiming() }
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) { refreshTiming() }
    }

    override fun onCreate() {
        super.onCreate()
        player = ExoPlayer.Builder(this).build().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            setHandleAudioBecomingNoisy(true)
            setPauseAtEndOfMediaItems(true)
            setPreloadConfiguration(ExoPlayer.PreloadConfiguration(4_000_000))
            addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) {
                    if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) &&
                        player.playbackState == Player.STATE_ENDED
                    ) trackEnded()
                    publish()
                }

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (!playWhenReady && reason in listOf(
                            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY,
                            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS,
                        )
                    ) interrupted()
                }

                override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                    if (role == Role.GUEST && playbackSuppressionReason ==
                        Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
                    ) group.interrupted()
                }

                override fun onPlayerError(error: PlaybackException) {
                    messages.tryEmit(R.string.playback_error)
                }
            })
        }
        mediaCommands = SessionPlayer(player)
        val activity = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        session = MediaSession.Builder(this, mediaCommands).setSessionActivity(activity).build()
        audio.registerAudioDeviceCallback(deviceChanges, Handler(Looper.getMainLooper()))
        refreshTiming()
        scope.launch {
            while (isActive) {
                if (player.isPlaying || role != Role.SOLO) {
                    val now = SystemClock.elapsedRealtimeNanos()
                    advanceEarly(now)
                    if (now - correctionAt >= 1_000 * MILLIS) {
                        correctionAt = now
                        correctDrift(now)
                    }
                    publish()
                }
                delay(200)
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        audio.unregisterAudioDeviceCallback(deviceChanges)
        group.close()
        deadline.close()
        scope.cancel()
        session.release()
        player.release()
        super.onDestroy()
    }

    private fun index() = queue.indexOfFirst { it.id == current?.id }

    private fun publish() {
        val guest = role == Role.GUEST
        playback.value = PlaybackState(if (guest) remoteQueue else queue, current, player.isPlaying,
            group.status.value.waiting || (player.playWhenReady && player.playbackState == Player.STATE_BUFFERING),
            player.currentPosition.coerceAtLeast(0), player.duration.takeIf { it > 0 } ?: current?.durationMs ?: 0,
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
        publish()
        if (playNow) playAt(queue.indexOfFirst { it.id == songs.first().id })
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
        if (role == Role.HOST && group.activeTimeline?.id == song.id) group.stopPlayback()
        if (current?.id == song.id) {
            val wasPlaying = player.playWhenReady
            current = null
            player.clearMediaItems()
            val replacement = removeIndex.coerceAtMost(queue.lastIndex)
            if (replacement >= 0) {
                publish()
                playSong(queue[replacement], MessageType.NEXT, playing = wasPlaying)
            }
        }
        publish()
    }

    fun clear() {
        if (!canEdit()) return
        queue = emptyList()
        originalQueue = emptyList()
        if (role == Role.HOST) group.stopPlayback()
        pauseLocal()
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
        if (role == Role.GUEST) {
            remoteQueue.getOrNull(index)?.let { group.request(MessageType.PLAY, it.id) }
            return
        }
        queue.getOrNull(index)?.let { playSong(it, MessageType.PLAY) }
    }

    private fun playSong(song: Song, type: MessageType, position: Long = 0, playing: Boolean = true) {
        if (role == Role.HOST) {
            upcoming = null
            val clamped = position.coerceAtMost(song.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
            group.hostTransport(type, song, clamped, playing)
        } else load(song, position, playing)
    }

    private fun load(song: Song, position: Long, playing: Boolean) {
        player.pause()
        current = song
        player.setMediaItem(song.mediaItem(), position)
        player.prepare()
        player.playWhenReady = playing
        publish()
    }

    private fun schedule(value: Timeline, song: Song, offset: Long) {
        val now = SystemClock.elapsedRealtimeNanos()
        val timing = group.status.value.timingMs
        val duration = song.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE
        val plan = value.plan(now, offset, timing, 180 * MILLIS, duration)
        scheduled = true
        if (current?.id != song.id) {
            if (player.isPlaying) {
                if (player.mediaItemCount > 1) player.removeMediaItems(1, player.mediaItemCount)
                player.addMediaItem(song.mediaItem())
            } else load(song, plan.position, false)
        } else if (value.playing && !player.isPlaying) {
            player.seekTo(plan.position)
            player.prepare()
        }
        deadline.submit(plan.time) {
            scheduled = false
            upcoming = null
            drift.reset()
            player.playbackParameters = PlaybackParameters.DEFAULT
            if (current?.id != song.id) {
                val prepared = player.mediaItemCount > 1 && player.getMediaItemAt(1).mediaId == song.id
                if (prepared) {
                    current = song
                    player.seekTo(1, plan.position)
                    player.removeMediaItem(0)
                    player.prepare()
                    player.playWhenReady = value.playing
                } else load(song, plan.position, value.playing)
            } else {
                if (abs(player.currentPosition - plan.position) > 16 || player.playbackState == Player.STATE_ENDED) {
                    player.seekTo(plan.position)
                }
                player.prepare()
                player.playWhenReady = value.playing
            }
            anchor = value
            if (value.playing) group.trackPlaying(song.id)
            publish()
        }
        publish()
    }

    private fun advanceEarly(now: Long) {
        val currentAnchor = anchor ?: return
        if (role != Role.HOST || !player.isPlaying || scheduled || upcoming != null || !currentAnchor.playing) return
        val current = current ?: return
        val duration = state.value.duration
        if (duration <= 0) return
        val remaining = duration - currentAnchor.positionAt(now, 0, 0)
        if (remaining !in 180..580) return
        val next = if (current.id == CALIBRATION_ID) current else {
            val index = nextIndex(index(), queue.size, repeat, automatic = true) ?: return
            queue[index]
        }
        upcoming = next.id
        group.hostTransport(MessageType.NEXT, next, 0, true, now + remaining * MILLIS)
    }

    private fun trackEnded() {
        if (scheduled || upcoming != null) return
        when (role) {
            Role.GUEST -> Unit
            Role.HOST -> if (current?.id == CALIBRATION_ID) playSong(click, MessageType.NEXT)
                else {
                    val next = nextIndex(index(), queue.size, repeat, automatic = true)
                    if (next != null) playSong(queue[next], MessageType.NEXT)
                    else {
                        val song = current
                        if (song != null && group.activeTimeline?.playing == true) {
                            group.hostTransport(MessageType.PAUSE, song, state.value.duration, false)
                        }
                    }
                }
            Role.SOLO -> nextIndex(index(), queue.size, repeat, automatic = true)?.let(::playAt)
        }
    }

    private fun correctDrift(now: Long) {
        if (role == Role.SOLO) return
        val latest = anchor
        val buffering = player.playbackState == Player.STATE_BUFFERING || group.status.value.waiting
        if (latest == null || !latest.playing || !player.isPlaying || scheduled ||
            latest.id != current?.id || group.status.value.resume
        ) {
            group.record(null, buffering, null)
            return
        }
        val expected = latest.positionAt(now, group.offset, group.status.value.timingMs)
            .coerceAtMost(state.value.duration.takeIf { it > 0 } ?: Long.MAX_VALUE)
        val actual = player.currentPosition
        val correction = when (val action = drift.correct(actual, expected, now)) {
            Correction.None -> null
            is Correction.Speed -> {
                player.playbackParameters = PlaybackParameters(action.multiplier, 1f)
                CorrectionRecord(R.string.correction_speed, ((action.multiplier - 1f) * 10_000).toLong())
            }
            is Correction.Seek -> {
                player.playbackParameters = PlaybackParameters.DEFAULT
                player.seekTo(action.position)
                CorrectionRecord(R.string.correction_seek, expected - actual)
            }
        }
        group.record(actual - expected, buffering, correction)
    }

    fun toggle() {
        if (role == Role.GUEST && group.status.value.resume) {
            group.resume()
        } else {
            val playing = if (role == Role.SOLO) player.playWhenReady else
                group.activeTimeline?.playing == true || group.status.value.waiting
            setPlaying(!playing)
        }
    }

    private fun setPlaying(playing: Boolean) {
        if (role == Role.GUEST) {
            group.request(if (playing) MessageType.PLAY else MessageType.PAUSE)
            return
        }
        if (playing && current == null) {
            playAt(0)
            return
        }
        val song = current ?: return
        val ended = player.playbackState == Player.STATE_ENDED
        if (role == Role.HOST) {
            val pos = if (ended && playing) 0L else authoritativePosition(song)
            playSong(song, if (playing) MessageType.PLAY else MessageType.PAUSE, pos, playing)
        } else if (!playing) player.pause()
        else {
            if (ended) player.seekTo(0)
            player.prepare()
            player.play()
        }
    }

    fun previous() {
        if (role == Role.GUEST) return group.request(MessageType.PREV)
        val index = index()
        if (player.currentPosition > 3000 || index <= 0) seek(0)
        else playSong(queue[index - 1], MessageType.PREV)
    }

    fun next() {
        if (role == Role.GUEST) return group.request(MessageType.NEXT)
        nextIndex(index(), queue.size, repeat, automatic = false)?.let { playSong(queue[it], MessageType.NEXT) }
    }

    fun seek(position: Long) {
        if (role == Role.GUEST) return group.request(MessageType.SEEK, position = position)
        val value = position.coerceIn(0, state.value.duration)
        if (role == Role.HOST) current?.let { playSong(it, MessageType.SEEK, value, player.playWhenReady) }
        else player.seekTo(value)
    }

    fun volume(value: Float) { player.volume = value.coerceIn(0f, 1f) }

    fun startWithoutWaiting() = group.publishPending()

    private fun handleGuest(type: MessageType, id: String?, position: Long) {
        when (type) {
            MessageType.PLAY -> if (id == null) setPlaying(true)
                else queue.find { it.id == id }?.let { playSong(it, MessageType.PLAY) }
            MessageType.PAUSE -> setPlaying(false)
            MessageType.SEEK -> seek(position)
            MessageType.NEXT -> next()
            MessageType.PREV -> previous()
            else -> Unit
        }
    }

    private fun authoritativePosition(song: Song): Long = group.activeTimeline?.takeIf { it.id == song.id }
        ?.positionAt(SystemClock.elapsedRealtimeNanos(), 0, 0)?.coerceAtMost(state.value.duration)
        ?: player.currentPosition.coerceAtLeast(0)

    private fun pauseLocal() {
        deadline.cancel()
        scheduled = false
        upcoming = null
        anchor = null
        drift.reset()
        player.playbackParameters = PlaybackParameters.DEFAULT
        player.pause()
    }

    private fun interrupted() {
        when (role) {
            Role.GUEST -> group.interrupted()
            Role.HOST -> if (group.activeTimeline?.playing == true) setPlaying(false)
            Role.SOLO -> Unit
        }
    }

    fun resumeListening() = group.resume()

    private fun canEdit(): Boolean {
        if (role != Role.GUEST) return true
        messages.tryEmit(R.string.host_queue_only)
        return false
    }

    private fun onRole(role: Role) {
        if (role == Role.GUEST && previousRole != Role.GUEST) {
            pauseLocal()
            player.clearMediaItems()
            current = null
        }
        if (role == Role.SOLO && previousRole != Role.SOLO) {
            pauseLocal()
            remoteQueue = emptyList()
            if (previousRole == Role.GUEST || current?.id == CALIBRATION_ID) {
                current = null
                player.clearMediaItems()
            }
            calibrationReturn = null
        }
        previousRole = role
        publish()
        if (role == Role.HOST && group.activeTimeline == null && current != null && player.isPlaying) {
            playSong(checkNotNull(current), MessageType.PLAY, player.currentPosition)
        }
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

    fun calibration(enabled: Boolean) {
        if (role != Role.HOST) return
        if (enabled) {
            val previous = group.activeTimeline
            calibrationReturn = previous?.copy(position = current?.let(::authoritativePosition) ?: 0)
            playSong(click, MessageType.PLAY)
        } else {
            val previous = calibrationReturn
            calibrationReturn = null
            val song = queue.find { it.id == previous?.id }
            if (previous == null || song == null) {
                group.stopPlayback()
                current = null
                player.clearMediaItems()
            } else playSong(song, MessageType.PLAY, previous.position, previous.playing)
        }
    }

    fun refreshTiming() {
        val allowed = Build.VERSION.SDK_INT < 31 ||
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        val output = if (allowed) audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                (Build.VERSION.SDK_INT >= 31 && (it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER))
        } else null
        val raw = output?.let { device ->
            val address = if (Build.VERSION.SDK_INT >= 28) device.address else ""
            address.ifEmpty { device.productName.toString() }
        }
        timingDevice = raw?.let { java.util.UUID.nameUUIDFromBytes(it.toByteArray()).toString() } ?: "manual"
        timingJob?.cancel()
        timingJob = scope.launch {
            val value = settings.timing(timingDevice).first()
            group.timing(value)
        }
    }

    fun nudge(amount: Int) {
        val device = timingDevice
        val value = (group.status.value.timingMs + amount).coerceIn(-500, 500)
        group.timing(value)
        scope.launch { settings.setTiming(device, value) }
    }

    private inner class SessionPlayer(delegate: ExoPlayer) : ForwardingSimpleBasePlayer(delegate) {
        override fun getState(): SimpleBasePlayer.State {
            val original = super.getState()
            val commands = original.availableCommands.buildUpon().addAll(
                Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            ).build()
            return original.buildUpon().setAvailableCommands(commands).build()
        }

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            if (playWhenReady && role == Role.GUEST && group.status.value.resume) group.resume()
            else setPlaying(playWhenReady)
            return Futures.immediateVoidFuture()
        }

        override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
            when (seekCommand) {
                Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> this@PlaybackService.next()
                Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> this@PlaybackService.previous()
                else -> this@PlaybackService.seek(positionMs)
            }
            return Futures.immediateVoidFuture()
        }

        override fun handleStop(): ListenableFuture<*> {
            setPlaying(false)
            return Futures.immediateVoidFuture()
        }
    }

    companion object {
        const val ACTION_LOCAL = "com.rithwikkr0.soundsync.BIND_LOCAL"
    }
}

