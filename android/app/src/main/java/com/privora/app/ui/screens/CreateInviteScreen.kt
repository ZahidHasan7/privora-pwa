package com.privora.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalClipboardManager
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
import com.privora.app.ui.theme.PrimaryText

@Composable
internal fun CreateInviteScreen(
    state: PrivoraUiState,
    onBack: () -> Unit,
    onCreate: () -> Unit,
) {
    val clipboardManager = LocalClipboardManager.current
    Column(
        modifier = Modifier.fillMaxSize().background(Canvas)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp, vertical = 26.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        BrandHeader(eyebrow = "NEW CONVERSATION", onBack = onBack)
        ScreenTitle(
            title = if (state.generatedInviteCode.isBlank()) "Create an invitation." else "Share your invitation.",
            subtitle = "Create a single-use encrypted invitation. The code expires after 24 hours and should be shared privately.",
        )
        SurfaceCard {
            Text("Invitation details", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text(
                "The Signal pre-key bundle is encrypted before it reaches the relay. The relay can still observe connection metadata, timing and packet sizes. Compare safety numbers after pairing.",
                color = MutedInk, fontSize = 13.sp, lineHeight = 21.sp,
            )
        }
        if (state.generatedInviteCode.isNotBlank()) {
            SurfaceCard {
                Text("One-time invitation code", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                OutlinedTextField(
                    value = state.generatedInviteCode,
                    onValueChange = {},
                    readOnly = true,
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 4,
                    maxLines = 8,
                    textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                )
                TextButton(onClick = { clipboardManager.setText(AnnotatedString(state.generatedInviteCode)) }) {
                    Text("Copy invitation code", color = PrimaryText, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        if (state.statusMessage.isNotBlank()) StatusCard(state.statusMessage, state.statusIsError)
        PrimaryAction(
            text = when {
                state.isLoading -> "Creating invitation…"
                state.generatedInviteCode.isNotBlank() -> "Create another invitation"
                else -> "Create secure invitation"
            },
            onClick = onCreate,
            enabled = !state.isLoading && state.generatedInviteCode.isBlank(),
        )
    }
}
