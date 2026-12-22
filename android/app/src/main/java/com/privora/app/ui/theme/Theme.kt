package com.privora.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

private val PrivoraColorScheme = lightColorScheme(
    primary = Primary,
    onPrimary = Surface,
    secondary = Accent,
    onSecondary = Ink,
    background = Canvas,
    onBackground = Ink,
    surface = Surface,
    onSurface = Ink,
    outline = Border,
)

@Composable
fun PrivoraTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = PrivoraColorScheme,
        content = content,
    )
}
