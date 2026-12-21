package com.stopalert.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.stopalert.app.data.prefs.AppLanguage
import com.stopalert.app.data.prefs.AppThemeMode
import com.stopalert.app.ui.main.MainScreen
import com.stopalert.app.ui.main.MainViewModel
import com.stopalert.app.ui.theme.EnglishStrings
import com.stopalert.app.ui.theme.HungarianStrings
import com.stopalert.app.ui.theme.LocalAppStrings
import com.stopalert.app.ui.theme.StopAlertTheme
import java.util.Locale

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
            val systemIsHu = Locale.getDefault().language.equals("hu", ignoreCase = true)
            val strings = when (settings.language) {
                AppLanguage.HU -> HungarianStrings
                AppLanguage.EN -> EnglishStrings
                AppLanguage.SYSTEM -> if (systemIsHu) HungarianStrings else EnglishStrings
            }
            CompositionLocalProvider(LocalAppStrings provides strings) {
                StopAlertTheme(darkTheme = darkTheme) {
                    MainScreen(viewModel = viewModel, darkTheme = darkTheme)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshAlarmVolumeWarning()
    }
}
