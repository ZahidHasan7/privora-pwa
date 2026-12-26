package com.privora.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.privora.app.ui.PrivoraUiState
import com.privora.app.ui.components.BrandHeader
import com.privora.app.ui.components.PrimaryAction
import com.privora.app.ui.components.ScreenTitle
import com.privora.app.ui.components.StatusCard
import com.privora.app.ui.components.SurfaceCard
import com.privora.app.ui.theme.Canvas
import com.privora.app.ui.theme.Ink
import com.privora.app.ui.theme.MutedInk

@Composable
internal fun VerificationScreen(
    state: PrivoraUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().background(Canvas)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp, vertical = 26.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        BrandHeader(eyebrow = "IDENTITY VERIFICATION", onBack = onBack)
        ScreenTitle(
            title = "Verify your contact.",
            subtitle = "Compare the complete safety number with your contact in person or through a separate trusted channel. Never rely on a number sent in this chat.",
        )
        SurfaceCard {
            Text("Signal safety number", color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(
                state.safetyNumber.ifBlank { if (state.isLoading) "Generating…" else "Not available" },
                color = Ink,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                lineHeight = 28.sp,
            )
            Text("A safety number is derived from the identity keys and stable participant identifiers. Any change should be treated as a security warning until re-verified.", color = MutedInk, fontSize = 12.sp, lineHeight = 19.sp)
        }
        if (state.statusMessage.isNotBlank()) StatusCard(state.statusMessage, state.statusIsError)
        PrimaryAction(text = if (state.isLoading) "Generating…" else "Refresh safety number", onClick = onRefresh, enabled = !state.isLoading)
    }
}
