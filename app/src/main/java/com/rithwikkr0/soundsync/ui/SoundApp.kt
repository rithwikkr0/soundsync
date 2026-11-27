package com.rithwikkr0.soundsync.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.SystemBarStyle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.rithwikkr0.soundsync.R
import com.rithwikkr0.soundsync.data.Settings
import com.rithwikkr0.soundsync.session.Invite
import com.rithwikkr0.soundsync.session.Role

private enum class Destination(val title: Int) {
    Library(R.string.library), HostLibrary(R.string.host_library), Queue(R.string.queue), Together(R.string.together), Settings(R.string.settings)
}

@Composable
fun SoundApp(vm: SoundViewModel = viewModel()) {
    val loaded by vm.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val prefs = loaded ?: Settings()
    val colors = when {
        prefs.dynamic && Build.VERSION.SDK_INT >= 31 && prefs.light -> dynamicLightColorScheme(context)
        prefs.dynamic && Build.VERSION.SDK_INT >= 31 -> dynamicDarkColorScheme(context)
        prefs.light -> lightColorScheme(primary = Color(0xFF633DA5), background = Color(0xFFF9F6FD),
            surface = Color(0xFFF9F6FD), surfaceContainer = Color(0xFFEFE8F8))
        else -> darkColorScheme(primary = Color(0xFFCEB2FF), onPrimary = Color(0xFF36205D),
            primaryContainer = Color(0xFF40305D), onPrimaryContainer = Color(0xFFEADDFF),
            secondary = Color(0xFFA9EED3), secondaryContainer = Color(0xFF214238),
            background = Color(0xFF111017), surface = Color(0xFF111017),
            surfaceContainer = Color(0xFF1E1B27), surfaceContainerHigh = Color(0xFF282433),
            outlineVariant = Color(0xFF3C3648))
    }

    SideEffect {
        val style = if (prefs.light) SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.BLACK)
            else SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        (context as? ComponentActivity)?.enableEdgeToEdge(style, style)
    }
    MaterialTheme(colorScheme = colors) {
        Surface(Modifier.fillMaxSize()) {
            if (loaded == null) {
                Box(contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else {
                MainContent(vm, prefs)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainContent(vm: SoundViewModel, prefs: Settings) {
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val player by vm.player.collectAsStateWithLifecycle()
    val group by vm.group.collectAsStateWithLifecycle()
    val external by vm.incomingInvite.collectAsStateWithLifecycle()
    val openTogether by vm.showTogether.collectAsStateWithLifecycle()
    var pasted by rememberSaveable { mutableStateOf("") }
    var askedNetwork by rememberSaveable { mutableStateOf(false) }
    var pendingNetwork by rememberSaveable { mutableStateOf<String?>(null) }
    val name = prefs.nickname.ifBlank { android.os.Build.MODEL.take(40).ifBlank { context.getString(R.string.default_nickname) } }
    val localPermission = if (Build.VERSION.SDK_INT >= 37) Manifest.permission.ACCESS_LOCAL_NETWORK else null
    val notifyPermission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null
    var audioAllowed by remember { mutableStateOf(context.allowed(audioPermission)) }
    var notifications by remember { mutableStateOf(notifyPermission == null || context.allowed(notifyPermission)) }
    var audioRequested by rememberSaveable { mutableStateOf(false) }
    var notificationsRequested by rememberSaveable { mutableStateOf(false) }
    val askAudio = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        audioAllowed = it
        vm.refresh(it)
    }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notifications = it
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        vm.import(it, audioAllowed)
    }
    fun requestAudio() {
        if (audioRequested && !context.rationale(audioPermission)) context.openSettings()
        else {
            audioRequested = true
            askAudio.launch(audioPermission)
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        audioAllowed = context.allowed(audioPermission)
        notifications = notifyPermission == null || context.allowed(notifyPermission)
        vm.refresh(audioAllowed)
    }
    LaunchedEffect(group.notice?.sequence) {
        group.notice?.let { notice ->
            snackbar.showSnackbar(context.getString(notice.action.label, notice.name))
        }
    }
    LaunchedEffect(vm, context) {
        vm.messages.collect { (id, args) -> snackbar.showSnackbar(context.getString(id, *args.toTypedArray())) }
    }

    if (!prefs.onboarded) {
        Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
            Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())
                .widthIn(max = 640.dp).padding(24.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                Hero(R.string.app_name, R.string.welcome_copy, Icons.Rounded.Groups)
                PermissionCard(R.string.audio_permission, R.string.audio_permission_description, audioAllowed,
                    audioRequested && !context.rationale(audioPermission)) { requestAudio() }
                if (notifyPermission != null) {
                    PermissionCard(R.string.notification_permission, R.string.notification_permission_description,
                        notifications, notificationsRequested && !context.rationale(notifyPermission)) {
                        if (notificationsRequested && !context.rationale(notifyPermission)) context.openSettings()
                        else {
                            notificationsRequested = true
                            askNotifications.launch(notifyPermission)
                        }
                    }
                }
                Button({ vm.saveSettings { it.copy(onboarded = true) } }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.continue_app))
                }
            }
        }
        return
    }

    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val current = entry?.destination?.route
    val destinations = Destination.entries.filter { it != Destination.HostLibrary || group.role == Role.GUEST }
    val mainPage = Destination.entries.any { it.name == current }
    LaunchedEffect(group.role, current) {
        if (current == Destination.HostLibrary.name && group.role != Role.GUEST) {
            nav.popBackStack(Destination.Library.name, false)
        }
    }
    fun navigate(route: String) {
        if (current != route) nav.navigate(route) { launchSingleTop = true }
    }

    fun showTogether() {
        nav.navigate(Destination.Together.name) {
            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
        }
    }
    fun runNetwork(action: String) {
        when (action) {
            "host" -> vm.playback { hostGroup(name, prefs.maxGuests, prefs.autoDelete) }
            "scan" -> navigate("scan")
            else -> {
                val parsed = runCatching {
                    if (action.startsWith("manual:")) {
                        val body = action.removePrefix("manual:")
                        Invite.manual(body.substringBeforeLast(':'), body.substringAfterLast(':'))
                    } else Invite.parse(action)
                }.getOrNull()
                if (parsed == null) vm.message(R.string.invite_invalid)
                else {
                    showTogether()
                    vm.playback { joinGroup(parsed, name, prefs.autoDelete) }
                }
            }
        }
    }
    val askNetwork = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        val action = pendingNetwork
        pendingNetwork = null
        if (it && action != null) runNetwork(action)
        else if (!it) vm.message(R.string.local_network_denied)
    }
    fun withNetwork(action: String) {
        if (localPermission == null || context.allowed(localPermission)) runNetwork(action)
        else if (askedNetwork && !context.rationale(localPermission)) context.openSettings()
        else {
            askedNetwork = true
            pendingNetwork = action
            askNetwork.launch(localPermission)
        }
    }
    fun join(invite: Invite) {
        if (invite.credential.length == 6) {
            if (localPermission == null || context.allowed(localPermission)) {
                showTogether()
                vm.playback { joinGroup(invite, name, prefs.autoDelete) }
            } else {
                withNetwork("manual:${invite.host}:${invite.port}:${invite.credential}")
            }
        } else withNetwork(invite.uri)
    }

    LaunchedEffect(openTogether) {
        if (openTogether) { vm.consumeTogether(); showTogether() }
    }

    LaunchedEffect(external) {
        val raw = external ?: return@LaunchedEffect
        vm.consumeInvite()
        if (group.role != Role.SOLO) vm.message(R.string.leave_first)
        else {
            pasted = raw
            navigate("manual")
        }
    }

    BoxWithConstraints {
        val rail = maxWidth > 620.dp && maxHeight < 520.dp
        Scaffold(
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                if (mainPage) Column {
                    player.song?.let { MiniPlayer(player, { navigate("playing") },
                        group.role != Role.GUEST || group.guestPlayback || group.resume) { vm.playback { toggle() } } }
                    if (!rail) NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                        destinations.forEach { item ->
                            NavigationBarItem(selected = current == item.name, onClick = {
                                nav.navigate(item.name) {
                                    popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            }, icon = { DestinationIcon(item) }, label = { Text(stringResource(item.title)) })
                        }
                    }
                }
            },
            topBar = {
                if (mainPage) TopAppBar(title = {
                    Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
                }, colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
            },
        ) { inset ->
            Row(Modifier.fillMaxSize().padding(inset)) {
                if (rail && mainPage) NavigationRail {
                    destinations.forEach { item ->
                        NavigationRailItem(selected = current == item.name, onClick = {
                            nav.navigate(item.name) {
                                popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        }, icon = { DestinationIcon(item) }, label = { Text(stringResource(item.title)) })
                    }
                }
                NavHost(nav, startDestination = Destination.Library.name, modifier = Modifier.weight(1f)) {
                    composable(Destination.Library.name) {
                        LibraryScreen(vm, audioAllowed, { requestAudio() }) { picker.launch(arrayOf("audio/*")) }
                    }
                    composable(Destination.HostLibrary.name) {
                        if (group.role == Role.GUEST) HostLibraryScreen(vm, group)
                    }
                    composable(Destination.Queue.name) { QueueScreen(vm, player, group) }
                    composable(Destination.Together.name) {
                        TogetherScreen(vm, group, { withNetwork("host") }, { withNetwork("scan") }, {
                            pasted = ""
                            navigate("manual")
                        }, calibration = { navigate("calibration") }) {
                            if (group.waiting) {
                                Text(stringResource(R.string.preparing_song), style = MaterialTheme.typography.titleMedium)
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                if (group.role == Role.HOST && !group.strictWait) OutlinedButton({ vm.playback { startWithoutWaiting() } }) {
                                    Text(stringResource(R.string.start_without_waiting))
                                }
                            }
                            if (group.resume) Button({ vm.playback { resumeListening() } }) {
                                Text(stringResource(R.string.resume_listening))
                            }
                            if ((prefs.diagnostics || context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) &&
                                group.connection == com.rithwikkr0.soundsync.session.Connection.CONNECTED
                            ) TextButton({ navigate("diagnostics") }) {
                                Text(stringResource(R.string.diagnostics))
                            }
                        }
                    }
                    composable("scan") { ScannerScreen({ nav.popBackStack() }, {
                        pasted = ""
                        navigate("manual")
                    }, ::join) }
                    composable("manual") { ManualJoin(pasted, { nav.popBackStack() }, ::join) }
                    composable(Destination.Settings.name) {
                        SettingsScreen(vm, prefs, group.role, audioAllowed, audioRequested && !context.rationale(audioPermission),
                            { requestAudio() }, notifications, notificationsRequested && !(notifyPermission?.let(context::rationale) ?: true)) {
                            if (notificationsRequested && !(notifyPermission?.let(context::rationale) ?: true)) context.openSettings()
                            else {
                                notificationsRequested = true
                                notifyPermission?.let(askNotifications::launch)
                            }
                        }
                    }
                    composable("playing") {
                        NowPlaying(vm, player, group, { nav.popBackStack() }) {
                            if (group.role != Role.SOLO) TimingControls(group.timingMs, quick = true) { vm.playback { nudge(it) } }
                        }
                    }
                    composable("calibration") { CalibrationScreen(vm, group, { nav.popBackStack() }) }
                    composable("diagnostics") { DiagnosticsScreen(group, { nav.popBackStack() }) }
                }
            }
        }
    }
}

