package com.rithwikkr0.soundsync.session

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

class ProtocolTest {
    @Test fun framesAreLengthDelimitedAndPreserveUtf8() {
        val bytes = ByteArrayOutputStream()
        val output = DataOutputStream(bytes)
        ProtocolCodec.write(output, Frame(MessageType.HELLO, JSONObject().put("name", "音楽 🎧")))
        ProtocolCodec.write(output, Frame(MessageType.PING, JSONObject().put("client", 9_874_563_122L)))
        val input = DataInputStream(ByteArrayInputStream(bytes.toByteArray()))
        val hello = ProtocolCodec.read(input)
        assertEquals(MessageType.HELLO, hello.type)
        assertEquals("音楽 🎧", hello.body.getString("name"))
        assertEquals(9_874_563_122L, ProtocolCodec.read(input).body.getLong("client"))
        assertEquals(-1, input.read())
    }

    @Test fun invalidLengthAndVersionFail() {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).writeInt(-1)
        assertThrows(IOException::class.java) {
            ProtocolCodec.read(DataInputStream(ByteArrayInputStream(bytes.toByteArray())))
        }
        bytes.reset()
        val frame = """{"v":2,"type":"PING","body":{}}""".toByteArray()
        DataOutputStream(bytes).apply { writeInt(frame.size); write(frame) }
        assertThrows(IOException::class.java) {
            ProtocolCodec.read(DataInputStream(ByteArrayInputStream(bytes.toByteArray())))
        }
    }

    @Test fun inviteRoundTripsAndManualJoinRequiresPrivateAddress() {
        val keys = InviteKeys.create()
        val invite = Invite("192.168.43.1", 12010, keys.token, "Hoa & Jo+")
        assertEquals(invite, Invite.parse(invite.uri))
        assertEquals(keys.code, Invite.manual("192.168.43.1:12010", keys.code).credential)
        assertThrows(IllegalArgumentException::class.java) { Invite.manual("8.8.8.8:12010", keys.code) }
        assertThrows(IllegalArgumentException::class.java) { Invite.parse(invite.uri + "&port=2") }
        val renewed = InviteKeys.create()
        assertNotEquals(keys.token, renewed.token)
        assertTrue(keys.matches(keys.code))
        assertFalse(renewed.matches(keys.token))
    }
}

