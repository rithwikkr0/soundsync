package com.rithwikkr0.soundsync.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.FlashlightOff
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.rithwikkr0.soundsync.R
import com.rithwikkr0.soundsync.session.Invite
import kotlinx.coroutines.delay

@Composable
fun ScannerScreen(back: () -> Unit, manual: () -> Unit, join: (Invite) -> Unit) {
    val context = LocalContext.current
    val cameraExists = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
    var allowed by remember { mutableStateOf(context.allowed(Manifest.permission.CAMERA)) }
    var requested by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var lastCode by remember { mutableStateOf("") }
    var complete by remember { mutableStateOf(false) }
    var torch by rememberSaveable { mutableStateOf(false) }
    var hasTorch by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { allowed = context.allowed(Manifest.permission.CAMERA) }
    LaunchedEffect(lastCode) {
        if (lastCode.isNotEmpty()) {
            delay(2_000)
            lastCode = ""
        }
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (allowed && cameraExists && !complete) {
            CameraPreview(torch, { hasTorch = it }, { error = R.string.camera_unavailable }) { raw ->
                if (complete || lastCode == raw) return@CameraPreview
                lastCode = raw
                val invite = runCatching { Invite.parse(raw) }.getOrNull()
                if (invite == null) error = R.string.invite_invalid
                else {
                    error = null
                    complete = true
                    join(invite)
                }
            }
            val color = MaterialTheme.colorScheme.primary
            Canvas(Modifier.fillMaxSize()) {
                val edge = size.minDimension * 0.64f
                drawRoundRect(color, Offset((size.width - edge) / 2, (size.height - edge) / 2),
                    Size(edge, edge), CornerRadius(24.dp.toPx()), style = Stroke(3.dp.toPx()))
            }
        }
        val controls = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp)
        Column(if (allowed && cameraExists) controls else controls.verticalScroll(rememberScrollState())) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                FilledTonalIconButton(back) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back))
                }
                Surface(shape = MaterialTheme.shapes.large) {
                    Text(stringResource(R.string.scan_invite), Modifier.padding(12.dp), style = MaterialTheme.typography.titleLarge)
                }
                Spacer(Modifier.weight(1f))
                if (allowed && cameraExists && hasTorch) FilledTonalIconButton({ torch = !torch }) {
                    Icon(if (torch) Icons.Rounded.FlashlightOff else Icons.Rounded.FlashlightOn,
                        stringResource(if (torch) R.string.torch_off else R.string.torch_on))
                }
            }
            if (allowed && cameraExists) Spacer(Modifier.weight(1f)) else Spacer(Modifier.height(18.dp))
            Surface(shape = MaterialTheme.shapes.large, tonalElevation = 5.dp) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                    if (!cameraExists) Text(stringResource(R.string.camera_unavailable))
                    else if (!allowed) {
                        PermissionCard(R.string.camera_permission, R.string.camera_permission_copy, false,
                            requested && !context.rationale(Manifest.permission.CAMERA)) {
                            if (requested && !context.rationale(Manifest.permission.CAMERA)) context.openSettings()
                            else {
                                requested = true
                                permission.launch(Manifest.permission.CAMERA)
                            }
                        }
                    } else Text(stringResource(R.string.scan_copy))
                    OutlinedButton(manual, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.manual_or_paste))
                    }
                }
            }
        }
    }
}

@androidx.annotation.OptIn(ExperimentalGetImage::class)
@Composable
private fun CameraPreview(torch: Boolean, onTorch: (Boolean) -> Unit, failed: () -> Unit, decoded: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val onDecode by rememberUpdatedState(decoded)
    val onError by rememberUpdatedState(failed)
    val latestTorch by rememberUpdatedState(onTorch)
    val view = remember(context) {
        PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
    }
    var camera by remember { mutableStateOf<androidx.camera.core.Camera?>(null) }
    AndroidView(factory = { view }, Modifier.fillMaxSize())
    DisposableEffect(view, lifecycle) {
        val executor = ContextCompat.getMainExecutor(context)
        val scanner = BarcodeScanning.getClient(BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE).build())
        val provider = ProcessCameraProvider.getInstance(context)
        var active = true
        var bound: ProcessCameraProvider? = null
        val imageAnalysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        val preview = Preview.Builder().build().apply { setSurfaceProvider(view.surfaceProvider) }
        provider.addListener({
            if (!active) return@addListener
            runCatching {
                val source = provider.get()
                bound = source
                imageAnalysis.setAnalyzer(executor) { image ->
                    val media = image.image
                    if (media == null) image.close()
                    else {
                        scanner.process(InputImage.fromMediaImage(media, image.imageInfo.rotationDegrees))
                            .addOnSuccessListener(executor) { barcodes ->
                                if (active) barcodes.firstNotNullOfOrNull { it.rawValue }?.let(onDecode)
                            }.addOnFailureListener(executor) { if (active) onError() }
                            .addOnCompleteListener(executor) { image.close() }
                    }
                }
                camera = source.bindToLifecycle(lifecycle, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageAnalysis)
                latestTorch(camera?.cameraInfo?.hasFlashUnit() == true)
            }.onFailure { onError() }
        }, executor)
        onDispose {
            active = false
            imageAnalysis.clearAnalyzer()
            bound?.unbind(preview, imageAnalysis)
            scanner.close()
        }
    }
    LaunchedEffect(camera, torch) { camera?.cameraControl?.enableTorch(torch) }
}

@Composable
fun ManualJoin(initial: String, back: () -> Unit, join: (Invite) -> Unit) {
    var pasted by rememberSaveable(initial) { mutableStateOf(initial) }
    var address by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
        .verticalScroll(rememberScrollState()).padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) }
            Text(stringResource(R.string.join_session), style = MaterialTheme.typography.headlineMedium)
        }
        OutlinedTextField(pasted, { pasted = it; error = false }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.invite_link)) }, singleLine = true)
        OutlinedButton({
            runCatching { Invite.parse(pasted) }.onSuccess(join).onFailure { error = true }
        }, enabled = pasted.isNotBlank()) { Text(stringResource(R.string.join_with_link)) }
        HorizontalDivider()
        Text(stringResource(R.string.manual_copy), style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(address, { address = it; error = false }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.host_address_with_port)) }, singleLine = true)
        OutlinedTextField(code, { code = it.filter { c -> c in '0'..'9' }.take(6); error = false }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.short_code)) }, singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
        if (error) Text(stringResource(R.string.invite_invalid), color = MaterialTheme.colorScheme.error)
        Button({
            runCatching { Invite.manual(address, code) }.onSuccess(join).onFailure { error = true }
        }, enabled = address.isNotBlank() && code.length == 6) { Text(stringResource(R.string.join_session)) }
    }
}

