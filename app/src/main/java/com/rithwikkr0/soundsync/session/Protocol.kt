package com.rithwikkr0.soundsync.session

import org.json.JSONException
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

const val PROTOCOL_VERSION = 1
internal const val SESSION_VERSION = 2

enum class MessageType {
    CATALOG_PAGE, CATALOG_DELTA, SONG_REQUEST, QUEUE_EDIT, COMMAND_NOTICE,
    HELLO, WELCOME, ERROR, PING, PONG, QUEUE_UPDATE, TRACK_OFFER, TRACK_READY,
    PLAY, PAUSE, SEEK, NEXT, PREV, STATE, DEVICE_UPDATE, BYE
}

data class Frame(val type: MessageType, val body: JSONObject = JSONObject())

object ProtocolCodec {
    private const val MAX_FRAME = 512 * 1024
    const val CONTROL = 0x53534331
    const val DATA = 0x53534431

    fun read(input: DataInputStream): Frame {
        val length = input.readInt()
        if (length !in 1..MAX_FRAME) throw IOException("Invalid frame length")
        val bytes = ByteArray(length)
        input.readFully(bytes)
        try {
            val json = JSONObject(bytes.toString(Charsets.UTF_8))
            if (json.getInt("v") != PROTOCOL_VERSION) throw IOException("Unsupported protocol version")
            return Frame(MessageType.valueOf(json.getString("type")), json.getJSONObject("body"))
        } catch (error: JSONException) {
            throw IOException("Invalid control frame", error)
        } catch (error: IllegalArgumentException) {
            throw IOException("Unknown control message", error)
        }
    }

    fun write(output: DataOutputStream, frame: Frame) {
        val bytes = JSONObject().put("v", PROTOCOL_VERSION).put("type", frame.type.name)
            .put("body", frame.body).toString().toByteArray(Charsets.UTF_8)
        if (bytes.size !in 1..MAX_FRAME) throw IOException("Invalid frame length")
        output.writeInt(bytes.size)
        output.write(bytes)
        output.flush()
    }
}

data class Invite(val host: String, val port: Int, val credential: String, val name: String = "") {
    init {
        require(privateIpv4(host) != null && port in 1..65535)
        require(tokenPattern.matches(credential) || codePattern.matches(credential))
    }

    val uri: String get() = "soundsync://join?v=1&host=$host&port=$port&token=$credential&name=" +
        URLEncoder.encode(name, Charsets.UTF_8.name())

    fun address(): InetAddress = checkNotNull(privateIpv4(host))

    companion object {
        private val tokenPattern = Regex("[a-f0-9]{32}")
        private val codePattern = Regex("[0-9]{6}")

        fun parse(value: String): Invite {
            val uri = URI(value.trim())
            require(uri.scheme.equals("soundsync", true) && uri.host.equals("join", true))
            require(uri.userInfo == null && uri.port == -1 && uri.path.isNullOrEmpty() && uri.fragment == null)
            val pairs = uri.rawQuery.orEmpty().split("&").map { part ->
                val index = part.indexOf('=')
                require(index > 0)
                part.substring(0, index) to URLDecoder.decode(part.substring(index + 1), Charsets.UTF_8.name())
            }
            val fields = pairs.toMap()
            require(fields.size == pairs.size && fields["v"] == "1")
            val token = fields.getValue("token")
            require(tokenPattern.matches(token))
            return Invite(fields.getValue("host"), fields.getValue("port").toInt(), token,
                fields["name"].orEmpty().take(40))
        }

        fun manual(address: String, code: String): Invite {
            val parts = address.trim().split(':')
            require(parts.size == 2 && codePattern.matches(code.trim()))
            return Invite(parts[0], parts[1].toInt(), code.trim())
        }
    }
}

data class InviteKeys(val token: String, val code: String) {
    fun matches(candidate: String): Boolean =
        MessageDigest.isEqual(token.toByteArray(), candidate.toByteArray()) ||
            MessageDigest.isEqual(code.toByteArray(), candidate.toByteArray())

    companion object {
        private val random = SecureRandom()

        fun create() = InviteKeys(randomToken(), String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000)))

        fun randomToken(): String = ByteArray(16).let { bytes ->
            random.nextBytes(bytes)
            bytes.hex()
        }
    }
}

fun ByteArray.hex(): String {
    val alphabet = "0123456789abcdef"
    return buildString(size * 2) {
        for (byte in this@hex) {
            val value = byte.toInt() and 255
            append(alphabet[value ushr 4])
            append(alphabet[value and 15])
        }
    }
}

fun privateIpv4(value: String): Inet4Address? {
    val parts = value.split('.')
    if (parts.size != 4) return null
    val numbers = parts.map { part ->
        if (part.isEmpty() || part.length > 3 || part.any { it !in '0'..'9' }) return null
        part.toInt().takeIf { it in 0..255 } ?: return null
    }
    return (InetAddress.getByAddress(numbers.map(Int::toByte).toByteArray()) as Inet4Address)
        .takeIf { it.isSiteLocalAddress }
}

data class LocalAddress(val ip: String, val interfaceName: String)

fun localAddresses(): List<LocalAddress> =
    NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { network ->
        network.isUp && !network.isLoopback &&
            !listOf("rmnet", "ccmni", "tun", "pdp", "dummy").any { network.name.startsWith(it) }
    }.flatMap { network ->
        network.inetAddresses.toList().filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }
            .mapNotNull { address -> address.hostAddress?.let { LocalAddress(it, network.name) } }
    }.distinctBy { it.ip }.sortedBy {
        when {
            it.interfaceName.startsWith("ap") || it.interfaceName.startsWith("softap") ||
                it.interfaceName == "wlan1" -> 0
            it.interfaceName.startsWith("wlan") -> 1
            else -> 2
        }
    }

