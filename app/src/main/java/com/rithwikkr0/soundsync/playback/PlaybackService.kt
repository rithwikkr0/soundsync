package com.rithwikkr0.soundsync.playback

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.pm.ServiceInfo
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioFocusRequest
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.rithwikkr0.soundsync.MainActivity
import com.rithwikkr0.soundsync.R
import com.rithwikkr0.soundsync.data.SettingsStore
import com.rithwikkr0.soundsync.data.Song
import com.rithwikkr0.soundsync.session.CorrectionRecord
import com.rithwikkr0.soundsync.session.CacheUsage
import com.rithwikkr0.soundsync.session.GroupSession
import com.rithwikkr0.soundsync.session.GroupTransfer
import com.rithwikkr0.soundsync.session.Invite
import com.rithwikkr0.soundsync.session.QueueEdit
import com.rithwikkr0.soundsync.session.MessageType
import com.rithwikkr0.soundsync.session.Role
import com.rithwikkr0.soundsync.sync.CALIBRATION_ID
import com.rithwikkr0.soundsync.sync.Correction
import com.rithwikkr0.soundsync.sync.DriftController
import com.rithwikkr0.soundsync.sync.MILLIS
import com.rithwikkr0.soundsync.sync.PLAY_LEAD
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
import kotlinx.coroutines.withContext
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
    private val network by lazy { getSystemService(ConnectivityManager::class.java) }
    private val resources by lazy { SessionResources(this) }
    private val journal by lazy { PlaybackJournal(this) }
    private val cache = MutableStateFlow(CacheUsage())
    val cacheState = cache.asStateFlow()
    private var journalAt = 0L
    private var foreground = false
    private var resumingAfterFocus = false
    private var hasFocus = false
    private var focusRequested = false
    private val focusRequest by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(::focusChanged, Handler(Looper.getMainLooper()))
            .build()
    }
    private val networkChanges = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { scope.launch { group.networkChanged() } }
        override fun onLost(network: Network) { scope.launch { group.networkChanged() } }
    }
    private val settings by lazy { SettingsStore(applicationContext) }
    private val click by lazy { calibrationSong(this) }
    private val group by lazy {
        GroupSession(this, scope, { messages.tryEmit(it) }, ::onRole, ::onRemoteQueue,
            ::schedule, ::pauseLocal, { click }, ::handleGuest, ::editGuestQueue, ::acceptCatalogSong)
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
    private var catalogJob: Job? = null
    private var journalQueue = emptyList<Song>()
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
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), false)
            setHandleAudioBecomingNoisy(true)
            setPauseAtEndOfMediaItems(true)
            setPreloadConfiguration(ExoPlayer.PreloadConfiguration(4_000_000))
            addAnalyticsListener(object : AnalyticsListener {
                override fun onAudioUnderrun(
                    eventTime: AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long,
                ) {
                    group.audioUnderrun(bufferSizeMs, elapsedSinceLastFeedMs)
                }
            })
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying && role != Role.SOLO) current?.let { group.trackPlaying(it.id) }
                }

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
                    ) interrupted(transient = false)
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
        addSession(session)
        audio.registerAudioDeviceCallback(deviceChanges, Handler(Looper.getMainLooper()))
        network.registerNetworkCallback(NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), networkChanges)
        refreshTiming()

        val recovery = journal.read()
        queue = recovery.queue
        originalQueue = queue
        repeat = recovery.repeat
        queue.getOrNull(recovery.index)?.let { load(it, recovery.position, false) }
        if (journal.interruptedRole().isNotEmpty()) {
            journal.session("")
            group.priorSessionEnded()
            scope.launch {
                if (settings.settings.first().autoDelete) group.clearCache()
                refreshCache()
            }
        } else scope.launch { refreshCache() }
        scope.launch { group.diskChanges.collect { refreshCache() } }
        scope.launch { settings.settings.collect {
            group.configure(it.autoDelete, it.maxGuests)
            group.allowGuestControls(it.guestPlayback, it.guestQueue)
        } }
        scope.launch {
            while (isActive) {
                if (player.isPlaying || role != Role.SOLO) {
                    val now = SystemClock.elapsedRealtimeNanos()
                    group.playbackProgress(player.isPlaying, (state.value.duration - state.value.position).coerceAtLeast(0))
                    advanceEarly(now)
                    if (now - correctionAt >= 1_000 * MILLIS) {
                        correctionAt = now
                        correctDrift(now)
                    }
                    if (now - journalAt >= 5_000 * MILLIS && role != Role.GUEST) {
                        journalAt = now
                        saveQueue()
                    }
                    publish()
                }
                delay(200)
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = when (intent?.action) {
        ACTION_KEEP_GROUP -> {
            showGroupNotification()
            if (role == Role.SOLO && !player.playWhenReady) stopGroupForeground()
            else if (player.mediaItemCount > 0) super.onUpdateNotification(session, true)
            START_NOT_STICKY
        }
        ACTION_END_GROUP -> {
            group.end()
            START_NOT_STICKY
        }
        else -> super.onStartCommand(intent, flags, startId)
    }

    override fun onUpdateNotification(session: MediaSession, startInForeground: Boolean) {
        if (role != Role.SOLO && foreground) {
            if (player.mediaItemCount == 0) showGroupNotification()
            else super.onUpdateNotification(session, true)
        } else super.onUpdateNotification(session, startInForeground)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (role == Role.SOLO) super.onTaskRemoved(rootIntent)
    }

    private fun startGroupForeground() {
        try {
            ContextCompat.startForegroundService(this, Intent(this, PlaybackService::class.java).setAction(ACTION_KEEP_GROUP))
        } catch (_: IllegalStateException) {
            messages.tryEmit(R.string.background_unavailable)
        }
    }

    private fun stopGroupForeground() {
        if (!foreground) return
        foreground = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun showGroupNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(NOTIFICATION_CHANNEL,
            getString(R.string.session_notification_channel), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 4,
            Intent(this, MainActivity::class.java).setAction(MainActivity.OPEN_TOGETHER),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val end = PendingIntent.getService(this, 5,
            Intent(this, PlaybackService::class.java).setAction(ACTION_END_GROUP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val detail = if (role == Role.HOST) R.string.host_notification else R.string.guest_notification
        val notification = Notification.Builder(this, NOTIFICATION_CHANNEL)
            .setSmallIcon(R.drawable.ic_sound).setContentTitle(getString(R.string.app_name))
            .setContentText(getString(detail)).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_sound),
                getString(if (role == Role.HOST) R.string.end_session else R.string.leave_session), end).build())
            .build()
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        ServiceCompat.startForeground(this, DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID, notification, type)
        foreground = true
    }

    private fun saveQueue() {
        if (role == Role.GUEST) return
        val index = index()
        val position = if (index < 0) 0L else player.currentPosition.coerceAtLeast(0)
        journal.save(PlaybackJournal.QueueRecovery(queue, index, position, repeat))
    }

    suspend fun refreshCache() { cache.value = withContext(Dispatchers.IO) { group.cacheUsage() } }

    fun clearCache() {
        scope.launch {
            if (!group.clearCache()) messages.tryEmit(R.string.cache_in_use)
            refreshCache()
        }
    }

    private fun acquireFocus(): Boolean {
        if (hasFocus) return true
        val result = audio.requestAudioFocus(focusRequest)
        focusRequested = result != AudioManager.AUDIOFOCUS_REQUEST_FAILED
        hasFocus = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        return hasFocus
    }

    private fun releaseFocus() {
        if (focusRequested) audio.abandonAudioFocusRequest(focusRequest)
        focusRequested = false
        hasFocus = false
    }

    private fun focusChanged(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasFocus = true
                val resume = resumingAfterFocus
                resumingAfterFocus = false
                if (resume) setPlaying(true)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                hasFocus = false
                interrupted(transient = true)
            }
            AudioManager.AUDIOFOCUS_LOSS -> interrupted(transient = false)
        }
    }

    private fun updatePlayerPlaying(playing: Boolean) {
        if (!playing) {
            player.pause()
            if (!resumingAfterFocus) releaseFocus()
        } else if (acquireFocus()) player.play()
        else {
            player.pause()
            if (role == Role.GUEST) group.interrupted()
            else {
                messages.tryEmit(R.string.audio_focus_unavailable)
                if (role == Role.HOST && group.activeTimeline?.playing == true) setPlaying(false)
            }
        }
    }

    override fun onDestroy() {
        audio.unregisterAudioDeviceCallback(deviceChanges)
        network.unregisterNetworkCallback(networkChanges)
        saveQueue()
        resources.release()
        releaseFocus()
        group.close()
        deadline.close()
        scope.cancel()
        removeSession(session)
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
        if (!guest && queue != journalQueue) {
            journalQueue = queue
            saveQueue()
        }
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
        if (role == Role.GUEST) {
            val song = remoteQueue.getOrNull(from) ?: return
            val target = remoteQueue.getOrNull(to) ?: return
            if (song.id != target.id) group.requestEdit(QueueEdit.MOVE, song.id, target.id, after = to > from)
            return
        }
        if (!canEdit()) return
        queue = queue.move(from, to)
        if (!shuffle) originalQueue = queue
        publish()
    }

    fun moveBetween(id: String, target: String, after: Boolean) {
        if (role == Role.GUEST) group.requestEdit(QueueEdit.MOVE, id, target, after)
        else editGuestQueue(QueueEdit.MOVE, id, target, after)
    }

    fun remove(song: Song) {
        if (role == Role.GUEST) {
            group.requestEdit(QueueEdit.REMOVE, song.id)
            return
        }
        if (!canEdit()) return
        val wasPlaying = player.playWhenReady
        val removeIndex = queue.indexOf(song)
        queue = queue.filterNot { it.id == song.id }
        originalQueue = originalQueue.filterNot { it.id == song.id }
        if (role == Role.HOST && group.activeTimeline?.id == song.id) group.stopPlayback()
        if (current?.id == song.id) {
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
        queue = if (shuffle) queue.orderedShuffle(queue.find { it.id == current?.id }) else originalQueue
        publish()
    }

    fun repeat() {
        if (!canEdit()) return
        repeat = repeat.next()
        saveQueue()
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
        updatePlayerPlaying(playing)
        if (!scheduled) saveQueue()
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
            drift.reset(SystemClock.elapsedRealtimeNanos())
            player.playbackParameters = PlaybackParameters.DEFAULT
            if (current?.id != song.id) {
                val prepared = player.mediaItemCount > 1 && player.getMediaItemAt(1).mediaId == song.id
                if (prepared) {
                    current = song
                    player.seekTo(1, plan.position)
                    player.removeMediaItem(0)
                    player.prepare()
                    updatePlayerPlaying(value.playing)
                } else load(song, plan.position, value.playing)
            } else {
                if (abs(player.currentPosition - plan.position) > 16 || player.playbackState == Player.STATE_ENDED) {
                    player.seekTo(plan.position)
                }
                player.prepare()
                updatePlayerPlaying(value.playing)
            }
            anchor = value
            saveQueue()
            if (value.playing && player.isPlaying) group.trackPlaying(song.id)
            publish()
        }
        publish()
    }

    private fun advanceEarly(now: Long) {
        val currentAnchor = anchor ?: return
        if (role != Role.HOST || !player.isPlaying || scheduled || upcoming != null ||
            group.status.value.waiting || !currentAnchor.playing) return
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
        if (scheduled || upcoming != null || group.status.value.waiting) return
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
            Role.SOLO -> nextIndex(index(), queue.size, repeat, automatic = true)?.let(::playAt) ?: releaseFocus()
        }
    }

    private fun correctDrift(now: Long) {
        if (role == Role.SOLO) return
        val latest = anchor
        val buffering = player.playbackState == Player.STATE_BUFFERING || group.status.value.waiting
        if (latest == null || !latest.playing || !player.isPlaying || scheduled ||
            latest.id != current?.id || group.status.value.resume
        ) {
            group.record(null, buffering, null, player.playbackParameters.speed)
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
        group.record(actual - expected, buffering, correction, player.playbackParameters.speed)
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
        if (!playing && role == Role.HOST && group.abortWaiting()) upcoming = null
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
            if (playing) {
                val pos = if (ended) 0L else authoritativePosition(song)
                playSong(song, MessageType.PLAY, pos)
            } else {
                val target = SystemClock.elapsedRealtimeNanos() + PLAY_LEAD
                group.hostTransport(MessageType.PAUSE, song, authoritativePosition(song, target), false, target)
            }
        } else {
            if (playing) {
                if (ended) player.seekTo(0)
                player.prepare()
            }
            updatePlayerPlaying(playing)
            saveQueue()
        }
    }

    fun previous() {
        if (role == Role.GUEST) return group.request(MessageType.PREV)
        val index = index()
        val previous = if (role == Role.HOST) queue.find { it.id == group.previousPlayed } else null
        when {
            player.currentPosition > 3000 -> seek(0)
            previous != null && previous.id != current?.id -> playSong(previous, MessageType.PREV)
            index > 0 -> playSong(queue[index - 1], MessageType.PREV)
            else -> seek(0)
        }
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

    fun diagnosticsText() = group.reportText()

    fun cancelPreparation() { if (group.abortWaiting()) upcoming = null }

    fun requestHostSong(id: String, action: com.rithwikkr0.soundsync.session.SongAction) = group.requestSong(id, action)

    private fun acceptCatalogSong(song: Song, action: com.rithwikkr0.soundsync.session.SongAction): Boolean {
        if (role != Role.HOST) return false
        val present = queue.any { it.id == song.id }
        if (!present && queue.size >= GroupTransfer.MAX_QUEUE) {
            messages.tryEmit(R.string.queue_limit)
            return false
        }
        if (action == com.rithwikkr0.soundsync.session.SongAction.NEXT && current?.id != song.id) {
            val insertAt = (index() + 1).coerceAtLeast(0)
            val rest = queue.filterNot { it.id == song.id }
            val active = rest.indexOfFirst { it.id == current?.id }
            val next = if (active >= 0) active + 1 else insertAt.coerceAtMost(rest.size)
            queue = rest.toMutableList().apply { add(next, song) }
            val original = originalQueue.filterNot { it.id == song.id }
            originalQueue = original.toMutableList().apply {
                add(original.indexOfFirst { it.id == current?.id } + 1, song)
            }
            publish()
        } else if (!present) add(listOf(song))
        if (action == com.rithwikkr0.soundsync.session.SongAction.PLAY) playSong(song, MessageType.PLAY)
        return true
    }

    private fun refreshHostCatalog() {
        if (catalogJob?.isActive == true) return
        val library = com.rithwikkr0.soundsync.data.Library(this)
        catalogJob = scope.launch {
            library.changes().collect {
                val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
                    else Manifest.permission.READ_EXTERNAL_STORAGE
                val values = withContext(Dispatchers.IO) {
                    runCatching { library.songs(checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) }
                        .getOrElse { library.songs(false) }
                }
                group.refreshCatalog(values)
            }
        }
    }

    private fun editGuestQueue(edit: QueueEdit, id: String, target: String?, after: Boolean): Boolean {
        val song = queue.find { it.id == id } ?: return false
        if (edit == QueueEdit.REMOVE) {
            remove(song)
            return true
        }
        if (target == id || queue.none { it.id == target }) return false
        val reordered = queue.filterNot { it.id == id }.toMutableList()
        val destination = reordered.indexOfFirst { it.id == target } + if (after) 1 else 0
        reordered.add(destination, song)
        if (reordered == queue) return false
        queue = reordered
        if (!shuffle) originalQueue = queue
        publish()
        return true
    }

    private fun handleGuest(type: MessageType, id: String?, position: Long): Boolean {
        when (type) {
            MessageType.PLAY -> if (id == null) {
                if (queue.isEmpty()) return false
                setPlaying(true)
            } else playSong(queue.find { it.id == id } ?: return false, MessageType.PLAY)
            MessageType.PAUSE -> { if (queue.isEmpty()) return false; setPlaying(false) }
            MessageType.SEEK -> { if (current == null) return false; seek(position) }
            MessageType.NEXT -> { if (nextIndex(index(), queue.size, repeat, false) == null) return false; next() }
            MessageType.PREV -> { if (current == null) return false; previous() }
            else -> return false
        }
        return true
    }

    private fun authoritativePosition(song: Song, time: Long = SystemClock.elapsedRealtimeNanos()): Long =
        group.activeTimeline?.takeIf { it.id == song.id }
            ?.positionAt(time, 0, 0)?.coerceAtMost(state.value.duration)
        ?: player.currentPosition.coerceAtLeast(0)

    private fun pauseLocal() {
        deadline.cancel()
        scheduled = false
        upcoming = null
        anchor = null
        drift.reset(SystemClock.elapsedRealtimeNanos())
        player.playbackParameters = PlaybackParameters.DEFAULT
        player.pause()
    }

    private fun interrupted(transient: Boolean) {
        val resume = player.playWhenReady || player.isPlaying || group.activeTimeline?.playing == true
        val song = current
        val position = if (song == null) 0L else authoritativePosition(song)
        resumingAfterFocus = transient && role != Role.GUEST && resume
        if (!transient) releaseFocus()
        when (role) {
            Role.GUEST -> {
                group.interrupted()
                releaseFocus()
            }
            Role.HOST -> {
                pauseLocal()
                if (resume && song != null) group.hostTransport(MessageType.PAUSE, song, position, false)
            }
            Role.SOLO -> pauseLocal()
        }
    }

    fun resumeListening() = group.resume()

    private fun canEdit(): Boolean {
        if (role != Role.GUEST) return true
        messages.tryEmit(R.string.host_queue_only)
        return false
    }

    private fun onRole(role: Role) {
        if (role == Role.HOST) refreshHostCatalog() else { catalogJob?.cancel(); catalogJob = null }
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
            } else if (previousRole == Role.HOST) {
                val original = queue.find { it.id == current?.id }
                if (original != null && original.uri != current?.uri) {
                    load(original, player.currentPosition.coerceAtLeast(0), false)
                }
            }
            calibrationReturn = null
        }
        if (previousRole != role) {
            journal.session(if (role == Role.SOLO) "" else role.name)
            if (role == Role.SOLO) {
                resources.release()
                resumingAfterFocus = false
                releaseFocus()
                scope.launch {
                    group.awaitCleanup()
                    if (this@PlaybackService.role == Role.SOLO) stopGroupForeground()
                    refreshCache()
                }
            } else {
                resources.acquire()
                startGroupForeground()
            }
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
        val headsetTypes = if (Build.VERSION.SDK_INT >= 31) setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER,
        ) else setOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        val allowed = Build.VERSION.SDK_INT < 31 ||
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        val output = if (allowed) audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.type in headsetTypes } else null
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

    fun nudge(amount: Int) = setTiming(group.status.value.timingMs + amount)

    fun setTiming(advance: Int) {
        val device = timingDevice
        val value = advance.coerceIn(-500, 500)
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
        private const val ACTION_KEEP_GROUP = "com.rithwikkr0.soundsync.KEEP_GROUP"
        private const val ACTION_END_GROUP = "com.rithwikkr0.soundsync.END_GROUP"
        private const val NOTIFICATION_CHANNEL = "soundsync_group"
    }
}

