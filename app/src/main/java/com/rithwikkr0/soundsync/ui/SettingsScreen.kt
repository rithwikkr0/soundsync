package com.rithwikkr0.soundsync.ui

import android.os.Build
import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rithwikkr0.soundsync.R
import com.rithwikkr0.soundsync.data.Settings
import com.rithwikkr0.soundsync.session.Role

@Composable
internal fun SettingsScreen(
    vm: SoundViewModel,
    prefs: Settings,
    role: Role,
    audio: Boolean,
    audioSettings: Boolean,
    askAudio: () -> Unit,
    notifications: Boolean,
    notificationSettings: Boolean,
    askNotifications: () -> Unit,
) {
    val context = LocalContext.current
    val cache by vm.cache.collectAsStateWithLifecycle()
    var nickname by rememberSaveable(prefs.nickname) { mutableStateOf(prefs.nickname) }
    var capacity by remember { mutableStateOf(false) }
    var clear by rememberSaveable { mutableStateOf(false) }
    if (clear) AlertDialog(onDismissRequest = { clear = false },
        title = { Text(stringResource(R.string.clear_cache)) },
        text = { Text(stringResource(R.string.clear_cache_copy)) },
        confirmButton = {
            TextButton({ clear = false; vm.playback { clearCache() } }) { Text(stringResource(R.string.clear)) }
        }, dismissButton = {
            TextButton({ clear = false }) { Text(stringResource(R.string.cancel)) }
        })
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.settings), style = MaterialTheme.typography.headlineMedium)
        OutlinedTextField(nickname, { nickname = it.take(40) }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.nickname)) },
            supportingText = { Text(stringResource(R.string.nickname_copy)) }, singleLine = true)
        OutlinedButton({ vm.saveSettings { it.copy(nickname = nickname.trim()) } },
            enabled = nickname.trim() != prefs.nickname) { Text(stringResource(R.string.save_nickname)) }
        Box {
            OutlinedButton({ capacity = true }) {
                Text(stringResource(R.string.guest_limit) + "  ·  " + pluralStringResource(R.plurals.guest_limit_count, prefs.maxGuests, prefs.maxGuests))
            }
            DropdownMenu(capacity, { capacity = false }) {
                (1..4).forEach { count ->
                    DropdownMenuItem(text = { Text(pluralStringResource(R.plurals.guest_limit_count, count, count)) }, onClick = {
                        vm.saveSettings { it.copy(maxGuests = count) }
                        capacity = false
                    })
                }
            }
        }
        SettingToggle(R.string.light_theme, prefs.light) { checked -> vm.saveSettings { it.copy(light = checked) } }
        if (Build.VERSION.SDK_INT >= 31) {
            SettingToggle(R.string.dynamic_colors, prefs.dynamic) { checked -> vm.saveSettings { it.copy(dynamic = checked) } }
        }
        SettingToggle(R.string.auto_delete, prefs.autoDelete) { checked -> vm.saveSettings { it.copy(autoDelete = checked) } }
        SettingToggle(R.string.diagnostics, prefs.diagnostics) { checked -> vm.saveSettings { it.copy(diagnostics = checked) } }
        Card {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.cache_heading), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.cache_amount, Formatter.formatFileSize(context, cache.bytes)))
                Text(androidx.compose.ui.res.pluralStringResource(R.plurals.cache_files, cache.files, cache.files))
                if (cache.stagedFiles > 0) Text(stringResource(R.string.staged_amount,
                    Formatter.formatFileSize(context, cache.stagedBytes), cache.stagedFiles))
                OutlinedButton({ clear = true }, enabled = role == Role.SOLO && (cache.files + cache.stagedFiles > 0)) {
                    Text(stringResource(R.string.clear_cache))
                }
                if (role != Role.SOLO) Text(stringResource(R.string.cache_in_use))
            }
        }
        PermissionCard(R.string.audio_permission, R.string.audio_permission_description, audio, audioSettings, askAudio)
        if (Build.VERSION.SDK_INT >= 33) PermissionCard(R.string.notification_permission,
            R.string.notification_permission_description, notifications, notificationSettings, askNotifications)
        BackgroundHelp()
    }
}

@Composable
internal fun BackgroundHelp() {
    val context = LocalContext.current
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.background_help), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.background_help_copy))
            TextButton({ context.openSettings() }) { Text(stringResource(R.string.session_help_settings)) }
        }
    }
}

