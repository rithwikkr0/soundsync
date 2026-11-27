package com.rithwikkr0.soundsync.session

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean

private const val HANDSHAKE_TIMEOUT = 4_000
private const val CONTROL_TIMEOUT = 15_000

internal class Wire(val socket: Socket) : Closeable {
    val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
    val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))

    override fun close() = socket.close()
}

internal class ControlLink(
    private val wire: Wire,
    val id: String,
    val name: String,
    val key: String,
) : Closeable {
    private val outbound = Channel<Frame>(128)
    private val catalogOutbound = Channel<Frame>(2)
    private val closed = AtomicBoolean(false)
    val live get() = !closed.get()

    init { wire.socket.soTimeout = CONTROL_TIMEOUT }

    suspend fun sendCatalog(frame: Frame): Boolean =
        try {
            catalogOutbound.send(frame)
            true
        } catch (_: kotlinx.coroutines.channels.ClosedSendChannelException) {
            false
        }

    fun send(frame: Frame) {
        if (!outbound.trySend(frame).isSuccess) close()
    }

    fun start(scope: CoroutineScope, received: (Frame) -> Unit, disconnected: () -> Unit) {
        scope.launch(Dispatchers.IO) {
            try {
                while (live) {
                    val frame = kotlinx.coroutines.selects.select<Frame?> {
                        outbound.onReceiveCatching { it.getOrNull() }
                        catalogOutbound.onReceiveCatching { it.getOrNull() }
                    } ?: break
                    ProtocolCodec.write(wire.output, frame)
                    if (frame.type == MessageType.BYE) break
                }
            } catch (_: IOException) {
                // Closing the socket also releases the reader.
            } finally { close() }
        }
        scope.launch(Dispatchers.IO) {
            try {
                while (live) received(ProtocolCodec.read(wire.input))
            } catch (_: IOException) {
                // The owner handles an interrupted connection.
            } finally {
                close()
                disconnected()
            }
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            outbound.close()
            catalogOutbound.close()
            runCatching { wire.close() }
        }
    }
}

internal class JoinRejected(val reason: String) : IOException(reason)

