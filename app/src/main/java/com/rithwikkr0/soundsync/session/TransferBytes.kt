package com.rithwikkr0.soundsync.session

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

internal object TransferBytes {
    const val CHUNK = 64 * 1024
    const val MAX_SIZE = 2L * 1024 * 1024 * 1024

    fun digest(input: InputStream, output: OutputStream? = null, tick: (Long) -> Unit = {}): Pair<String, Long> {
        val digest = MessageDigest.getInstance("SHA-256")
        val block = ByteArray(CHUNK)
        var size = 0L
        while (true) {
            val count = input.read(block)
            if (count < 0) break
            size += count
            if (size > MAX_SIZE) throw IOException("Audio file exceeds supported size")
            digest.update(block, 0, count)
            output?.write(block, 0, count)
            tick(size)
        }
        return digest.digest().hex() to size
    }

    fun send(input: InputStream, output: DataOutputStream, tick: (Int) -> Unit = {}) {
        val block = ByteArray(CHUNK)
        while (true) {
            val count = input.read(block)
            if (count < 0) break
            if (count == 0) continue
            output.writeInt(count)
            output.write(block, 0, count)
            tick(count)
        }
        output.writeInt(0)
        output.flush()
    }

    fun receive(
        input: DataInputStream,
        output: OutputStream,
        size: Long,
        hash: String,
        tick: (Long) -> Unit,
    ) {
        if (size !in 1..MAX_SIZE) throw IOException("Invalid offer size")
        val digest = MessageDigest.getInstance("SHA-256")
        val block = ByteArray(CHUNK)
        var received = 0L
        while (true) {
            val count = input.readInt()
            if (count == 0) break
            if (count !in 1..CHUNK || received + count > size) throw IOException("Invalid audio chunk")
            input.readFully(block, 0, count)
            output.write(block, 0, count)
            digest.update(block, 0, count)
            received += count
            tick(received)
        }
        if (received != size || digest.digest().hex() != hash) throw IOException("Audio hash verification failed")
    }
}

