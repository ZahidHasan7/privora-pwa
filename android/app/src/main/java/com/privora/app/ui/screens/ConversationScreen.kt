package com.privora.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.weight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.privora.app.domain.model.StoredChatMessage
import com.privora.app.ui.PrivoraUiState
import com.privora.app.ui.components.BrandHeader
import com.privora.app.ui.components.PrimaryAction
import com.privora.app.ui.components.ScreenTitle
import com.privora.app.ui.components.SecondaryAction
import com.privora.app.ui.components.StatusCard
import com.privora.app.ui.components.SurfaceCard
import com.privora.app.ui.theme.Canvas
import com.privora.app.ui.theme.Ink
import com.privora.app.ui.theme.MutedInk
import com.privora.app.ui.theme.Primary
import com.privora.app.ui.theme.Surface

@Composable
internal fun ConversationScreen(
    state: PrivoraUiState,
    onBack: () -> Unit,
    onVerify: () -> Unit,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onEndConversation: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().background(Canvas).padding(horizontal = 18.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        BrandHeader(eyebrow = "PRIVATE CHAT", onBack = onBack)
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Conversation", color = Ink, fontSize = 25.sp, fontWeight = FontWeight.Bold)
                Text(
                    if (state.isConnected) "End-to-end encrypted session" else "Secure pairing in progress",
                    color = MutedInk, fontSize = 12.sp,
                )
            }
            Text(if (state.isConnected) "CONNECTED" else "CONNECTING", color = Primary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        }
        if (state.statusMessage.isNotBlank()) StatusCard(state.statusMessage, state.statusIsError)

        if (!state.isConnected && state.messages.isEmpty()) {
            SurfaceCard {
                Text("Pairing securely", color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "PRIVORA is completing the invitation handshake. Messages remain unavailable until both devices confirm the session.",
                    color = MutedInk, fontSize = 13.sp, lineHeight = 20.sp,
                )
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            items(state.messages, key = StoredChatMessage::id) { message ->
                ChatMessageBubble(message)
            }
        }

        OutlinedTextField(
            value = state.draftMessage,
            onValueChange = onDraftChange,
            modifier = Modifier.fillMaxWidth(),
            enabled = state.isConnected && !state.isLoading,
            shape = RoundedCornerShape(16.dp),
            placeholder = { Text(if (state.isConnected) "Write an encrypted message" else "Available after secure pairing") },
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { if (state.isConnected) onSend() }),
        )
        PrimaryAction(
            text = if (state.isLoading) "Sending…" else "Send encrypted message",
            onClick = onSend,
            enabled = state.isConnected && !state.isLoading && state.draftMessage.isNotBlank(),
        )
        SecondaryAction(text = "Verify safety number", onClick = onVerify)
        SecondaryAction(text = "End conversation", onClick = onEndConversation)
    }
}

@Composable
private fun ChatMessageBubble(message: StoredChatMessage) {
    val arrangement = if (message.isOutgoing) Arrangement.End else Arrangement.Start
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = arrangement) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.86f)
                .background(if (message.isOutgoing) Primary else Surface, RoundedCornerShape(16.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Text(message.text, color = if (message.isOutgoing) Surface else Ink, fontSize = 14.sp, lineHeight = 20.sp)
            Text(
                message.deliveryStatus.uppercase(),
                color = if (message.isOutgoing) Surface.copy(alpha = 0.72f) else MutedInk,
                fontSize = 9.sp,
                modifier = Modifier.align(Alignment.End).padding(top = 5.dp),
            )
        }
    }
}
