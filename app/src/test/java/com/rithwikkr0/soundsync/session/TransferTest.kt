package com.rithwikkr0.soundsync.session

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import kotlin.random.Random

class TransferTest {
    @Test fun verifiesMultipleChunksAndReportsVerifiedByteCount() {
        val audio = Random(12).nextBytes(TransferBytes.CHUNK * 2 + 97)
        val (hash, length) = TransferBytes.digest(audio.inputStream())
        val output = ByteArrayOutputStream()
        var progress = 0L
        TransferBytes.receive(DataInputStream(framed(audio).inputStream()), output, length, hash) { progress = it }
        assertArrayEquals(audio, output.toByteArray())
        assertEquals(length, progress)
    }

    @Test fun rejectsCorruptionTruncationAndOversizedChunks() {
        val audio = byteArrayOf(2, 4, 6)
        val (hash, length) = TransferBytes.digest(audio.inputStream())
        val corrupt = framed(byteArrayOf(2, 4, 7))
        assertThrows(IOException::class.java) {
            TransferBytes.receive(DataInputStream(corrupt.inputStream()), ByteArrayOutputStream(), length, hash) {}
        }
        assertThrows(IOException::class.java) {
            TransferBytes.receive(DataInputStream(corrupt.copyOf(5).inputStream()), ByteArrayOutputStream(), length, hash) {}
        }
        assertThrows(IOException::class.java) {
            TransferBytes.receive(DataInputStream(corrupt.inputStream()), ByteArrayOutputStream(), 1, hash) {}
        }
    }

    private fun framed(bytes: ByteArray) = ByteArrayOutputStream().apply {
        TransferBytes.send(bytes.inputStream(), DataOutputStream(this))
    }.toByteArray()
}