internal class LanHost(
    private val scope: CoroutineScope,
    val nickname: String,
    private val now: () -> Long,
    private val connected: (ControlLink) -> Unit,
    private val received: (ControlLink, Frame) -> Unit,
    private val disconnected: (ControlLink) -> Unit,
    private val onVersionMismatch: () -> Unit = {},
    private val data: (Wire) -> Unit,
) : Closeable {
    private val listener = ServerSocket(0)
    private val openings = Semaphore(16)
    private val handshakes = ConcurrentHashMap.newKeySet<Socket>()
    private val participants = ConcurrentHashMap<String, ControlLink>()
    private val reservations = mutableMapOf<String, Reservation>()
    private val blocked = mutableMapOf<String, Attempts>()
    private val closed = AtomicBoolean(false)
    @Volatile var keys = InviteKeys.create()
        private set
    @Volatile var maxGuests = 4
    val port: Int get() = listener.localPort
    val links: List<ControlLink> get() = participants.values.filter { it.live }

    private data class Reservation(val key: String, val expires: Long)
    private data class Attempts(val count: Int, val since: Long)

    fun start() {
        scope.launch(Dispatchers.IO) {
            try {
                while (!listener.isClosed) {
                    val socket = listener.accept()
                    if (!openings.tryAcquire()) {
                        socket.close()
                        continue
                    }
                    handshakes.add(socket)
                    launch {
                        try { accept(socket) } finally {
                            handshakes.remove(socket)
                            openings.release()
                        }
                    }
                }
            } catch (_: IOException) {
                close()
            }
        }
    }

    private fun accept(socket: Socket) {
        var link: ControlLink? = null
        try {
            if (closed.get()) return
            socket.soTimeout = HANDSHAKE_TIMEOUT
            socket.tcpNoDelay = true
            val wire = Wire(socket)
            when (wire.input.readInt()) {
                ProtocolCodec.DATA -> data(wire)
                ProtocolCodec.CONTROL -> {
                    val hello = ProtocolCodec.read(wire.input)
                    if (hello.type != MessageType.HELLO) return
                    val body = hello.body
                    val guestId = body.optString("id").takeIf { it.matches(ID_PATTERN) } ?: return
                    val guestName = body.optString("name").trim().take(40).ifEmpty { guestId.take(6) }
                    synchronized(this) {
                        val credential = body.optString("credential")
                        val source = socket.inetAddress.hostAddress.orEmpty()
                        val error = authorize(source, guestId, credential)
                        if (error != null) {
                            ProtocolCodec.write(wire.output, Frame(MessageType.ERROR, JSONObject().put("reason", error)))
                            return
                        }
                        if (body.optInt("protocol", 1) != SESSION_VERSION) {
                            ProtocolCodec.write(wire.output,
                                Frame(MessageType.ERROR, JSONObject().put("reason", "version").put("protocol", SESSION_VERSION)))
                            onVersionMismatch()
                            return
                        }
                        val key = reservations[guestId]?.key ?: InviteKeys.randomToken()
                        val accepted = ControlLink(wire, guestId, guestName, key)
                        try {
                            ProtocolCodec.write(wire.output, Frame(MessageType.WELCOME, JSONObject()
                                .put("name", nickname).put("key", key).put("protocol", SESSION_VERSION)))
                        } catch (error: IOException) {
                            accepted.close()
                            throw error
                        }
                        link = accepted
                        reservations[guestId] = Reservation(key, Long.MAX_VALUE)
                        participants.put(guestId, accepted)?.close()
                    }
                    val accepted = link ?: return
                    connected(accepted)
                    accepted.start(scope, { frame ->
                        val receivedAt = now()
                        if (frame.type == MessageType.PING) {
                            val pong = JSONObject().put("client", frame.body.optLong("client"))
                                .put("received", receivedAt).put("sent", now())
                            accepted.send(Frame(MessageType.PONG, pong))
                        } else if (frame.type == MessageType.BYE) {
                            remove(accepted, voluntary = true)
                            accepted.close()
                        } else received(accepted, frame)
                    }, { remove(accepted, voluntary = false) })
                }
            }
        } catch (_: IOException) {
            link?.close()
        } finally {
            if (link == null) runCatching { socket.close() }
        }
    }

    @Synchronized
    private fun authorize(source: String, id: String, credential: String): String? {
        if (closed.get() || credential.length > 32) return "invite"
        val current = now()
        reservations.entries.removeAll { it.value.expires < current }
        blocked.entries.removeAll { current - it.value.since > 30_000_000_000L }
        val resume = reservations[id]
        val validResume = resume != null && MessageDigest.isEqual(
            resume.key.toByteArray(), credential.toByteArray()
        )
        if (!validResume) {
            val attempts = blocked[source]
            if ((attempts?.count ?: 0) >= 8 && credential.length != 32) return "rate"
            if (!keys.matches(credential)) {
                if (blocked.size < 256) blocked[source] = Attempts((attempts?.count ?: 0) + 1, attempts?.since ?: current)
                return "invite"
            }
            if (participants[id]?.live == true) return "duplicate"
        }
        if (participants[id]?.live != true && participants.values.count { it.live } >= maxGuests) return "full"
        return null
    }

    @Synchronized
    private fun remove(link: ControlLink, voluntary: Boolean) {
        if (!participants.remove(link.id, link)) return
        if (voluntary) reservations.remove(link.id)
        else {
            if (reservations.size >= 64) reservations.entries.removeAll { it.value.expires != Long.MAX_VALUE }
            reservations[link.id] = Reservation(link.key, now() + 65_000_000_000L)
        }
        disconnected(link)
    }

    fun renew() { keys = InviteKeys.create() }

    fun authenticate(id: String, key: String): ControlLink? =
        participants[id]?.takeIf { it.live && MessageDigest.isEqual(it.key.toByteArray(), key.toByteArray()) }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { listener.close() }
        handshakes.forEach { runCatching { it.close() } }
        links.forEach { it.send(Frame(MessageType.BYE, JSONObject().put("reason", "ended"))) }
    }

    private companion object {
        val ID_PATTERN = Regex("[a-f0-9]{32}")
    }
}

internal suspend fun joinHost(invite: Invite, id: String, nickname: String, remoteKey: String? = null): ControlLink {
    val socket = Socket()
    try {
        return withContext(Dispatchers.IO) {
            socket.connect(InetSocketAddress(invite.address(), invite.port), HANDSHAKE_TIMEOUT)
            socket.soTimeout = HANDSHAKE_TIMEOUT
            socket.tcpNoDelay = true
            val wire = Wire(socket)
            wire.output.writeInt(ProtocolCodec.CONTROL)
            ProtocolCodec.write(wire.output, Frame(MessageType.HELLO, JSONObject()
                .put("id", id).put("name", nickname).put("credential", remoteKey ?: invite.credential)
                .put("protocol", SESSION_VERSION)))
            val frame = ProtocolCodec.read(wire.input)
            if (frame.type == MessageType.ERROR) throw JoinRejected(frame.body.optString("reason"))
            if (frame.type != MessageType.WELCOME) throw IOException("Expected WELCOME")
            if (frame.body.optInt("protocol", 1) != SESSION_VERSION) throw JoinRejected("version")
            val key = frame.body.optString("key")
            if (key.length != 32) throw IOException("Invalid reconnect key")
            ControlLink(wire, id, frame.body.optString("name", invite.name).take(40), key)
        }
    } catch (error: Throwable) {
        runCatching { socket.close() }
        throw error
    }
}

