package io.github.justoplane.dailyjournal.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.justoplane.dailyjournal.BuildConfig
import io.github.justoplane.dailyjournal.drive.DriveFile
import io.github.justoplane.dailyjournal.notify.ReminderScheduler

private data class PermissionState(
    val notifications: Boolean,
    val microphone: Boolean,
    val exactAlarms: Boolean,
    val batteryExempt: Boolean,
)

private fun readPermissions(context: Context): PermissionState {
    fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
    return PermissionState(
        notifications = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || granted(Manifest.permission.POST_NOTIFICATIONS),
        microphone = granted(Manifest.permission.RECORD_AUDIO),
        exactAlarms = ReminderScheduler.canScheduleExact(context),
        batteryExempt = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: SettingsViewModel) {
    val browser by vm.browser.collectAsState()
    if (browser != null) {
        FolderBrowser(browser!!, vm)
        return
    }

    val context = LocalContext.current
    val snapshot by vm.snapshot.collectAsState(initial = null)
    val pending by vm.pendingCount.collectAsState(initial = 0)
    val recordingSince by vm.recordingSince.collectAsState()
    val recent by vm.recent.collectAsState(initial = emptyList())
    val progress by vm.progress.collectAsState()
    val queueStatus by vm.queueStatus.collectAsState(initial = null)
    val message by vm.message.collectAsState()
    val keyTest by vm.keyTest.collectAsState()

    var perms by remember { mutableStateOf(readPermissions(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { perms = readPermissions(context) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        perms = readPermissions(context)
    }
    val authLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        vm.onAuthResult(it.data)
    }

    // Ask for notifications on first launch; everything else is on demand.
    LaunchedEffect(Unit) {
        if (!perms.notifications && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    var showTimePicker by remember { mutableStateOf(false) }

    Scaffold(topBar = { TopAppBar(title = { Text("Daily Journal") }) }) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            message?.let {
                Card(Modifier.fillMaxWidth().clickable { vm.clearMessage() }) {
                    Text(it, Modifier.padding(12.dp))
                }
            }

            Section("Permissions") {
                PermissionRow("Notifications", perms.notifications) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
                PermissionRow("Microphone", perms.microphone) {
                    permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
                PermissionRow("Exact alarms", perms.exactAlarms) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        context.startActivity(
                            Intent(AndroidSettings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, "package:${context.packageName}".toUri())
                        )
                    }
                }
                PermissionRow("Unrestricted battery (optional)", perms.batteryExempt) {
                    @SuppressLint("BatteryLife")
                    val intent = Intent(
                        AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        "package:${context.packageName}".toUri(),
                    )
                    context.startActivity(intent)
                }
            }

            Section("OpenAI API key") {
                val keyState = rememberTextFieldState()
                val key = keyState.text.toString()
                Text(
                    if (snapshot?.hasOpenAiKey == true) "A key is saved. Enter a new one to replace it."
                    else "No key saved yet.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedSecureTextField(
                    state = keyState,
                    label = { Text("sk-…") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { vm.saveKey(key); keyState.clearText() }, enabled = key.isNotBlank()) { Text("Save") }
                    OutlinedButton(onClick = { vm.testKey(key) }) { Text("Test") }
                    keyTest?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }

            Section("Google account") {
                val email = snapshot?.accountEmail
                if (email == null) {
                    Button(onClick = {
                        vm.connectGoogle { pi -> authLauncher.launch(IntentSenderRequest.Builder(pi).build()) }
                    }) { Text("Connect Google Drive") }
                } else {
                    Text("Connected as $email")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            vm.connectGoogle { pi -> authLauncher.launch(IntentSenderRequest.Builder(pi).build()) }
                        }) { Text("Reconnect") }
                        OutlinedButton(onClick = { vm.disconnectGoogle() }) { Text("Disconnect") }
                    }
                }
            }

            Section("Drive folder") {
                Text(snapshot?.driveFolderName ?: "No folder chosen")
                Button(onClick = { vm.openBrowser() }, enabled = snapshot?.accountEmail != null) {
                    Text("Choose folder")
                }
            }

            Section("Reminder") {
                val s = snapshot
                if (s != null) Text("Every day at %d:%02d".format(s.reminderHour, s.reminderMinute))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { showTimePicker = true }) { Text("Change time") }
                    OutlinedButton(onClick = { vm.showTestReminder() }) { Text("Show reminder now") }
                }
            }

            Section("Status") {
                if (recordingSince != null) {
                    Text("Recording in progress", fontWeight = FontWeight.Bold)
                    Button(onClick = { vm.stopRecording() }) { Text("Stop recording") }
                } else {
                    Button(onClick = { vm.recordNow() }, enabled = perms.microphone) { Text("Record now") }
                }
                Text("Entries waiting to process: $pending")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { vm.retryNow() }) { Text("Retry now") }
                    OutlinedButton(onClick = { vm.clearNotifications() }) { Text("Clear notifications") }
                }
                snapshot?.blocked?.let {
                    Text("Paused: ${it.message}", color = MaterialTheme.colorScheme.error)
                    snapshot?.blockedDetail?.takeIf { d -> d != it.message }?.let { d ->
                        Text(d, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            Section("Recent entries") {
                ActivitySection(
                    queueStatus = queueStatus,
                    progress = progress,
                    recent = recent,
                    journalFileId = snapshot?.journalFileId,
                )
            }

            Text("Version ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.labelSmall)
        }
    }

    if (showTimePicker) {
        val s = snapshot
        val state = rememberTimePickerState(
            initialHour = s?.reminderHour ?: 21,
            initialMinute = s?.reminderMinute ?: 30,
        )
        AlertDialog(
            onDismissRequest = { showTimePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    vm.setReminderTime(state.hour, state.minute)
                    showTimePicker = false
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showTimePicker = false }) { Text("Cancel") } },
            text = { TimePicker(state = state) },
        )
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        content()
        HorizontalDivider(Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun PermissionRow(label: String, granted: Boolean, onGrant: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        if (granted) Text("Granted", color = MaterialTheme.colorScheme.primary)
        else OutlinedButton(onClick = onGrant) { Text("Grant") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FolderBrowser(state: FolderBrowserState, vm: SettingsViewModel) {
    var newFolder by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("Voice Journal") }
    androidx.activity.compose.BackHandler { vm.browserBack() }

    Scaffold(topBar = {
        TopAppBar(title = { Text(state.path.joinToString(" / ") { it.name }, maxLines = 2) })
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.browserBack() }) { Text(if (state.path.size > 1) "Back" else "Cancel") }
                Button(onClick = { vm.useCurrentFolder() }) { Text("Use this folder") }
                OutlinedButton(onClick = { newFolder = true }) { Text("New folder") }
            }
            state.error?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
            if (state.loading) {
                Row(Modifier.fillMaxWidth().padding(24.dp), horizontalArrangement = Arrangement.Center) {
                    CircularProgressIndicator()
                }
            } else if (state.children.isEmpty()) {
                Text("No folders here.", Modifier.padding(16.dp))
            }
            LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                items(state.children, key = DriveFile::id) { f ->
                    Text(
                        "📁  ${f.name}",
                        Modifier.fillMaxWidth().clickable { vm.enterFolder(f) }.padding(horizontal = 16.dp, vertical = 14.dp),
                    )
                    HorizontalDivider()
                }
            }
        }
    }
    if (newFolder) {
        AlertDialog(
            onDismissRequest = { newFolder = false },
            title = { Text("New folder") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = { vm.createFolder(name); newFolder = false }, enabled = name.isNotBlank()) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { newFolder = false }) { Text("Cancel") } },
        )
    }
}
