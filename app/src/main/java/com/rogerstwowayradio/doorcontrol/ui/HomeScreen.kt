package com.rogerstwowayradio.doorcontrol.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rogerstwowayradio.doorcontrol.Conn
import com.rogerstwowayradio.doorcontrol.MainViewModel
import com.rogerstwowayradio.doorcontrol.ScanState
import com.rogerstwowayradio.doorcontrol.data.AppSettings
import com.rogerstwowayradio.doorcontrol.data.DoorConfig
import com.rogerstwowayradio.doorcontrol.data.LogEntry
import com.rogerstwowayradio.doorcontrol.ui.theme.OkGreen
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val timeFmt: DateTimeFormatter =
    DateTimeFormatter.ofPattern("EEE MMM d · h:mm:ss a", Locale.US).withZone(ZoneId.systemDefault())

@Composable
fun HomeScreen(vm: MainViewModel, settings: AppSettings, onOpenSettings: () -> Unit) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val scan by vm.scan.collectAsStateWithLifecycle()
    val log by vm.log.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var confirmDoor by remember { mutableStateOf<DoorConfig?>(null) }

    LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }

    val doors = settings.doors.filter { it.enabled }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { pad ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 148.dp), // 2 columns even on 360dp phones,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp,
                top = pad.calculateTopPadding() + 8.dp,
                bottom = pad.calculateBottomPadding() + 24.dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                BrandHeader(ui.conn) {
                    IconButton(onClick = vm::refresh) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Refresh status")
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings")
                    }
                }
            }

            // Only shown while there's no saved controller: searching, or search came up empty.
            when (val c = ui.conn) {
                Conn.Searching -> item(span = { GridItemSpan(maxLineSpan) }) {
                    SearchingCard((scan as? ScanState.Running)?.progress ?: 0f)
                }
                is Conn.NotConfigured -> item(span = { GridItemSpan(maxLineSpan) }) {
                    SetupCard(c.reason, onSearchAgain = vm::autoFind, onOpenSettings = onOpenSettings)
                }
                else -> Unit
            }

            if (settings.debug) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        "DEBUG · controller ${settings.host.ifBlank { "(none)" }}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            items(doors, key = { it.relay }) { door ->
                DoorCard(
                    door = door,
                    status = vm.statusFor(door, ui),
                    busy = door.relay in ui.busyRelays,
                    holdToActivate = settings.holdToActivate,
                    onActivate = { vm.activate(door) },
                    onRequestConfirm = { confirmDoor = door },
                )
            }

            if (settings.debug) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel("Recent activity", Modifier.weight(1f))
                    if (log.isNotEmpty()) {
                        TextButton(onClick = vm::clearLog, modifier = Modifier.padding(top = 12.dp)) { Text("Clear") }
                    }
                }
            }
            if (log.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        "No door activity yet on this phone.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(log.take(20), span = { GridItemSpan(maxLineSpan) }) { LogRow(it) }
            }
            }
        }
    }

    confirmDoor?.let { door ->
        AlertDialog(
            onDismissRequest = { confirmDoor = null },
            title = { Text("Operate ${door.name}?") },
            text = { Text("This pulses relay ${door.relay} for ${fmtSeconds(settings.pulseSeconds)}. Make sure the doorway is clear.") },
            confirmButton = {
                Button(onClick = { vm.activate(door); confirmDoor = null }) { Text("Operate") }
            },
            dismissButton = { TextButton(onClick = { confirmDoor = null }) { Text("Cancel") } },
        )
    }
}

fun fmtSeconds(s: Float): String =
    if (s % 1f == 0f) "${s.toInt()} second" + (if (s == 1f) "" else "s") else "$s seconds"

@Composable
private fun SearchingCard(progress: Float) {
    Card(shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(20.dp)) {
            Text("Looking for the door controller…", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.size(10.dp))
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun SetupCard(reason: String, onSearchAgain: () -> Unit, onOpenSettings: () -> Unit) {
    Card(shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(20.dp)) {
            Text("Door controller not found", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.size(6.dp))
            Text(
                reason,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.size(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onSearchAgain, colors = ButtonDefaults.buttonColors()) { Text("Search again") }
                OutlinedButton(onClick = onOpenSettings) { Text("Settings") }
            }
        }
    }
}

@Composable
private fun LogRow(e: LogEntry) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(8.dp).background(
                if (e.ok) OkGreen else MaterialTheme.colorScheme.error, CircleShape,
            ),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(e.text, style = MaterialTheme.typography.bodyMedium)
            Text(
                timeFmt.format(Instant.ofEpochMilli(e.time)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
