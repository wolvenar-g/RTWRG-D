package com.rogerstwowayradio.doorcontrol.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rogerstwowayradio.doorcontrol.R

@Composable
fun LockScreen(pinLength: Int, onSubmit: (String) -> Boolean) {
    var entered by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }

    fun press(d: String) {
        if (entered.length >= pinLength) return
        error = false
        entered += d
        if (entered.length == pinLength) {
            if (!onSubmit(entered)) { error = true; entered = "" }
        }
    }

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BrandMark(size = 84)
        Spacer(Modifier.size(16.dp))
        Text(stringResource(R.string.company_name), style = MaterialTheme.typography.headlineSmall)
        Text(
            if (error) "Wrong PIN, try again" else "Enter PIN to operate doors",
            color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.size(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            repeat(pinLength) { i ->
                val filled = i < entered.length
                Box(
                    Modifier.size(14.dp)
                        .border(2.dp, MaterialTheme.colorScheme.primary, CircleShape)
                        .background(if (filled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.background, CircleShape),
                )
            }
        }
        Spacer(Modifier.size(28.dp))
        val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("", "0", "⌫"))
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                row.forEach { key ->
                    when (key) {
                        "" -> Spacer(Modifier.size(76.dp))
                        "⌫" -> TextButton(
                            onClick = { entered = entered.dropLast(1) },
                            modifier = Modifier.size(76.dp),
                        ) { Text("⌫", fontSize = 24.sp) }
                        else -> FilledTonalButton(
                            onClick = { press(key) },
                            shape = CircleShape,
                            modifier = Modifier.size(76.dp),
                        ) { Text(key, fontSize = 26.sp) }
                    }
                }
            }
        }
    }
}
