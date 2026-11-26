package com.rogerstwowayradio.doorcontrol.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rogerstwowayradio.doorcontrol.MainViewModel
import com.rogerstwowayradio.doorcontrol.ScanState
import com.rogerstwowayradio.doorcontrol.data.AppSettings
import com.rogerstwowayradio.doorcontrol.data.DoorConfig
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: MainViewModel, initial: AppSettings, onBack: () -> Unit) {
    var s by remember { mutableStateOf(initial) }
    val scan by vm.scan.collectAsStateWithLifecycle()
    var showPass by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val pinValid = s.pin.isEmpty() || (s.pin.length in 4..8 && s.pin.all { it.isDigit() })
    val canSave = pinValid

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    TextButton(enabled = canSave, onClick = { vm.save(s); onBack() }) { Text("SAVE") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { pad ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(pad)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 32.dp),
        ) {
            SectionLabel("Controller")
            Group {
                // ---- automatic discovery ----
                val running = scan is ScanState.Running
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        enabled = !running,
                        onClick = { vm.scanNetwork(s.username, s.effectivePassword) },
                    ) { Text(if (running) "Searching…" else "Find controller") }
                    Spacer(Modifier.size(12.dp))
                    Text(
                        "Scans this phone's Wi-Fi network",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                when (val sc = scan) {
                    is ScanState.Running -> LinearProgressIndicator(progress = { sc.progress }, modifier = Modifier.fillMaxWidth())
                    is ScanState.Finished -> {
                        Text(sc.message, style = MaterialTheme.typography.bodyMedium)
                        sc.found.forEach { f ->
                            val selected = s.host.trim() == f.address
                            FilterChip(
                                selected = selected,
                                onClick = { s = s.copy(host = f.address); testResult = null },
                                label = {
                                    Text(
                                        f.address + if (f.needsPassword) "  ·  needs password"
                                        else "  ·  ${f.relays} relays",
                                    )
                                },
                            )
                        }
                    }
                    ScanState.Idle -> Unit
                }

                // ---- manual entry ----
                OutlinedTextField(
                    value = s.host, onValueChange = { s = s.copy(host = it) },
                    label = { Text("Controller address") },
                    placeholder = { Text("192.168.1.50") },
                    supportingText = { Text("Filled in automatically by Find, or type an IP (optional :port)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                SwitchRow("Use HTTPS", "Only if the controller has HTTPS enabled", s.useHttps) {
                    s = s.copy(useHttps = it)
                }
                SwitchRow(
                    "Controller requires a password",
                    if (s.authEnabled) "Sent with every command" else "Off - the controller is open on the shop network",
                    s.authEnabled,
                ) { s = s.copy(authEnabled = it) }
                if (s.authEnabled) {
                    OutlinedTextField(
                        value = s.username, onValueChange = { s = s.copy(username = it) },
                        label = { Text("Username") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = s.password, onValueChange = { s = s.copy(password = it) },
                        label = { Text("Control password") }, singleLine = true,
                        visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        trailingIcon = {
                            TextButton(onClick = { showPass = !showPass }) { Text(if (showPass) "Hide" else "Show") }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        enabled = !testing && s.host.isNotBlank(),
                        onClick = {
                            testing = true; testResult = null
                            scope.launch {
                                testResult = vm.testConnection(s)
                                testing = false
                            }
                        },
                    ) { Text("Test connection") }
                    if (testing) {
                        Spacer(Modifier.size(12.dp))
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                }
                testResult?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            SectionLabel("Doors")
            s.doors.forEachIndexed { idx, door ->
                DoorEditor(door) { updated ->
                    s = s.copy(doors = s.doors.toMutableList().also { it[idx] = updated })
                }
                Spacer(Modifier.size(10.dp))
            }

            SectionLabel("Operation")
            Group {
                Text("Relay pulse: ${fmtSeconds(s.pulseSeconds)}", style = MaterialTheme.typography.bodyLarge)
                Slider(
                    value = s.pulseSeconds, onValueChange = { s = s.copy(pulseSeconds = (it * 2).roundToInt() / 2f) },
                    valueRange = 0.5f..3f, steps = 4,
                )
                Text(
                    "The original setup used 1 second. Only change this if a door opener needs a longer press.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SwitchRow(
                    "Press and hold to operate",
                    if (s.holdToActivate) "Prevents pocket presses. Turn off to tap + confirm instead."
                    else "Tap a door, then confirm.",
                    s.holdToActivate,
                ) { s = s.copy(holdToActivate = it) }
                Text("Status refresh: every ${s.pollSeconds} s", style = MaterialTheme.typography.bodyLarge)
                Slider(
                    value = s.pollSeconds.toFloat(), onValueChange = { s = s.copy(pollSeconds = it.roundToInt()) },
                    valueRange = 1f..10f, steps = 8,
                )
            }

            SectionLabel("Security")
            Group {
                OutlinedTextField(
                    value = s.pin,
                    onValueChange = { v -> s = s.copy(pin = v.filter { it.isDigit() }.take(8)) },
                    label = { Text("App PIN (optional)") },
                    supportingText = {
                        Text(if (pinValid) "4–8 digits. Leave blank for no lock. Re-locks after 5 min away."
                        else "PIN must be 4–8 digits")
                    },
                    isError = !pinValid,
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            SectionLabel("Troubleshooting")
            Group {
                SwitchRow(
                    "Debug mode",
                    "Shows the activity log and controller address on the main screen",
                    s.debug,
                ) { s = s.copy(debug = it) }
            }

            Spacer(Modifier.size(24.dp))
            Text(
                "Rogers Door Control 1.3 · for ControlByWeb relay controllers",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Group(content: @Composable () -> Unit) {
    Card(shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun DoorEditor(door: DoorConfig, onChange: (DoorConfig) -> Unit) {
    Group {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Relay ${door.relay}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Text("Show", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.size(8.dp))
            Switch(checked = door.enabled, onCheckedChange = { onChange(door.copy(enabled = it)) })
        }
        OutlinedTextField(
            value = door.name, onValueChange = { onChange(door.copy(name = it.take(24))) },
            label = { Text("Door name") }, singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Text("Open/closed sensor (controller input #)", style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            (0..4).forEach { n ->
                FilterChip(
                    selected = door.sensorInput == n,
                    onClick = { onChange(door.copy(sensorInput = n)) },
                    label = { Text(if (n == 0) "None" else "$n") },
                )
            }
        }
        if (door.sensorInput != 0) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Input ON means", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(end = 4.dp))
                FilterChip(
                    selected = door.sensorOnMeansClosed,
                    onClick = { onChange(door.copy(sensorOnMeansClosed = true)) },
                    label = { Text("Closed") },
                )
                FilterChip(
                    selected = !door.sensorOnMeansClosed,
                    onClick = { onChange(door.copy(sensorOnMeansClosed = false)) },
                    label = { Text("Open") },
                )
            }
        }
    }
}
