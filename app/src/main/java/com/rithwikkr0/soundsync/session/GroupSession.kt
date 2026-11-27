package com.rithwikkr0.soundsync.session

import android.content.Context
import android.os.SystemClock
import com.rithwikkr0.soundsync.R
import com.rithwikkr0.soundsync.data.Song
import com.rithwikkr0.soundsync.playback.RepeatMode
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

data class GroupState(
    val role: Role = Role.SOLO,
    val connection: Connection = Connection.CONNECTED,
    val address: String? = null,
    val addresses: List<LocalAddress> = emptyList(),
    val invite: Invite? = null,
    val shortCode: String? = null,
    val devices: List<Device> = emptyList(),
    val guestControls: Boolean = false,
    val waiting: Boolean = false,
    val resume: Boolean = false,
    val error: Int? = null,
)

internal class GroupSession(
    context: Context,
    private val scope: CoroutineScope,
    private val message: (Int) -> Unit,
    private val onRole: (Role) -> Unit,
    onGuestQueue: (List<Song>, Boolean, RepeatMode) -> Unit,
) : Closeable {
    private val state = MutableStateFlow(GroupState())
    val status = state.asStateFlow()
    private var host: LanHost? = null
    private var client: ControlLink? = null
    private var connectionJob: Job? = null
    private var housekeeping: Job? = null
    private var invite: Invite? = null
    private var nickname: String = ""
    private var addresses = emptyList<LocalAddress>()
    private var advertised: String? = null
    private val devices = linkedMapOf<String, Device>()
    private val transferStore = TransferStore(context)
    private val transfers = GroupTransfer(scope, transferStore, { host }, {
        invite?.let { destination -> client?.let { destination to it } }
    }, ::updateTransfers, onGuestQueue, message)

    fun updateQueue(queue: List<Song>, id: String?, shuffled: Boolean, mode: RepeatMode) =
        transfers.update(queue, id, shuffled, mode)

    fun cacheBytes() = transferStore.size()

    fun clearCache() {
        if (state.value.role != Role.SOLO) return
        scope.launch(Dispatchers.IO) { transferStore.prune(emptySet()) }
    }
    private fun now() = SystemClock.elapsedRealtimeNanos()

    fun host(name: String, capacity: Int, autoDelete: Boolean) {
        if (state.value.role != Role.SOLO || connectionJob?.isActive == true) return
        state.value = GroupState(role = Role.HOST, connection = Connection.JOINING)
        transfers.configure(autoDelete)
        onRole(Role.HOST)
        connectionJob = scope.launch {
            try {
                val lan = withContext(Dispatchers.IO) {
                    LanHost(scope, name, ::now, ::hostConnected, ::hostReceived, ::hostDisconnected, transfers::serve)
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

    fun allowGuestControls(allowed: Boolean) {
        if (host == null) return
        state.value = state.value.copy(guestControls = allowed)
        broadcastDevices()
    }

    private fun hostConnected(peer: ControlLink) {
        scope.launch {
            if (host?.authenticate(peer.id, peer.key) !== peer) return@launch
            devices[peer.id] = Device(peer.id, peer.name, Role.GUEST)
            transfers.newPeer(peer)
            broadcastDevices()
        }
    }

    private fun hostReceived(peer: ControlLink, frame: Frame, receivedAt: Long) {
        scope.launch {
            if (host?.authenticate(peer.id, peer.key) !== peer) return@launch
            if (frame.type == MessageType.TRACK_READY) transfers.hostStatus(peer, frame.body)
            if (frame.type == MessageType.DEVICE_UPDATE) {
                val row = devices[peer.id] ?: return@launch
                devices[peer.id] = row.copy(
                    rttMs = frame.body.optDouble("rtt").takeIf { it.isFinite() },
                    offsetMs = frame.body.optDouble("offset").takeIf { it.isFinite() })
                broadcastDevices()
            }
        }
    }

    private fun hostDisconnected(peer: ControlLink) {
        scope.launch {
            if (host?.links?.any { it.id == peer.id } != false) return@launch
            devices.remove(peer.id)
            transfers.peerLeft(peer)
            broadcastDevices()
        }
    }

    private fun updateTransfers() {
        if (host != null) broadcastDevices()
        val source = client
        val local = transfers.guestStatus()
        if (source != null && local != null) state.value = state.value.copy(
            devices = state.value.devices.map { if (it.id == source.id) it.copy(progress = local.percent, issue = local.issue) else it }
        )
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
            .put("controls", state.value.guestControls))
        host?.links?.forEach { it.send(frame) }
    }

    fun join(destination: Invite, name: String, autoDelete: Boolean) {
        if (state.value.role != Role.SOLO || connectionJob?.isActive == true) return
        invite = destination
        nickname = name
        state.value = GroupState(role = Role.GUEST, connection = Connection.JOINING)
        transfers.configure(autoDelete)
        onRole(Role.GUEST)
        val guestId = InviteKeys.randomToken()
        connectionJob = scope.launch {
            try {
                val link = joinHost(destination, guestId, name)
                client = link
                state.value = state.value.copy(connection = Connection.CONNECTED,
                    devices = listOf(Device("host", link.name, Role.HOST), Device(guestId, name, Role.GUEST)))
                link.start(scope, { frame ->
                    val received = now()
                    scope.launch {
                        if (client === link) guestReceived(frame, received)
                    }
                }, {
                    scope.launch {
                        if (client === link) end(R.string.connection_lost)
                    }
                })
                housekeeping = scope.launch {
                    while (link.live) {
                        link.send(Frame(MessageType.PING, JSONObject().put("client", now())))
                        delay(3_000)
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (rejected: JoinRejected) {
                end(when (rejected.reason) {
                    "full" -> R.string.session_full
                    "rate" -> R.string.invite_throttled
                    else -> R.string.invite_expired
                })
            } catch (_: Exception) {
                end(R.string.join_unreachable)
            }
        }
    }

    private fun guestReceived(frame: Frame, received: Long) {
        when (frame.type) {
            MessageType.BYE -> end(R.string.session_ended)
            MessageType.PONG -> {
                val sent = frame.body.optLong("client")
                val hostReceived = frame.body.optLong("received")
                val hostSent = frame.body.optLong("sent")
                val delay = (received - sent) - (hostSent - hostReceived)
                if (sent > 0 && delay >= 0) {
                    val offset = ((hostReceived - sent).toDouble() + (hostSent - received)) / 2
                    client?.send(Frame(MessageType.DEVICE_UPDATE, JSONObject()
                        .put("rtt", delay / 1e6).put("offset", offset / 1e6)))
                }
            }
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
                state.value = state.value.copy(devices = list, guestControls = frame.body.optBoolean("controls"))
            }
            else -> Unit
        }
    }

    fun end(error: Int? = null) {
        connectionJob?.cancel()
        connectionJob = null
        housekeeping?.cancel()
        housekeeping = null
        val departing = client
        val guestRole = state.value.role == Role.GUEST
        client = null
        departing?.send(Frame(MessageType.BYE))
        host?.close()
        host = null
        invite = null
        addresses = emptyList()
        advertised = null
        devices.clear()
        state.value = GroupState(error = error)
        transfers.stop(guestRole)
        onRole(Role.SOLO)
        error?.let(message)
    }

    override fun close() = end()
}