@Composable
private fun DestinationIcon(destination: Destination) {
    val icon = when (destination) {
        Destination.Library, Destination.HostLibrary -> Icons.Rounded.LibraryMusic
        Destination.Queue -> Icons.AutoMirrored.Rounded.QueueMusic
        Destination.Together -> Icons.Rounded.Groups
        Destination.Settings -> Icons.Rounded.Settings
    }
    Icon(icon, contentDescription = null)
}

@Composable
fun PermissionCard(title: Int, text: Int, allowed: Boolean, settings: Boolean, onClick: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(text), color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (allowed) Text(stringResource(R.string.permission_allowed), color = MaterialTheme.colorScheme.secondary)
            else OutlinedButton(onClick, Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(if (settings) R.string.open_settings else R.string.allow_permission))
            }
        }
    }
}

@Composable
fun SettingToggle(title: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = androidx.compose.ui.semantics.Role.Switch) { onChange(!checked) }
        .background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(title), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked, onCheckedChange = null)
    }
}

internal val audioPermission get() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
    else Manifest.permission.READ_EXTERNAL_STORAGE
internal fun Context.allowed(permission: String) =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
internal fun Context.rationale(permission: String) =
    (this as? ComponentActivity)?.shouldShowRequestPermissionRationale(permission) == true
internal fun Context.openSettings() = startActivity(
    Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri())
)

