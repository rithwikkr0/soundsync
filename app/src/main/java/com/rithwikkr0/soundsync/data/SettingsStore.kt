package com.rithwikkr0.soundsync.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.map

private val Context.preferences by preferencesDataStore("sound_settings")

data class Settings(
    val onboarded: Boolean = false,
    val nickname: String = "",
    val light: Boolean = false,
    val dynamic: Boolean = false,
    val maxGuests: Int = 4,
    val autoDelete: Boolean = true,
    val diagnostics: Boolean = false,
    val guestPlayback: Boolean = true,
    val guestQueue: Boolean = true,
)

class SettingsStore(context: Context) {
    private val store = context.preferences
    val settings = store.data.map(::read)

    private fun read(p: Preferences) =
        Settings(p[onboarded] ?: false, p[nickname].orEmpty(), p[light] ?: false,
            p[dynamic] ?: false, p[maxGuests] ?: 4, p[autoDelete] ?: true, p[diagnostics] ?: false, p[guestPlayback] ?: true, p[guestQueue] ?: true)

    suspend fun update(transform: (Settings) -> Settings) {
        store.edit {
            val value = transform(read(it))
            it[onboarded] = value.onboarded
            it[nickname] = value.nickname
            it[light] = value.light
            it[dynamic] = value.dynamic
            it[maxGuests] = value.maxGuests.coerceIn(1, 4)
            it[autoDelete] = value.autoDelete
            it[diagnostics] = value.diagnostics
            it[guestPlayback] = value.guestPlayback
            it[guestQueue] = value.guestQueue
        }
    }

    fun timing(device: String) = store.data.map { it[offset(device)] ?: 0 }

    suspend fun setTiming(device: String, value: Int) {
        store.edit { it[offset(device)] = value.coerceIn(-500, 500) }
    }

    private fun offset(device: String) = intPreferencesKey("timing_$device")

    private companion object {
        val onboarded = booleanPreferencesKey("onboarded")
        val nickname = stringPreferencesKey("nickname")
        val light = booleanPreferencesKey("light")
        val dynamic = booleanPreferencesKey("dynamic")
        val maxGuests = intPreferencesKey("max_guests")
        val autoDelete = booleanPreferencesKey("delete_transfers")
        val diagnostics = booleanPreferencesKey("diagnostics")
        val guestPlayback = booleanPreferencesKey("guest_playback")
        val guestQueue = booleanPreferencesKey("guest_queue")
    }
}

