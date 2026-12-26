package com.privora.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.Composable
import com.privora.app.BuildConfig
import com.privora.app.ui.PrivoraUiState
import com.privora.app.ui.components.BrandHeader
import com.privora.app.ui.components.PrimaryAction
import com.privora.app.ui.components.ScreenTitle
import com.privora.app.ui.components.SecondaryAction
import com.privora.app.ui.components.SectionLabel
import com.privora.app.ui.components.StatusCard
import com.privora.app.ui.components.SurfaceCard
import com.privora.app.ui.theme.Canvas
import com.privora.app.ui.theme.Ink
import com.privora.app.ui.theme.MutedInk
import com.privora.app.ui.theme.Primary
import com.privora.app.ui.theme.PrimaryText

@Composable
internal fun HomeScreen(
    state: PrivoraUiState,
    onRelayChange: (String) -> Unit,
    onValidateRelay: () -> Unit,
    onCreateInvite: () -> Unit,
    onJoinInvite: () -> Unit,
    onResumeConversation: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().background(Canvas)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp, vertical = 26.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        BrandHeader(eyebrow = "END-TO-END ENCRYPTED CHAT")
        ScreenTitle(
            title = "Your conversations stay yours.",
            subtitle = "A private, account-free messenger using the Signal protocol for device-to-device encryption.",
        )
        if (state.isConversationActive) {
            StatusCard(
                message = if (state.isConnected) "Your encrypted conversation is active on this device." else "A conversation is saved on this device and is still pairing or reconnecting.",
            )
            PrimaryAction(text = "Resume conversation", onClick = onResumeConversation)
        } else {
            if (state.usesDefaultRelay) {
                SurfaceCard {
                    SectionLabel("Relay connection")
                    Text(
                        "This build uses its built-in relay at ${state.relayUrl}. You do not need to enter or validate an address.",
                        color = MutedInk, fontSize = 12.sp, lineHeight = 18.sp,
                    )
                }
            } else SurfaceCard {
                SectionLabel("Relay connection")
                Text(
                    "The relay delivers encrypted packets. It does not receive message plaintext, but it can observe metadata such as IP address, timing and packet size.",
                    color = MutedInk, fontSize = 12.sp, lineHeight = 18.sp,
                )
                OutlinedTextField(
                    value = state.relayUrl,
                    onValueChange = onRelayChange,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("HTTPS relay URL") },
                    placeholder = { Text("https://relay.example.com") },
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Primary),
                )
                SecondaryAction(text = "Validate relay address", onClick = onValidateRelay)
                if (state.relayIsValid) {
                    Text("Relay URL format looks valid.", color = PrimaryText, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionLabel("Start a private conversation")
                PrimaryAction(text = "Create a one-time invitation", onClick = onCreateInvite)
                SecondaryAction(text = "Join with an invitation code", onClick = onJoinInvite)
            }
        }
        SurfaceCard {
            SectionLabel("Privacy model")
            Text("End-to-end encryption", color = Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text("Messages are encrypted on your device with the Signal protocol before they are sent to the relay.", color = MutedInk, fontSize = 12.sp, lineHeight = 18.sp)
            Spacer(Modifier.height(2.dp))
            Text("Device-bound local state", color = Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text("Signal keys, ratchet state, queued packets and chat history are stored in an encrypted file protected by Android Keystore and excluded from Android backup.", color = MutedInk, fontSize = 12.sp, lineHeight = 18.sp)
        }
        if (state.statusMessage.isNotBlank()) StatusCard(state.statusMessage, state.statusIsError)
        Text("PRIVORA • ANDROID DEVELOPMENT BUILD ${BuildConfig.VERSION_NAME}", color = MutedInk, fontSize = 10.sp, letterSpacing = 1.3.sp)
    }
}
