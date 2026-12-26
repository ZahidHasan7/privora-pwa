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
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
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
import com.privora.app.ui.theme.Primary

@Composable
internal fun JoinInviteScreen(
    state: PrivoraUiState,
    onBack: () -> Unit,
    onInviteChange: (String) -> Unit,
    onJoin: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().background(Canvas)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp, vertical = 26.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        BrandHeader(eyebrow = "JOIN CONVERSATION", onBack = onBack)
        ScreenTitle(
            title = "Enter an invite code.",
            subtitle = "Paste the one-time invitation shared by your contact. The app will verify its embedded identity hash before creating a session.",
        )
        SurfaceCard {
            Text("One-time code", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            OutlinedTextField(
                value = state.inviteCode,
                onValueChange = onInviteChange,
                modifier = Modifier.fillMaxWidth(),
                minLines = 4,
                maxLines = 7,
                label = { Text("Invitation code") },
                placeholder = { Text("Paste INVITE code here") },
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Primary),
            )
            Text("Only HTTPS relay URLs are accepted. The invitation's sealed Signal bundle is checked before the remote identity is trusted.", color = MutedInk, fontSize = 12.sp, lineHeight = 18.sp)
        }
        if (state.statusMessage.isNotBlank()) StatusCard(state.statusMessage, state.statusIsError)
        PrimaryAction(
            text = if (state.isLoading) "Connecting securely…" else "Connect securely",
            onClick = onJoin,
            enabled = !state.isLoading && state.inviteCode.isNotBlank(),
        )
    }
}
