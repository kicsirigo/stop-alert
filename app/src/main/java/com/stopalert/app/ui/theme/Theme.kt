package com.stopalert.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val TransitAmber = Color(0xFFF59E0B)
private val TransitAmberDark = Color(0xFFD97706)
private val DeepSlate = Color(0xFF0F172A)
private val SlateSurface = Color(0xFF1E293B)
private val SlateContainer = Color(0xFF334155)
private val AlarmCrimson = Color(0xFFEF4444)
private val EmeraldSafe = Color(0xFF10B981)

private val DarkColorScheme = darkColorScheme(
    primary = TransitAmber,
    onPrimary = Color(0xFF1C1400),
    primaryContainer = Color(0xFF452C00),
    onPrimaryContainer = Color(0xFFFFE0A3),
    secondary = EmeraldSafe,
    onSecondary = Color(0xFF002114),
    secondaryContainer = Color(0xFF452C00),
    onSecondaryContainer = Color(0xFFFFE0A3),
    background = DeepSlate,
    onBackground = Color(0xFFF1F5F9),
    surface = SlateSurface,
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = SlateContainer,
    onSurfaceVariant = Color(0xFFCBD5E1),
    error = AlarmCrimson,
    onError = Color(0xFFF1F5F9)
)

private val LightColorScheme = lightColorScheme(
    primary = TransitAmberDark,
    onPrimary = Color(0xFF1C1400),
    primaryContainer = Color(0xFFFEF3C7),
    onPrimaryContainer = Color(0xFF451A03),
    secondary = Color(0xFF059669),
    onSecondary = Color(0xFFF1F5F9),
    secondaryContainer = Color(0xFFFEF3C7),
    onSecondaryContainer = Color(0xFF451A03),
    background = Color(0xFFF1F5F9),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFFBFDFE),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE2E8F0),
    onSurfaceVariant = Color(0xFF475569),
    error = Color(0xFFDC2626),
    onError = Color(0xFFF1F5F9)
)

@Composable
fun StopAlertTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}
