package com.rithwikkr0.soundsync.session

import android.content.Context
import android.os.SystemClock
import com.rithwikkr0.soundsync.R
import com.rithwikkr0.soundsync.data.Song
import com.rithwikkr0.soundsync.playback.RepeatMode
import com.rithwikkr0.soundsync.sync.CALIBRATION_ID
import com.rithwikkr0.soundsync.sync.GuestEngine
import com.rithwikkr0.soundsync.sync.HostEngine
import com.rithwikkr0.soundsync.sync.Timeline
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable

enum class Role { SOLO, HOST, GUEST }
enum class Connection { JOINING, CONNECTED, RECONNECTING }
enum class Accuracy { SYNCING, IN_SYNC, DRIFTING }

data class Device(
    val id: String,
    val name: String,
    val role: Role,
    val connection: Connection = Connection.CONNECTED,
    val progress: Int? = null,
    val rttMs: Double? = null,
    val offsetMs: Double? = null,
    val accuracy: Accuracy = Accuracy.SYNCING,
    val issue: Int? = null,
)

data class CorrectionRecord(val event: Int, val argument: Long)
data class SyncReading(val drift: Long? = null, val buffering: Boolean = false, val corrections: List<CorrectionRecord> = emptyList())

data class GroupState(
    val role: Role = Role.SOLO,
    val connection: Connection = Connection.CONNECTED,
    val address: String? = null,
    val addresses: List<LocalAddress> = emptyList(),
    val invite: Invite? = null,
    val shortCode: String? = null,
    val devices: List<Device> = emptyList(),
    val guestPlayback: Boolean = false,
    val guestQueue: Boolean = false,
    val notice: GuestNotice? = null,
    val catalog: List<Song> = emptyList(),
    val catalogLoaded: Boolean = false,
    val localTracks: Map<String, LocalTrack> = emptyMap(),
    val transferEvents: List<TransferEvent> = emptyList(),
    val metrics: PlaybackMetrics = PlaybackMetrics(),
    val waiting: Boolean = false,
    val resume: Boolean = false,
    val calibrating: Boolean = false,
    val timingMs: Int = 0,
    val sync: SyncReading = SyncReading(),
    val error: Int? = null,
)

