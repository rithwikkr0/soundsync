package com.rithwikkr0.soundsync.sync

import android.content.Context
import com.rithwikkr0.soundsync.R
import com.rithwikkr0.soundsync.data.Song
import java.io.DataOutputStream
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

internal fun calibrationSong(context: Context): Song {
    val file = File(context.cacheDir, "calibration-v1.wav")
    val rate = 16_000
    val dataSize = rate * 2 * (CLICK_DURATION / 1_000L).toInt()
    if (file.length() != dataSize + 44L) {
        val second = ByteArray(rate * 2)
        for (i in 0 until 480) {
            val fade = (1.0 - i / 480.0)
            val sample = (sin(2 * PI * 1_250 * i / rate) * fade * 9_000).toInt()
            second[i * 2] = sample.toByte()
            second[i * 2 + 1] = (sample shr 8).toByte()
        }
        DataOutputStream(file.outputStream().buffered()).use {
            it.writeBytes("RIFF")
            it.writeInt(Integer.reverseBytes(dataSize + 36))
            it.writeBytes("WAVEfmt ")
            it.writeInt(Integer.reverseBytes(16))
            it.writeShort(256)
            it.writeShort(256)
            it.writeInt(Integer.reverseBytes(rate))
            it.writeInt(Integer.reverseBytes(rate * 2))
            it.writeShort(512)
            it.writeShort(4096)
            it.writeBytes("data")
            it.writeInt(Integer.reverseBytes(dataSize))
            repeat((CLICK_DURATION / 1_000).toInt()) { _ -> it.write(second) }
        }
    }
    return Song(file.toURI().toString(), context.getString(R.string.calibration_click), durationMs = CLICK_DURATION,
        id = CALIBRATION_ID)
}

