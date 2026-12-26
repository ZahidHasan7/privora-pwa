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
// Based on ui-ux-pro-max "Minimalism & Swiss Style": messenger blue + online green.
internal val LightPrivoraColors = PrivoraColors(
    ink = Color(0xFF0F172A),
    mutedInk = Color(0xFF475569),
    canvas = Color(0xFFF8FAFC),
    surface = Color(0xFFFFFFFF),
    primary = Color(0xFF2563EB),
    primaryPressed = Color(0xFF1D4ED8),
    primaryText = Color(0xFF2563EB),
    onPrimary = Color(0xFFFFFFFF),
    accent = Color(0xFFD1FAE5),
    border = Color(0xFFE2E8F0),
    warningBackground = Color(0xFFFFF3D9),
    warningInk = Color(0xFF79551A),
    errorBackground = Color(0xFFFCE8E6),
    errorInk = Color(0xFF9A302A),
)

// Dark palette. Matches pwa/styles.css :root[data-theme="dark"].
internal val DarkPrivoraColors = PrivoraColors(
    ink = Color(0xFFE2E8F0),
    mutedInk = Color(0xFF94A3B8),
    canvas = Color(0xFF0F172A),
    surface = Color(0xFF1E293B),
    primary = Color(0xFF3B82F6),
    primaryPressed = Color(0xFF2563EB),
    primaryText = Color(0xFF60A5FA),
    onPrimary = Color(0xFFFFFFFF),
    accent = Color(0xFF134E4A),
    border = Color(0xFF334155),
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
