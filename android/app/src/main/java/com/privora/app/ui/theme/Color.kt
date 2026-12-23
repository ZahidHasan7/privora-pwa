package com.privora.app.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

internal data class PrivoraColors(
    val ink: Color,
    val mutedInk: Color,
    val canvas: Color,
    val surface: Color,
    val primary: Color,
    val primaryPressed: Color,
    val primaryText: Color,
    val onPrimary: Color,
    val accent: Color,
    val border: Color,
    val warningBackground: Color,
    val warningInk: Color,
    val errorBackground: Color,
    val errorInk: Color,
)

// Light palette. Matches pwa/styles.css :root.
internal val LightPrivoraColors = PrivoraColors(
    ink = Color(0xFF172522),
    mutedInk = Color(0xFF66756F),
    canvas = Color(0xFFF5F7F4),
    surface = Color(0xFFFFFFFF),
    primary = Color(0xFF1F5147),
    primaryPressed = Color(0xFF173F37),
    primaryText = Color(0xFF1F5147),
    onPrimary = Color(0xFFFFFFFF),
    accent = Color(0xFFD5E9DE),
    border = Color(0xFFE1E8E2),
    warningBackground = Color(0xFFFFF3D9),
    warningInk = Color(0xFF79551A),
    errorBackground = Color(0xFFFCE8E6),
    errorInk = Color(0xFF9A302A),
)

// Dark palette. Matches pwa/styles.css :root[data-theme="dark"].
internal val DarkPrivoraColors = PrivoraColors(
    ink = Color(0xFFE6F0EC),
    mutedInk = Color(0xFF9BB0A8),
    canvas = Color(0xFF0E1614),
    surface = Color(0xFF172320),
    primary = Color(0xFF2C7566),
    primaryPressed = Color(0xFF245F53),
    primaryText = Color(0xFF7FD1BC),
    onPrimary = Color(0xFFF4FBF8),
    accent = Color(0xFF243530),
    border = Color(0xFF2A3B36),
    warningBackground = Color(0xFF3A2F14),
    warningInk = Color(0xFFF0D79B),
    errorBackground = Color(0xFF3D1F1C),
    errorInk = Color(0xFFF4B4AE),
)

internal val LocalPrivoraColors = staticCompositionLocalOf { LightPrivoraColors }
internal val LocalDarkTheme = staticCompositionLocalOf { false }
internal val LocalToggleTheme = staticCompositionLocalOf<() -> Unit> { {} }

internal val Ink: Color
    @Composable @ReadOnlyComposable get() = LocalPrivoraColors.current.ink

internal val MutedInk: Color
    @Composable @ReadOnlyComposable get() = LocalPrivoraColors.current.mutedInk

internal val Canvas: Color
    @Composable @ReadOnlyComposable get() = LocalPrivoraColors.current.canvas

internal val Surface: Color
    @Composable @ReadOnlyComposable get() = LocalPrivoraColors.current.surface

internal val Primary: Color
    @Composable @ReadOnlyComposable get() = LocalPrivoraColors.current.primary

internal val PrimaryPressed: Color
    @Composable @ReadOnlyComposable get() = LocalPrivoraColors.current.primaryPressed

internal val PrimaryText: Color
    @Composable @ReadOnlyComposable get() = LocalPrivoraColors.current.primaryText

internal val OnPrimary: Color
    @Composable @ReadOnlyComposable get() = LocalPrivoraColors.current.onPrimary

internal val Accent: Color
    @Composable @ReadOnlyComposable get() = LocalPrivoraColors.current.accent

internal val Border: Color
    @Composable @ReadOnlyComposable get() = LocalPrivoraColors.current.border

internal val WarningBackground: Color
    @Composable @ReadOnlyComposable get() = LocalPrivoraColors.current.warningBackground

internal val WarningInk: Color
    @Composable @ReadOnlyComposable get() = LocalPrivoraColors.current.warningInk

internal val ErrorBackground: Color
    @Composable @ReadOnlyComposable get() = LocalPrivoraColors.current.errorBackground

internal val ErrorInk: Color
    @Composable @ReadOnlyComposable get() = LocalPrivoraColors.current.errorInk
