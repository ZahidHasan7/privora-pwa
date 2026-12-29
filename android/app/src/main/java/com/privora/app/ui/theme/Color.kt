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

// Light palette. Matches pwa/styles.css :root: warm paper with deep pine.
internal val LightPrivoraColors = PrivoraColors(
    ink = Color(0xFF1B1A16),
    mutedInk = Color(0xFF6C6659),
    canvas = Color(0xFFF4F1EA),
    surface = Color(0xFFFFFDF8),
    primary = Color(0xFF1F5147),
    primaryPressed = Color(0xFF173D35),
    primaryText = Color(0xFF1F5147),
    onPrimary = Color(0xFFFFFDF8),
    accent = Color(0xFFE3EBE4),
    border = Color(0xFFE4DED2),
    warningBackground = Color(0xFFFBF3E2),
    warningInk = Color(0xFF74541B),
    errorBackground = Color(0xFFFBEAE5),
    errorInk = Color(0xFF93372C),
)

// Dark palette. Matches pwa/styles.css :root[data-theme="dark"]: true black with soft sage.
internal val DarkPrivoraColors = PrivoraColors(
    ink = Color(0xFFECE8DF),
    mutedInk = Color(0xFF9C968A),
    canvas = Color(0xFF000000),
    surface = Color(0xFF131312),
    primary = Color(0xFF2C6A5B),
    primaryPressed = Color(0xFF235749),
    primaryText = Color(0xFF93C9B6),
    onPrimary = Color(0xFFFFFFFF),
    accent = Color(0xFF1B2A25),
    border = Color(0xFF262522),
    warningBackground = Color(0xFF2B2414),
    warningInk = Color(0xFFE8CF9C),
    errorBackground = Color(0xFF2E1C18),
    errorInk = Color(0xFFF0B3A8),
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
