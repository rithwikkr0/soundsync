package com.rithwikkr0.soundsync.playback

import android.content.Context
import androidx.core.content.edit
import com.rithwikkr0.soundsync.data.Song
import org.json.JSONArray

internal class PlaybackJournal(context: Context) {
    private val prefs = context.getSharedPreferences("playback_journal", Context.MODE_PRIVATE)
    private var saved: QueueRecovery? = null

    data class QueueRecovery(val queue: List<Song>, val index: Int, val position: Long, val repeat: RepeatMode)

    fun read(): QueueRecovery = runCatching {
        val items = JSONArray(prefs.getString("queue", "[]"))
        QueueRecovery(List(items.length()) { Song.fromJson(items.getJSONObject(it)) },
            prefs.getInt("index", -1), prefs.getLong("position", 0),
            RepeatMode.valueOf(prefs.getString("repeat", RepeatMode.OFF.name) ?: RepeatMode.OFF.name))
    }.getOrElse { QueueRecovery(emptyList(), -1, 0, RepeatMode.OFF) }.also { saved = it }

    fun save(value: QueueRecovery) {
        val last = saved
        if (last == value) return
        prefs.edit {
            if (value.queue != last?.queue) putString("queue", JSONArray().apply {
                value.queue.forEach { put(it.json()) }
            }.toString())
            putInt("index", value.index)
            putLong("position", value.position)
            putString("repeat", value.repeat.name)
        }
        saved = value
    }

    fun session(role: String) { prefs.edit { putString("session", role) } }

    fun interruptedRole(): String = prefs.getString("session", "").orEmpty()
}

