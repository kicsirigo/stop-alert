package com.stopalert.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stopalert.app.data.prefs.AppThemeMode
import com.stopalert.app.ui.main.MainScreen
import com.stopalert.app.ui.main.MainViewModel
import com.stopalert.app.ui.theme.StopAlertTheme

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val settings by viewModel.userSettings.collectAsStateWithLifecycle()
            val systemDark = isSystemInDarkTheme()
            val darkTheme = when (settings.themeMode) {
                AppThemeMode.SYSTEM -> systemDark
                AppThemeMode.LIGHT -> false
                AppThemeMode.DARK -> true
            }
            StopAlertTheme(darkTheme = darkTheme) {
                MainScreen(viewModel = viewModel, darkTheme = darkTheme)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshAlarmVolumeWarning()
    }
}
