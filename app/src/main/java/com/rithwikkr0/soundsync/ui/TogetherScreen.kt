package com.rithwikkr0.soundsync.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.QrCode
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.rithwikkr0.soundsync.R
import com.rithwikkr0.soundsync.session.Accuracy
import com.rithwikkr0.soundsync.session.Connection
import com.rithwikkr0.soundsync.session.Device
import com.rithwikkr0.soundsync.session.GroupState
import com.rithwikkr0.soundsync.session.Role
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun TogetherScreen(
    vm: SoundViewModel,
    group: GroupState,
    startHost: () -> Unit,
    scan: () -> Unit,
    manual: () -> Unit,
    calibration: () -> Unit = {},
    sessionExtras: @Composable () -> Unit = {},
) {
    var ending by rememberSaveable { mutableStateOf(false) }
    val host = group.role == Role.HOST
    val close = if (host) R.string.end_session else R.string.leave_session
    if (ending) AlertDialog(onDismissRequest = { ending = false }, title = { Text(stringResource(close)) },
        text = { Text(stringResource(if (host) R.string.end_copy else R.string.leave_copy)) },
        confirmButton = { TextButton({ vm.playback { endGroup() }; ending = false }) { Text(stringResource(close)) } },
        dismissButton = { TextButton({ ending = false }) { Text(stringResource(R.string.cancel)) } })
    LazyColumn(
        Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Hero(R.string.together, R.string.together_copy, Icons.Rounded.Groups) }
        if (group.role == Role.SOLO) {
            group.error?.let { error -> item { Text(stringResource(error), color = MaterialTheme.colorScheme.error) } }
            item {
                Card {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.host_heading), style = MaterialTheme.typography.titleLarge)
                        Text(stringResource(R.string.host_copy))
                        Button(startHost, Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Rounded.QrCode, null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.host_session))
                        }
                    }
                }
            }
            item {
                Card {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.join_heading), style = MaterialTheme.typography.titleLarge)
                        Text(stringResource(R.string.join_copy))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(scan, Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.QrCodeScanner, null)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.join_session))
                            }
                            OutlinedButton(manual, Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.manual_join))
                            }
                        }
                    }
                }
            }
        } else {
            if (group.connection != Connection.CONNECTED) item {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(stringResource(group.connection.label()), style = MaterialTheme.typography.titleMedium)
            }
            if (host && group.connection == Connection.CONNECTED) {
                item {
                    if (group.invite != null) InviteCard(vm, group)
                    else EmptyState(Icons.Rounded.Wifi, R.string.no_lan, R.string.no_lan_copy)
                }
                item {
                    SettingToggle(R.string.guests_control_playback, group.guestPlayback) { allowed ->
                        vm.saveSettings { it.copy(guestPlayback = allowed) }
                    }
                    SettingToggle(R.string.guests_edit_queue, group.guestQueue) { allowed ->
                        vm.saveSettings { it.copy(guestQueue = allowed) }
                    }
                }
            }
            if (!host && group.connection == Connection.CONNECTED) item {
                Text(stringResource(R.string.guest_connected), style = MaterialTheme.typography.titleLarge)
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (group.connection == Connection.CONNECTED) {
                        OutlinedButton(calibration, Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.adjust_timing))
                        }
                    }
                    sessionExtras()
                }
            }
            if (group.devices.isNotEmpty()) item {
                Text(stringResource(R.string.listening_devices), style = MaterialTheme.typography.titleLarge)
            }
            items(group.devices, key = { it.id }) { DeviceCard(it) }
            item { OutlinedButton({ ending = true }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(close)) } }
        }
        item { Text(stringResource(R.string.hotspot_audio_tip), style = MaterialTheme.typography.bodySmall) }
        item { BackgroundHelp() }
    }
}

@Composable
private fun InviteCard(vm: SoundViewModel, group: GroupState) {
    val value = group.invite ?: return
    val context = LocalContext.current
    val image by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, value.uri) {
        this.value = withContext(Dispatchers.Default) { qrBitmap(value.uri).asImageBitmap() }
    }
    var selecting by remember { mutableStateOf(false) }
    Card {
        Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.session_invite), style = MaterialTheme.typography.titleLarge)
            Box(Modifier.widthIn(max = 248.dp).fillMaxWidth().aspectRatio(1f), contentAlignment = Alignment.Center) {
                val qr = image
                if (qr == null) CircularProgressIndicator()
                else Image(qr, stringResource(R.string.qr_description), Modifier.fillMaxSize(), filterQuality = FilterQuality.None)
            }
            Text(stringResource(R.string.short_code), style = MaterialTheme.typography.labelLarge)
            Text(group.shortCode.orEmpty(), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.host_address_format, group.address.orEmpty()))
            if (group.addresses.size > 1) Box {
                TextButton({ selecting = true }) { Text(stringResource(R.string.change_address)) }
                DropdownMenu(selecting, { selecting = false }) {
                    group.addresses.forEach { address ->
                        DropdownMenuItem(text = { Text(stringResource(R.string.interface_address, address.ip, address.interfaceName)) },
                            onClick = { selecting = false; vm.playback { sessionAddress(address.ip) } })
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText(context.getString(R.string.invite_link), value.uri))
                }) { Text(stringResource(R.string.copy_invite)) }
                TextButton({ vm.playback { renewInvite() } }) { Text(stringResource(R.string.renew_invite)) }
            }
        }
    }
}

private fun qrBitmap(value: String): Bitmap {
    val edge = 560
    val matrix = QRCodeWriter().encode(value, BarcodeFormat.QR_CODE, edge, edge,
        mapOf(EncodeHintType.MARGIN to 4, EncodeHintType.CHARACTER_SET to "UTF-8"))
    val pixels = IntArray(edge * edge) { index ->
        if (matrix[index % edge, index / edge]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
    }
    return Bitmap.createBitmap(pixels, edge, edge, Bitmap.Config.ARGB_8888)
}

@Composable
private fun DeviceCard(device: Device) {
    Card {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Rounded.Headphones, null, tint = MaterialTheme.colorScheme.secondary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(device.name, style = MaterialTheme.typography.titleMedium)
                Text(stringResource(if (device.role == Role.HOST) R.string.host_role else R.string.guest_role)
                    + "  ·  " + stringResource(device.connection.label()))
                if (device.rttMs != null && device.offsetMs != null) {
                    Text(stringResource(R.string.device_clock, device.rttMs, device.offsetMs),
                        style = MaterialTheme.typography.bodySmall)
                }
                device.progress?.let { amount ->
                    Text(stringResource(R.string.transfer_percent, amount))
                    LinearProgressIndicator(progress = { amount / 100f }, modifier = Modifier.fillMaxWidth())
                }
                device.issue?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                Text(stringResource(when (device.accuracy) {
                    Accuracy.SYNCING -> R.string.syncing
                    Accuracy.IN_SYNC -> R.string.in_sync
                    Accuracy.DRIFTING -> R.string.drifting
                }), color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

private fun Connection.label() = when (this) {
    Connection.JOINING -> R.string.connecting
    Connection.CONNECTED -> R.string.connected
    Connection.RECONNECTING -> R.string.reconnecting
}

