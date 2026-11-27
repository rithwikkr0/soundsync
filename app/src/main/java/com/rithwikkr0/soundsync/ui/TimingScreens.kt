package com.rithwikkr0.soundsync.ui

import android.Manifest
import android.content.ClipData
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.rithwikkr0.soundsync.R
import com.rithwikkr0.soundsync.session.GroupState
import com.rithwikkr0.soundsync.session.Role

@Composable
fun CalibrationScreen(vm: SoundViewModel, group: GroupState, back: () -> Unit) {
    val context = LocalContext.current
    val permission = if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_CONNECT else null
    var allowed by remember { mutableStateOf(permission == null || context.allowed(permission)) }
    var asked by rememberSaveable { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
        vm.playback { refreshTiming() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        allowed = permission == null || context.allowed(permission)
        vm.playback { refreshTiming() }
    }
    TimingPage(R.string.adjust_timing, back) {
        Hero(R.string.adjust_timing, R.string.calibration_copy, Icons.Rounded.Headphones)
        if (group.role == Role.HOST) {
            Button({ vm.playback { calibration(!group.calibrating) } }) {
                Text(stringResource(if (group.calibrating) R.string.calibration_stop else R.string.calibration_start))
            }
        } else if (!group.calibrating) Text(stringResource(R.string.calibration_wait))
        TimingControls(group.timingMs, set = { value -> vm.playback { setTiming(value) } }) { vm.playback { nudge(it) } }
        Text(stringResource(R.string.advance_earlier), color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (permission != null && !allowed) {
            PermissionCard(R.string.bluetooth_permission, R.string.bluetooth_permission_copy, false,
                asked && !context.rationale(permission)) {
                if (asked && !context.rationale(permission)) context.openSettings()
                else {
                    asked = true
                    ask.launch(permission)
                }
            }
        }
    }
}

@Composable
fun TimingControls(value: Int, quick: Boolean = false, set: ((Int) -> Unit)? = null, adjust: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(R.string.advance_value, value), style = MaterialTheme.typography.titleMedium)
        if (!quick && set != null) Slider(value.toFloat(), { set(it.toInt()) },
            valueRange = -500f..500f, modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!quick) NudgeButton(-10, R.string.nudge_minus_ten, adjust)
            NudgeButton(-1, R.string.nudge_minus_one, adjust)
            NudgeButton(1, R.string.nudge_plus_one, adjust)
            if (!quick) NudgeButton(10, R.string.nudge_plus_ten, adjust)
        }
    }
}

@Composable
private fun NudgeButton(value: Int, label: Int, adjust: (Int) -> Unit) {
    OutlinedButton({ adjust(value) }, Modifier.heightIn(min = 48.dp),
        contentPadding = PaddingValues(horizontal = 6.dp)) { Text(stringResource(label)) }
}

@Composable
fun DiagnosticsScreen(vm: SoundViewModel, group: GroupState, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    TimingPage(R.string.diagnostics, back) {
        val reading = group.sync
        val metrics = group.metrics
        Text(reading.drift?.let { stringResource(R.string.drift_value, it) }
            ?: stringResource(R.string.drift_pending), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(if (reading.buffering) R.string.buffering else R.string.buffer_ready))
        Text(stringResource(R.string.audio_underruns, metrics.underruns, metrics.underrunEstimateMs))
        Text(stringResource(R.string.underrun_estimate_help, metrics.feedDelayMs), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.playback_speed_value, metrics.speed))
        Text(stringResource(R.string.correction_rates, metrics.speedPerMinute, metrics.seeksPerMinute))
        Text(stringResource(if (metrics.transferRunning) R.string.transfer_active else R.string.transfer_idle,
            metrics.transferBytesPerSecond / 1024))
        metrics.latestSelectionMs?.let { Text(stringResource(R.string.selection_time, it)) }
        OutlinedButton(onClick = {
            val text = vm.diagnosticsText() ?: return@OutlinedButton
            scope.launch {
                runCatching {
                    val file = withContext(Dispatchers.IO) {
                        val directory = File(context.cacheDir, "diagnostics").apply { mkdirs() }
                        File(directory, "SoundSync-diagnostics.txt").apply { writeText(text) }
                    }
                    val uri = FileProvider.getUriForFile(context, context.packageName + ".diagnostics", file)
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = ClipData.newRawUri(file.name, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(send, context.getString(R.string.export_diagnostics)))
                }.onFailure { vm.message(R.string.diagnostics_export_failed) }
            }
        }) { Text(stringResource(R.string.export_diagnostics)) }
        if (group.transferEvents.isNotEmpty()) {
            Text(stringResource(R.string.transfer_events), style = MaterialTheme.typography.titleMedium)
            group.transferEvents.takeLast(18).asReversed().forEach { event ->
                val size = android.text.format.Formatter.formatFileSize(androidx.compose.ui.platform.LocalContext.current, event.bytes)
                Text(stringResource(when (event.kind) {
                    com.rithwikkr0.soundsync.session.TransferEventKind.PREFETCH -> R.string.prefetch_started
                    com.rithwikkr0.soundsync.session.TransferEventKind.READY -> R.string.transfer_verified
                    com.rithwikkr0.soundsync.session.TransferEventKind.DELETE -> R.string.transfer_deleted
                }, event.title, size), style = MaterialTheme.typography.bodySmall)
            }
        }
        group.devices.forEach { device ->
            if (device.rttMs != null && device.offsetMs != null) {
                ListItem(headlineContent = { Text(device.name) }, supportingContent = {
                    Text(stringResource(R.string.device_clock, device.rttMs, device.offsetMs))
                })
            }
        }
        HorizontalDivider()
        if (reading.corrections.isEmpty()) Text(stringResource(R.string.no_corrections))
        reading.corrections.forEach { Text(stringResource(it.event, it.argument)) }
    }
}

@Composable
private fun TimingPage(title: Int, back: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
        .verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) }
            Text(stringResource(title), style = MaterialTheme.typography.titleLarge)
        }
        content()
    }
}

