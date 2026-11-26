package com.rogerstwowayradio.doorcontrol

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rogerstwowayradio.doorcontrol.ui.HomeScreen
import com.rogerstwowayradio.doorcontrol.ui.LockScreen
import com.rogerstwowayradio.doorcontrol.ui.SettingsScreen
import com.rogerstwowayradio.doorcontrol.ui.theme.DoorControlTheme

class MainActivity : ComponentActivity() {

    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent { DoorControlTheme { AppRoot(vm) } }
    }

    override fun onStart() {
        super.onStart()
        vm.onForeground()
    }

    override fun onStop() {
        vm.onBackground()
        super.onStop()
    }
}

private enum class Screen { Home, Settings }

@Composable
private fun AppRoot(vm: MainViewModel) {
    val loaded by vm.settings.collectAsStateWithLifecycle()
    val settings = loaded
    if (settings == null) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
        return
    }
    if (settings.pin.isNotEmpty() && !vm.unlocked) {
        LockScreen(pinLength = settings.pin.length, onSubmit = vm::tryUnlock)
        return
    }

    var screen by rememberSaveable { mutableStateOf(Screen.Home) }
    when (screen) {
        Screen.Home -> HomeScreen(vm, settings, onOpenSettings = { screen = Screen.Settings })
        Screen.Settings -> {
            BackHandler { screen = Screen.Home }
            SettingsScreen(vm, settings, onBack = { screen = Screen.Home })
        }
    }
}