internal class GroupSession(
    context: Context,
    private val scope: CoroutineScope,
    private val message: (Int) -> Unit,
    private val onRole: (Role) -> Unit,
    onGuestQueue: (List<Song>, Boolean, RepeatMode) -> Unit,
    private val apply: (Timeline, Song, Long) -> Unit,
    private val silence: () -> Unit,
    private val click: () -> Song,
    private val guestCommand: (MessageType, String?, Long) -> Boolean,
    private val editCommand: (QueueEdit, String, String?, Boolean) -> Boolean,
    private val songCommand: (Song, SongAction) -> Boolean,
) : Closeable {
    private val state = MutableStateFlow(GroupState())
    val status = state.asStateFlow()
    @Volatile private var host: LanHost? = null
    private var client: ControlLink? = null
    private var guestEngine = GuestEngine()
    private var hostEngine = HostEngine()
    private val estimator get() = guestEngine.clock
    private val outstanding = linkedSetOf<Long>()
    private var guestApplied: Long? = null
    private var timeline: Timeline? = null
    val activeTimeline get() = timeline
    val offset get() = if (host != null) 0L else estimator.estimate?.offset ?: 0L
    private var pending: PlaybackRequest? = null
    private var allowPlayback = true
    private var allowQueue = true
    private var requestSequence = 0L
    private var appliedSequence = 0L
    private val commandWindows = mutableMapOf<String, CommandWindow>()
    private val catalog = HostCatalog(scope)
    private val diagnostics = PlaybackDiagnostics(::now)
    private var catalogReader = CatalogReader()
    private var catalogFrames = kotlinx.coroutines.channels.Channel<Frame>(kotlinx.coroutines.channels.Channel.UNLIMITED)
    private var catalogJob: Job? = null
    private var urgent: String? = null
    private val diskState = MutableStateFlow(0L)
    val diskChanges = diskState.asStateFlow()
    val previousPlayed get() = transfers.previousPlaying
    private var queue = emptyList<Song>()
    private var queueShuffle = false
    private var queueRepeat = RepeatMode.OFF
    private var timing = 0

    private data class PlaybackRequest(
        val type: MessageType, val song: Song, val position: Long, val playing: Boolean, val scheduledAt: Long?,
    )
    private var connectionJob: Job? = null
    private var retryJob: Job? = null
    private var housekeeping: Job? = null
    private var invite: Invite? = null
    private var nickname: String = ""
    private var addresses = emptyList<LocalAddress>()
    private var advertised: String? = null
    private val devices = linkedMapOf<String, Device>()
    private val transferStore = TransferStore(context)
    private val transfers = GroupTransfer(scope, transferStore, { host }, {
        invite?.let { destination -> client?.let { destination to it } }
    }, ::updateTransfers, onGuestQueue, message, ::fileEvent)

    fun updateQueue(queue: List<Song>, id: String?, shuffled: Boolean, mode: RepeatMode) {
        if (host == null) return
        this.queue = queue
        queueShuffle = shuffled
        queueRepeat = mode
        transfers.update(queue, pending?.song?.id ?: timeline?.id?.takeUnless { it == CALIBRATION_ID } ?: id, shuffled, mode, urgent)
    }

    fun refreshCatalog(songs: List<Song>) {
        if (state.value.role == Role.HOST) catalog.update(songs)
    }

    fun requestSong(id: String, action: SongAction) {
        if (action == SongAction.PLAY && client != null && state.value.guestQueue) diagnostics.request(id)
        sendRequest(MessageType.SONG_REQUEST, JSONObject().put("id", id).put("action", action.name), queueEdit = true)
    }

    fun requestEdit(action: QueueEdit, id: String, target: String? = null, after: Boolean = false) {
        sendRequest(MessageType.QUEUE_EDIT, JSONObject().put("edit", action.name).put("id", id)
            .put("target", target).put("after", after), queueEdit = true)
    }

    private fun sendRequest(type: MessageType, body: JSONObject, queueEdit: Boolean) {
        val link = client ?: return
        if (queueEdit && !state.value.guestQueue || !queueEdit && !state.value.guestPlayback) {
            message(if (queueEdit) R.string.queue_controls_disabled else R.string.playback_controls_disabled)
            return
        }
        link.send(Frame(type, body.put("request", true).put("command", ++requestSequence)))
    }

    private fun hostSongRequest(body: JSONObject): Boolean {
        val song = catalog.get(body.optString("id")) ?: return false
        val action = SongAction.entries.find { it.name == body.optString("action") } ?: return false
        val oldUrgent = urgent
        urgent = if (action == SongAction.PLAY) null else song.id
        if (action == SongAction.PLAY) diagnostics.request(song.id)
        if (songCommand(song, action)) return true
        urgent = oldUrgent
        return false
    }

    fun hostTransport(type: MessageType, song: Song, position: Long, playing: Boolean, scheduledAt: Long? = null) {
        if (host == null) return
        val request = PlaybackRequest(type, song, position.coerceAtLeast(0), playing, scheduledAt)
        pending = request
        if (song.id != CALIBRATION_ID) transfers.update(queue, song.id, queueShuffle, queueRepeat, urgent)
        if (pending !== request) return
        if (playing && song.id != CALIBRATION_ID && transfers.hasPending(song.id)) {
            state.value = state.value.copy(waiting = true)
        } else publishPending()
    }

    private fun publishPending() {
        val request = pending ?: return
        pending = null
        val value = hostEngine.schedule(request.song.id, request.position, request.playing, now(), request.scheduledAt)
        timeline = value
        state.value = state.value.copy(waiting = false, calibrating = value.id == CALIBRATION_ID && value.playing)
        apply(value, transfers.hostSong(request.song), 0)
        host?.links?.forEach { it.send(value.frame(request.type)) }
    }

    fun stopPlayback() {
        pending = null
        timeline = null
        state.value = state.value.copy(waiting = false, calibrating = false)
        val stop = Frame(MessageType.STATE, JSONObject().put("stopped", true).put("seq", hostEngine.stop()))
        host?.links?.forEach { it.send(stop) }
        silence()
    }

    fun request(type: MessageType, id: String? = null, position: Long = 0) {
        sendRequest(type, JSONObject().put("id", id).put("position", position), queueEdit = id != null && type == MessageType.PLAY)
    }

    fun timing(value: Int) {
        timing = value
        state.value = state.value.copy(timingMs = value)
    }

    fun interrupted() {
        if (state.value.role != Role.GUEST) return
        state.value = state.value.copy(resume = true)
        silence()
    }

    fun resume() {
        if (state.value.role != Role.GUEST) return
        state.value = state.value.copy(resume = false)
        guestApplied = null
        applyGuest()
    }

    fun record(drift: Long?, buffering: Boolean, correction: CorrectionRecord?, speed: Float) {
        if (state.value.role == Role.SOLO) return
        val old = state.value.sync.corrections
        correction?.let { diagnostics.correction(it.event == R.string.correction_seek, it.argument) }
        val rtt = estimator.estimate?.rtt?.let { it / 1e6 } ?: state.value.devices.mapNotNull { it.rttMs }.maxOrNull()
        val metrics = diagnostics.sample(speed, drift, rtt, buffering, transfers.transferSample(now()))
        state.value = state.value.copy(sync = SyncReading(drift, buffering,
            correction?.let { (listOf(it) + old).take(16) } ?: old), metrics = metrics)
        val accuracy = when {
            drift == null || buffering -> Accuracy.SYNCING
            abs(drift) >= 30 -> Accuracy.DRIFTING
            else -> Accuracy.IN_SYNC
        }
        if (host != null) {
            val row = devices["host"] ?: return
            if (row.accuracy != accuracy) {
                devices["host"] = row.copy(accuracy = accuracy)
                broadcastDevices()
            }
        } else sendMeasurement(accuracy)
    }

    private fun sendMeasurement(accuracy: Accuracy) {
        val value = estimator.estimate ?: return
        client?.send(Frame(MessageType.DEVICE_UPDATE, JSONObject()
            .put("rtt", value.rtt / 1e6).put("offset", value.offset / 1e6).put("accuracy", accuracy.name)))
    }

    fun trackPlaying(id: String) {
        diagnostics.playing(id)
        if (id != CALIBRATION_ID) {
            if (urgent == id) urgent = null
            transfers.playing(id)
        }
    }

    private fun Timeline.frame(type: MessageType) = Frame(type, JSONObject().put("seq", sequence)
        .put("id", id).put("position", position).put("at", atHost).put("playing", playing))

    private fun applyGuest() {
        val value = timeline ?: return
        if (guestApplied == value.sequence || state.value.resume || state.value.connection != Connection.CONNECTED) return
        val clock = estimator.estimate ?: return
        val song = if (value.id == CALIBRATION_ID) click() else transfers.localSong(value.id)
        if (song == null) {
            state.value = state.value.copy(waiting = true)
            return
        }
        state.value = state.value.copy(waiting = false, calibrating = value.id == CALIBRATION_ID && value.playing)
        guestApplied = value.sequence
        apply(value, song, clock.offset)
    }

    fun cacheUsage() = transferStore.usage()

    suspend fun awaitCleanup() = transfers.awaitCleanup()

    fun audioUnderrun(bufferMs: Long, feedMs: Long) {
        if (state.value.role != Role.SOLO) diagnostics.underrun(bufferMs, feedMs)
    }

    fun reportText(): String = diagnostics.export(state.value.role, state.value.metrics)

    fun playbackProgress(playing: Boolean, remainingMs: Long) = transfers.playbackProgress(playing, remainingMs)

    private fun fileEvent(event: TransferEvent) {
        diagnostics.line("transfer_${event.kind.name.lowercase()} bytes=${event.bytes} title=${event.title.replace('\n', ' ')}")
        if (event.kind != TransferEventKind.PREFETCH) diskState.value++
        state.value = state.value.copy(transferEvents = (state.value.transferEvents + event).takeLast(120))
    }

    suspend fun clearCache(): Boolean {
        if (state.value.role != Role.SOLO) return false
        withContext(Dispatchers.IO) {
            transferStore.prune(emptySet())
            transferStore.pruneSources(emptySet())
        }
        return true
    }

    fun priorSessionEnded() {
        if (state.value.role == Role.SOLO) state.value = state.value.copy(error = R.string.session_process_ended)
    }

    fun networkChanged() {
        if (host != null) scope.launch { refreshAddresses() }
    }

    fun configure(autoDelete: Boolean, capacity: Int) {
        transfers.configure(autoDelete)
        host?.maxGuests = capacity
    }

    fun abortWaiting(): Boolean {
        if (pending == null) return false
        pending = null
        state.value = state.value.copy(waiting = false)
        updateQueue(queue, timeline?.id, queueShuffle, queueRepeat)
        return true
    }
    private fun now() = SystemClock.elapsedRealtimeNanos()

    fun host(name: String, capacity: Int, autoDelete: Boolean) {
        if (state.value.role != Role.SOLO || connectionJob?.isActive == true) return
        diagnostics.reset()
        state.value = GroupState(role = Role.HOST, connection = Connection.JOINING, timingMs = timing,
            guestPlayback = allowPlayback, guestQueue = allowQueue)
        transfers.configure(autoDelete)
        onRole(Role.HOST)
        connectionJob = scope.launch {
            try {
                transfers.awaitCleanup()
                val lan = withContext(Dispatchers.IO) {
                    LanHost(scope, name, ::now, ::hostConnected, ::hostReceived, ::hostDisconnected,
                        onVersionMismatch = { scope.launch { message(R.string.update_both_phones) } }, data = transfers::serve)
                        .apply { maxGuests = capacity }
                }
                host = lan
                nickname = name
                devices["host"] = Device("host", name, Role.HOST)
                state.value = state.value.copy(connection = Connection.CONNECTED)
                lan.start()
                onRole(Role.HOST)
                refreshAddresses()
                housekeeping = scope.launch {
                    while (true) {
                        delay(2_000)
                        refreshAddresses()
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                end(R.string.host_error)
            }
        }
    }

    private suspend fun refreshAddresses() {
        addresses = withContext(Dispatchers.IO) { runCatching(::localAddresses).getOrDefault(emptyList()) }
        if (advertised !in addresses.map { it.ip }) advertised = addresses.firstOrNull()?.ip
        publishInvite()
    }

    fun selectAddress(ip: String) {
        if (addresses.any { it.ip == ip }) {
            advertised = ip
            publishInvite()
        }
    }

    fun renew() { host?.renew(); publishInvite() }

    private fun publishInvite() {
        val lan = host ?: return
        val ip = advertised
        state.value = state.value.copy(address = ip?.let { "$it:${lan.port}" }, addresses = addresses,
            invite = ip?.let { Invite(it, lan.port, lan.keys.token, nickname) }, shortCode = lan.keys.code,
            devices = devices.values.toList())
    }

    fun allowGuestControls(playback: Boolean, queue: Boolean) {
        if (allowPlayback == playback && allowQueue == queue) return
        allowPlayback = playback
        allowQueue = queue
        if (state.value.role == Role.HOST) {
            state.value = state.value.copy(guestPlayback = playback, guestQueue = queue)
            broadcastDevices()
        }
    }

    private fun hostConnected(peer: ControlLink) {
        scope.launch {
            if (host?.authenticate(peer.id, peer.key) !== peer) return@launch
            devices[peer.id] = Device(peer.id, peer.name, Role.GUEST)
            transfers.newPeer(peer)
            catalog.attach(peer)
            timeline?.let { peer.send(it.frame(MessageType.STATE)) }
            broadcastDevices()
        }
    }

    private fun hostReceived(peer: ControlLink, frame: Frame) {
        scope.launch {
            if (host?.authenticate(peer.id, peer.key) !== peer) return@launch
            if (frame.type == MessageType.TRACK_READY) transfers.hostStatus(peer, frame.body)
            if (frame.type == MessageType.DEVICE_UPDATE) {
                val row = devices[peer.id] ?: return@launch
                devices[peer.id] = row.copy(
                    rttMs = frame.body.optDouble("rtt").takeIf { it.isFinite() },
                    offsetMs = frame.body.optDouble("offset").takeIf { it.isFinite() },
                    accuracy = Accuracy.entries.find { it.name == frame.body.optString("accuracy") } ?: Accuracy.SYNCING)
                broadcastDevices()
            }
            if (frame.body.optBoolean("request")) hostCommand(peer, frame)
        }
    }

    private fun hostCommand(peer: ControlLink, frame: Frame) {
        if (frame.type !in transportMessages && frame.type != MessageType.SONG_REQUEST && frame.type != MessageType.QUEUE_EDIT) return
        val body = frame.body
        if (!commandWindows.getOrPut(peer.id, ::CommandWindow).accept(body.optLong("command"), now())) return
        val id = body.optString("id").takeIf { it.isNotBlank() && it.length <= 80 }
        val queueEdit = frame.type == MessageType.SONG_REQUEST || frame.type == MessageType.QUEUE_EDIT ||
            (frame.type == MessageType.PLAY && body.has("id"))
        if (queueEdit && !allowQueue || !queueEdit && !allowPlayback) return
        val action = when (frame.type) {
            MessageType.SONG_REQUEST -> {
                if (!hostSongRequest(body)) return
                when (body.optString("action")) {
                    "PLAY" -> GuestAction.PICKED
                    "NEXT" -> GuestAction.PLAY_NEXT
                    else -> GuestAction.ADDED
                }
            }
            MessageType.QUEUE_EDIT -> {
                val edit = QueueEdit.entries.find { it.name == body.optString("edit") } ?: return
                if (id == null || !editCommand(edit, id, body.optString("target"), body.optBoolean("after"))) return
                if (edit == QueueEdit.REMOVE) GuestAction.REMOVED else GuestAction.MOVED
            }
            else -> {
                if (body.has("id") && id == null) return
                if (!guestCommand(frame.type, id, body.optLong("position").coerceIn(0, 86_400_000))) return
                when (frame.type) {
                    MessageType.PLAY -> if (id == null) GuestAction.PLAYED else GuestAction.PICKED
                    MessageType.PAUSE -> GuestAction.PAUSED
                    MessageType.SEEK -> GuestAction.SOUGHT
                    MessageType.NEXT -> GuestAction.SKIPPED
                    else -> GuestAction.PREVIOUS
                }
            }
        }
        val event = GuestNotice(++appliedSequence, peer.name, action)
        state.value = state.value.copy(notice = event)
        val result = Frame(MessageType.COMMAND_NOTICE, JSONObject().put("command", event.sequence)
            .put("name", event.name).put("action", event.action.name))
        host?.links?.forEach { it.send(result) }
    }

    private fun hostDisconnected(peer: ControlLink) {
        scope.launch {
            if (host?.links?.any { it.id == peer.id } != false) return@launch
            devices.remove(peer.id)
            commandWindows.remove(peer.id)
            transfers.peerLeft(peer)
            catalog.detach(peer)
            broadcastDevices()
        }
    }

    private fun updateTransfers() {
        state.value = state.value.copy(localTracks = transfers.localStates())
        if (host != null) {
            val request = pending
            if (request != null && request.playing && !transfers.hasPending(request.song.id)) publishPending()
            broadcastDevices()
        }
        val source = client
        val local = transfers.guestStatus()
        if (source != null && local != null) state.value = state.value.copy(
            devices = state.value.devices.map { if (it.id == source.id) it.copy(progress = local.percent, issue = local.issue) else it }
        )
        applyGuest()
    }

    private fun broadcastDevices() {
        val rows = devices.values.map { row ->
            val current = transfers.statusFor(row.id)
            row.copy(progress = current?.percent, issue = current?.issue)
        }
        state.value = state.value.copy(devices = rows)
        val json = JSONArray()
        rows.forEach { device ->
            json.put(JSONObject().put("id", device.id).put("name", device.name).put("role", device.role.name)
                .put("accuracy", device.accuracy.name).put("rtt", device.rttMs).put("offset", device.offsetMs)
                .put("progress", device.progress).put("issue", when (device.issue) {
                    R.string.storage_low -> "storage"
                    R.string.transfer_failed -> "failed"
                    else -> null
                }))
        }
        val frame = Frame(MessageType.DEVICE_UPDATE, JSONObject().put("devices", json)
            .put("playback", state.value.guestPlayback).put("queue", state.value.guestQueue))
        host?.links?.forEach { it.send(frame) }
    }

    fun join(destination: Invite, name: String, autoDelete: Boolean) {
        if (state.value.role != Role.SOLO || connectionJob?.isActive == true) return
        invite = destination
        nickname = name
        diagnostics.reset()
        state.value = GroupState(role = Role.GUEST, connection = Connection.JOINING, timingMs = timing)
        transfers.configure(autoDelete)
        onRole(Role.GUEST)
        val guestId = InviteKeys.randomToken()
        connectionJob = scope.launch {
            try {
                transfers.awaitCleanup()
                val link = joinHost(destination, guestId, name)
                attachGuest(link, name)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (rejected: JoinRejected) {
                end(when (rejected.reason) {
                    "full" -> R.string.session_full
                    "rate" -> R.string.invite_throttled
                    "version" -> R.string.update_both_phones
                    else -> R.string.invite_expired
                })
            } catch (_: Exception) {
                end(R.string.join_unreachable)
            }
        }
    }

    private fun attachGuest(link: ControlLink, name: String) {
        client = link
        catalogJob?.cancel()
        catalogFrames.close()
        val inbox = kotlinx.coroutines.channels.Channel<Frame>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        catalogFrames = inbox
        catalogReader = CatalogReader()
        catalogJob = scope.launch {
            for (frame in inbox) {
                val rows = withContext(Dispatchers.Default) { runCatching { CatalogWire.rows(frame.body) }.getOrNull() }
                if (client !== link || rows == null) continue
                runCatching { catalogReader.accept(frame, rows) }.getOrNull()?.let {
                    state.value = state.value.copy(catalog = it, catalogLoaded = true)
                }
            }
        }
        guestEngine = GuestEngine()
        outstanding.clear()
        timeline = null
        guestApplied = null
        state.value = state.value.copy(connection = Connection.CONNECTED, waiting = false,
            devices = listOf(Device("host", link.name, Role.HOST), Device(link.id, name, Role.GUEST)))
        link.start(scope, { frame ->
            val received = now()
            scope.launch { if (client === link) guestReceived(frame, received) }
        }, {
            scope.launch { if (client === link) reconnect(link) }
        })
        housekeeping?.cancel()
        housekeeping = scope.launch {
            repeat(12) {
                if (!link.live) return@launch
                ping(link)
                delay(65)
            }
            while (link.live) {
                delay(3_000)
                ping(link)
            }
        }
    }

    private fun reconnect(lost: ControlLink) {
        val destination = invite ?: return end(R.string.connection_lost)
        client = null
        housekeeping?.cancel()
        transfers.guestDisconnected()
        timeline = null
        guestApplied = null
        silence()
        state.value = state.value.copy(connection = Connection.RECONNECTING, calibrating = false, waiting = false,
            devices = state.value.devices.map { it.copy(connection = Connection.RECONNECTING, accuracy = Accuracy.SYNCING) })
        retryJob?.cancel()
        retryJob = scope.launch {
            val limit = now() + 60_000_000_000L
            var backoff = 650L
            while (now() < limit) {
                delay(backoff.coerceAtMost(((limit - now()) / 1_000_000L).coerceAtLeast(0)))
                if (now() >= limit) break
                try {
                    val restored = joinHost(destination, lost.id, nickname, lost.key)
                    attachGuest(restored, nickname)
                    return@launch
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (rejected: JoinRejected) {
                    if (rejected.reason == "invite" || rejected.reason == "version") {
                        end(if (rejected.reason == "version") R.string.update_both_phones else R.string.session_ended)
                        return@launch
                    }
                } catch (_: java.io.IOException) {
                    // Retry on the original address after the interface returns.
                }
                backoff = (backoff * 2).coerceAtMost(8_000L)
            }
            end(R.string.reconnect_timed_out)
        }
    }

    private fun ping(link: ControlLink) {
        val now = now()
        outstanding.add(now)
        while (outstanding.size > 24) outstanding.remove(outstanding.first())
        link.send(Frame(MessageType.PING, JSONObject().put("client", now)))
    }

    private fun guestReceived(frame: Frame, received: Long) {
        when (frame.type) {
            MessageType.BYE -> end(R.string.session_ended)
            MessageType.PONG -> {
                val sent = frame.body.optLong("client")
                val hostReceived = frame.body.optLong("received")
                val hostSent = frame.body.optLong("sent")
                if (outstanding.remove(sent)) {
                    val first = estimator.estimate == null
                    if (estimator.sample(sent, hostReceived, hostSent, received) != null) {
                        if (first) sendMeasurement(Accuracy.SYNCING)
                        applyGuest()
                    }
                }
            }
            MessageType.COMMAND_NOTICE -> {
                val seq = frame.body.optLong("command")
                val action = GuestAction.entries.find { it.name == frame.body.optString("action") }
                if (action != null && seq > (state.value.notice?.sequence ?: 0)) state.value = state.value.copy(
                    notice = GuestNotice(seq, frame.body.optString("name").take(40), action))
            }
            MessageType.CATALOG_PAGE, MessageType.CATALOG_DELTA -> catalogFrames.trySend(frame).let { }
            MessageType.QUEUE_UPDATE -> transfers.readCatalog(frame.body)
            MessageType.TRACK_OFFER -> Offer.fromJson(frame.body)?.let(transfers::receiveOffer)
            MessageType.DEVICE_UPDATE -> {
                val rows = frame.body.optJSONArray("devices") ?: return
                val list = buildList {
                    for (index in 0 until rows.length().coerceAtMost(5)) {
                        val row = rows.optJSONObject(index) ?: continue
                        val role = if (row.optString("role") == Role.HOST.name) Role.HOST else Role.GUEST
                        add(Device(row.optString("id"), row.optString("name").take(40), role,
                            progress = row.optInt("progress", -1).takeIf { it in 0..100 },
                            rttMs = row.optDouble("rtt").takeIf { it.isFinite() },
                            offsetMs = row.optDouble("offset").takeIf { it.isFinite() },
                            issue = when (row.optString("issue")) {
                                "storage" -> R.string.storage_low
                                "failed" -> R.string.transfer_failed
                                else -> null
                            }))
                    }
                }
                state.value = state.value.copy(devices = list, guestPlayback = frame.body.optBoolean("playback"),
                    guestQueue = frame.body.optBoolean("queue"))
            }
            in transportMessages, MessageType.STATE -> receiveTimeline(frame.body)
            else -> Unit
        }
    }

    private fun receiveTimeline(body: JSONObject) {
        val seq = body.optLong("seq", -1L)
        if (body.optBoolean("stopped")) {
            if (!guestEngine.accept(seq)) return
            timeline = null
            guestApplied = null
            state.value = state.value.copy(waiting = false, calibrating = false)
            silence()
            return
        }
        val id = body.optString("id")
        val position = body.optLong("position", -1L)
        val time = body.optLong("at", -1L)
        if (id.isBlank() || id.length > 80 || position < 0 || time < 0) return
        if (!guestEngine.accept(seq)) return
        timeline = Timeline(seq, id, position, time, body.optBoolean("playing"))
        applyGuest()
    }

    fun end(error: Int? = null) {
        catalogJob?.cancel()
        catalogFrames.close()
        catalog.clear()
        urgent = null
        commandWindows.clear()
        requestSequence = 0
        appliedSequence = 0
        connectionJob?.cancel()
        connectionJob = null
        housekeeping?.cancel()
        housekeeping = null
        retryJob?.cancel()
        retryJob = null
        val departing = client
        val guestRole = state.value.role == Role.GUEST
        val hadSession = state.value.role != Role.SOLO
        client = null
        departing?.send(Frame(MessageType.BYE))
        host?.close()
        host = null
        invite = null
        addresses = emptyList()
        advertised = null
        devices.clear()
        state.value = GroupState(error = error, timingMs = timing, transferEvents = state.value.transferEvents,
            metrics = state.value.metrics)
        pending = null
        timeline = null
        guestApplied = null
        guestEngine = GuestEngine()
        hostEngine = HostEngine()
        outstanding.clear()
        queue = emptyList()
        if (guestRole) silence()
        if (hadSession) transfers.stop()
        onRole(Role.SOLO)
        error?.let(message)
    }

    override fun close() = end()

    private companion object {
        val transportMessages = setOf(MessageType.PLAY, MessageType.PAUSE, MessageType.SEEK, MessageType.NEXT, MessageType.PREV)
    }
}

