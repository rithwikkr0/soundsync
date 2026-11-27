package com.rithwikkr0.soundsync.session

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LanTransportTest {
    @Test fun authenticationRotationCapacityAndIndependentDataTraffic() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        lateinit var host: LanHost
        val dataWaiting = CountDownLatch(1)
        val continueData = CountDownLatch(1)
        host = LanHost(scope, "Host", System::nanoTime, {}, { _, _ -> }, {}) { wire ->
            val guest = host.authenticate(wire.input.readUTF(), wire.input.readUTF())
            wire.output.writeBoolean(guest != null)
            wire.output.flush()
            dataWaiting.countDown()
            if (continueData.await(3, TimeUnit.SECONDS)) {
                TransferBytes.send(byteArrayOf(4, 6, 8).inputStream(), wire.output)
            }
        }
        host.maxGuests = 1
        host.start()
        val first = InviteKeys.randomToken()
        val prior = host.keys
        try {
            control(host.port, first, prior.token, 1).use { oldClient ->
                val rejected = ProtocolCodec.read(oldClient.input)
                assertEquals(MessageType.ERROR, rejected.type)
                assertEquals("version", rejected.body.getString("reason"))
            }
            control(host.port, first, prior.token).use { primary ->
                val welcome = ProtocolCodec.read(primary.input)
                assertEquals(MessageType.WELCOME, welcome.type)
                assertEquals(SESSION_VERSION, welcome.body.getInt("protocol"))
                val remoteKey = welcome.body.getString("key")
                host.renew()
                val second = InviteKeys.randomToken()
                control(host.port, second, prior.token).use {
                    assertEquals("invite", ProtocolCodec.read(it.input).body.getString("reason"))
                }
                control(host.port, second, host.keys.code).use {
                    assertEquals("full", ProtocolCodec.read(it.input).body.getString("reason"))
                }
                socket(host.port).use { socket ->
                    val data = Wire(socket)
                    data.output.writeInt(ProtocolCodec.DATA)
                    data.output.writeUTF(first)
                    data.output.writeUTF(remoteKey)
                    data.output.flush()
                    assertTrue(data.input.readBoolean())
                    assertTrue(dataWaiting.await(3, TimeUnit.SECONDS))
                    ProtocolCodec.write(primary.output, Frame(MessageType.PING, JSONObject().put("client", 123L)))
                    val pong = ProtocolCodec.read(primary.input)
                    assertEquals(MessageType.PONG, pong.type)
                    assertEquals(123L, pong.body.getLong("client"))
                    continueData.countDown()
                    assertEquals(3, data.input.readInt())
                    assertEquals(4, data.input.readByte().toInt())
                    assertEquals(6, data.input.readByte().toInt())
                    assertEquals(8, data.input.readByte().toInt())
                    assertEquals(0, data.input.readInt())
                }
                control(host.port, first, remoteKey).use { resumed ->
                    assertEquals(MessageType.WELCOME, ProtocolCodec.read(resumed.input).type)
                    ProtocolCodec.write(resumed.output, Frame(MessageType.PING))
                    assertEquals(MessageType.PONG, ProtocolCodec.read(resumed.input).type)
                    host.close()
                    assertEquals(MessageType.BYE, ProtocolCodec.read(resumed.input).type)
                }
            }
        } finally {
            continueData.countDown()
            host.close()
            scope.cancel()
        }
    }

    private fun socket(port: Int) = Socket(InetAddress.getLoopbackAddress(), port).apply { soTimeout = 3_000 }

    private fun control(port: Int, id: String, credential: String, version: Int = SESSION_VERSION): Wire {
        val wire = Wire(socket(port))
        wire.output.writeInt(ProtocolCodec.CONTROL)
        ProtocolCodec.write(wire.output, Frame(MessageType.HELLO, JSONObject()
            .put("id", id).put("name", "Guest").put("credential", credential).put("protocol", version)))
        return wire
    }
}
