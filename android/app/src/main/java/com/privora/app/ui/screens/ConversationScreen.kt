package com.privora.app.ui.screens

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.net.Uri
import android.text.format.DateFormat
import android.widget.ImageView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.draw.scale
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import com.privora.app.data.crypto.CryptoPrimitives
import com.privora.app.data.network.GifResult
import com.privora.app.domain.model.StoredChatMessage
import com.privora.app.domain.model.REACTION_EMOJIS
import com.privora.app.ui.PrivoraUiState
import com.privora.app.ui.audio.VoicePlayer
import com.privora.app.ui.audio.VoiceRecorder
import com.privora.app.ui.components.BrandHeader
import com.privora.app.ui.components.CompactAction
import com.privora.app.ui.components.StatusCard
import com.privora.app.ui.components.SurfaceCard
import com.privora.app.ui.media.ImageCompressor
import com.privora.app.ui.theme.Border
import com.privora.app.ui.theme.Canvas
import com.privora.app.ui.theme.ErrorInk
import com.privora.app.ui.theme.Ink
import com.privora.app.ui.theme.MutedInk
import com.privora.app.ui.theme.OnPrimary
import com.privora.app.ui.theme.Primary
import com.privora.app.ui.theme.PrimaryText
import com.privora.app.ui.theme.Surface
import kotlinx.coroutines.delay
import java.util.Date
import kotlin.math.roundToInt

private const val MAX_VOICE_SECONDS = 30
private const val MAX_VOICE_BYTES = 64 * 1024

private fun formatDuration(seconds: Double): String {
    val total = maxOf(0, seconds.roundToInt())
    return "${total / 60}:${(total % 60).toString().padStart(2, '0')}"
}

private fun formatMessageTime(context: Context, epochMs: Long): String {
    val date = Date(epochMs)
    val time = DateFormat.getTimeFormat(context).format(date)
    val sameDay = DateFormat.format("yyyyMMdd", date) == DateFormat.format("yyyyMMdd", Date())
    return if (sameDay) time else "${DateFormat.getMediumDateFormat(context).format(date)} $time"
}

@Composable
internal fun ConversationScreen(
    state: PrivoraUiState,
    onBack: () -> Unit,
    onVerify: () -> Unit,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    replyToMessageId: String? = null,
    onReplyTo: (String) -> Unit = {},
    onClearReply: () -> Unit = {},
    onSendVoice: (String, String, Double) -> Unit,
    onPickPicture: (Uri, Boolean) -> Unit,
    onOpenGifs: () -> Unit,
    onCloseGifs: () -> Unit,
    onGifQueryChange: (String) -> Unit,
    onSearchGifs: () -> Unit,
    onSendGif: (GifResult) -> Unit,
    onLoadGif: suspend (String) -> ByteArray?,
    onOpenViewOnce: (String) -> Unit,
    onReact: (String, String) -> Unit,
    onEndConversation: () -> Unit,
    onTogglePush: () -> Unit = {},
    onConfirmPush: () -> Unit = {},
    onDismissPushConsent: () -> Unit = {},
    onToggleGif: () -> Unit = {},
    onDismissGifConsent: () -> Unit = {},
) {
    val context = LocalContext.current
    val recorder = remember { VoiceRecorder(context) }
    val player = remember { VoicePlayer(context) }
    val listState = rememberLazyListState()
    var isRecording by remember { mutableStateOf(false) }
    var recordElapsedMs by remember { mutableLongStateOf(0L) }
    var playingId by remember { mutableStateOf<String?>(null) }
    var playbackPositionMs by remember { mutableStateOf(0) }
    var voiceError by remember { mutableStateOf("") }
    var reactingId by remember { mutableStateOf<String?>(null) }
    var openedViewOnceId by remember { mutableStateOf<String?>(null) }
    var pictureMenuOpen by remember { mutableStateOf(false) }

    val finishRecording: () -> Unit = {
        val recording = recorder.stop()
        isRecording = false
        if (recording == null) {
            voiceError = "The recording was empty."
        } else if (recording.sizeBytes > MAX_VOICE_BYTES) {
            voiceError = "Voice message is too long. Keep it under $MAX_VOICE_SECONDS seconds."
        } else {
            voiceError = ""
            onSendVoice(recording.audioBase64, recording.mime, recording.durationSeconds)
        }
    }
    val currentFinishRecording by rememberUpdatedState(finishRecording)

    val micPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            if (recorder.start()) {
                isRecording = true
                recordElapsedMs = 0L
            } else {
                voiceError = "Voice recording could not start on this device."
            }
        } else {
            voiceError = "Microphone access was blocked. Allow microphone access and try again."
        }
    }

    var pendingViewOnce by remember { mutableStateOf(false) }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            voiceError = ""
            onPickPicture(uri, pendingViewOnce)
        }
        pendingViewOnce = false
    }

    val startRecording: () -> Unit = {
        voiceError = ""
        if (state.isConnected && !state.isLoading && !isRecording) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                if (recorder.start()) {
                    isRecording = true
                    recordElapsedMs = 0L
                } else {
                    voiceError = "Voice recording could not start on this device."
                }
            } else {
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    val cancelRecording: () -> Unit = {
        recorder.cancel()
        isRecording = false
        recordElapsedMs = 0L
    }

    val togglePlayback: (StoredChatMessage) -> Unit = { message ->
        voiceError = ""
        if (playingId == message.id) {
            player.stop()
            playingId = null
        } else {
            val data = message.audioBase64
            val started = if (data != null) {
                player.play(data, message.audioMime.orEmpty()) { playingId = null }
            } else {
                false
            }
            if (started) {
                playingId = message.id
                playbackPositionMs = 0
            } else {
                playingId = null
                voiceError = "This voice message cannot be played."
            }
        }
    }

    // Stop the recorder automatically at the length limit.
    LaunchedEffect(isRecording) {
        while (isRecording) {
            recordElapsedMs = recorder.elapsedMs
            if (recordElapsedMs >= MAX_VOICE_SECONDS * 1000L) {
                currentFinishRecording()
                break
            }
            delay(100)
        }
    }

    // Track playback time for the progress label.
    LaunchedEffect(playingId) {
        while (playingId != null) {
            playbackPositionMs = player.positionMs
            delay(200)
        }
        playbackPositionMs = 0
    }

    // Cancel recording if the session drops while recording.
    LaunchedEffect(state.isConnected) {
        if (!state.isConnected && isRecording) cancelRecording()
    }

    // Keep the newest message on screen.
    val leadingItems = 2 +
        (if (state.statusMessage.isNotBlank()) 1 else 0) +
        (if (voiceError.isNotBlank()) 1 else 0) +
        (if (!state.isConnected && state.messages.isEmpty()) 1 else 0)
    LaunchedEffect(state.messages.size, state.messages.lastOrNull()?.id) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem(leadingItems + state.messages.size - 1)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            recorder.cancel()
            player.stop()
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(Canvas)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                BrandHeader(eyebrow = "PRIVATE CHAT", onBack = onBack)
            }
            item {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Conversation", color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        Text(
                            if (state.isConnected) "End-to-end encrypted session" else "Secure pairing in progress",
                            color = MutedInk, fontSize = 12.sp,
                        )
                    }
                    Text(if (state.isConnected) "CONNECTED" else "CONNECTING", color = PrimaryText, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
            if (state.statusMessage.isNotBlank()) {
                item { StatusCard(state.statusMessage, state.statusIsError) }
            }
            if (voiceError.isNotBlank()) {
                item { StatusCard(voiceError, true) }
            }
            if (!state.isConnected && state.messages.isEmpty()) {
                item {
                    SurfaceCard {
                        Text("Pairing securely", color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "PRIVORA is completing the invitation handshake. Messages remain unavailable until both devices confirm the session.",
                            color = MutedInk, fontSize = 13.sp, lineHeight = 20.sp,
                        )
                    }
                }
            }
            items(state.messages, key = StoredChatMessage::id) { message ->
                ChatMessageBubble(
                    message = message,
                    replyTarget = state.messages.firstOrNull { it.id == message.replyToId },
                    isPlaying = playingId == message.id,
                    playbackPositionMs = if (playingId == message.id) playbackPositionMs else 0,
                    showReactionPicker = reactingId == message.id,
                    onTogglePlay = { togglePlayback(message) },
                    onToggleReactionPicker = {
                        reactingId = if (reactingId == message.id) null else message.id
                    },
                    onReply = { onReplyTo(message.id) },
                    viewOnceOpen = openedViewOnceId == message.id,
                    onShowViewOnce = { openedViewOnceId = message.id },
                    onCloseViewOnce = {
                        openedViewOnceId = null
                        onOpenViewOnce(message.id)
                    },
                    onReact = { emoji ->
                        reactingId = null
                        onReact(message.id, emoji)
                    },
                )
            }
        }

        if (replyToMessageId != null) {
            val replyTarget = state.messages.firstOrNull { it.id == replyToMessageId }
            SurfaceCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "Replying to: ${replySnippet(replyTarget)}",
                        color = MutedInk,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    CompactAction(text = "Cancel", onClick = onClearReply)
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = state.draftMessage,
                onValueChange = onDraftChange,
                modifier = Modifier.weight(1f),
                enabled = state.isConnected && !state.isLoading && !isRecording,
                maxLines = 4,
                shape = RoundedCornerShape(16.dp),
                placeholder = { Text(if (state.isConnected) "Write a message" else "Pairing…") },
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { if (state.isConnected && !state.isLoading && !isRecording) onSend() }),
            )
            Button(
                onClick = onSend,
                enabled = state.isConnected && !state.isLoading && !isRecording && state.draftMessage.isNotBlank(),
                modifier = Modifier.heightIn(min = 56.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Primary,
                    contentColor = OnPrimary,
                    disabledContainerColor = com.privora.app.ui.theme.Accent,
                    disabledContentColor = MutedInk,
                ),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
            ) {
                Text(if (state.isLoading) "…" else "Send", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            }
        }

        if (isRecording) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "Recording… ${formatDuration(recordElapsedMs / 1000.0)} / ${formatDuration(MAX_VOICE_SECONDS.toDouble())}",
                    color = ErrorInk,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                CompactAction(text = "Stop", onClick = finishRecording)
                CompactAction(text = "Cancel", onClick = cancelRecording)
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CompactAction(
                    text = "🎤 Voice",
                    onClick = startRecording,
                    modifier = Modifier.weight(1f),
                    enabled = state.isConnected && !state.isLoading,
                )
                CompactAction(
                    text = "📷 Picture",
                    onClick = { pictureMenuOpen = true },
                    modifier = Modifier.weight(1f),
                    enabled = state.isConnected && !state.isLoading,
                )
                CompactAction(
                    text = "🎞 GIF",
                    onClick = onOpenGifs,
                    modifier = Modifier.weight(1f),
                    enabled = state.isConnected && !state.isLoading,
                )
                CompactAction(
                    text = "🔐 Verify",
                    onClick = onVerify,
                    modifier = Modifier.weight(1f),
                    enabled = !state.isLoading,
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CompactAction(
                text = if (state.pushEnabled) "Push: ON" else "Push: OFF",
                onClick = onTogglePush,
                modifier = Modifier.weight(1f),
            )
            CompactAction(
                text = "End conversation",
                onClick = onEndConversation,
                modifier = Modifier.weight(1f),
                enabled = !state.isLoading,
            )
        }
    }

    if (state.pushConsentPending) {
        PushConsentDialog(onAccept = onConfirmPush, onDecline = onDismissPushConsent)
    }

    if (state.gifConsentPending) {
        GifConsentDialog(
            onAccept = {
                onToggleGif()
                onOpenGifs()
            },
            onDecline = onDismissGifConsent,
        )
    }

    if (state.gifOpen) {
        GifPickerDialog(
            state = state,
            onClose = onCloseGifs,
            onQueryChange = onGifQueryChange,
            onSearch = onSearchGifs,
            onSend = onSendGif,
            onLoadGif = onLoadGif,
        )
    }

    if (pictureMenuOpen) {
        Dialog(onDismissRequest = { pictureMenuOpen = false }) {
            Surface(shape = RoundedCornerShape(20.dp), color = Surface) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Send a picture", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, modifier = Modifier.weight(1f))
                        CompactAction(text = "Close", onClick = { pictureMenuOpen = false })
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CompactAction(
                            text = "Picture",
                            onClick = {
                                pictureMenuOpen = false
                                pendingViewOnce = false
                                imagePicker.launch("image/*")
                            },
                            modifier = Modifier.weight(1f),
                            enabled = state.isConnected && !state.isLoading,
                        )
                        CompactAction(
                            text = "View once",
                            onClick = {
                                pictureMenuOpen = false
                                pendingViewOnce = true
                                imagePicker.launch("image/*")
                            },
                            modifier = Modifier.weight(1f),
                            enabled = state.isConnected && !state.isLoading,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PushConsentDialog(onAccept: () -> Unit, onDecline: () -> Unit) {
    Dialog(onDismissRequest = onDecline) {
        Surface(shape = RoundedCornerShape(20.dp), color = Surface) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Push notification privacy notice", color = Ink, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text(
                    "Enabling push notifications sends your device's Firebase Cloud Messaging token to the relay server. This token is a persistent device identifier that the relay operator can use to track this device across conversations.",
                    color = MutedInk, fontSize = 13.sp, lineHeight = 20.sp,
                )
                Text(
                    "Google's FCM infrastructure will also know that this device uses PRIVORA. Message content is never included in push notifications.",
                    color = MutedInk, fontSize = 13.sp, lineHeight = 20.sp,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CompactAction(text = "Decline", onClick = onDecline, modifier = Modifier.weight(1f))
                    Button(
                        onClick = onAccept,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Primary, contentColor = OnPrimary),
                    ) {
                        Text("Accept risk", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun GifConsentDialog(onAccept: () -> Unit, onDecline: () -> Unit) {
    Dialog(onDismissRequest = onDecline) {
        Surface(shape = RoundedCornerShape(20.dp), color = Surface) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("GIF search privacy notice", color = Ink, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text(
                    "GIF search sends your search terms in plaintext to the relay server, which forwards them to an external GIF provider. The relay operator and the provider can see what you search for.",
                    color = MutedInk, fontSize = 13.sp, lineHeight = 20.sp,
                )
                Text(
                    "Search terms like \"birthday\" or \"sorry\" can reveal conversation context. Only enable this if you trust the relay operator with this metadata.",
                    color = MutedInk, fontSize = 13.sp, lineHeight = 20.sp,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CompactAction(text = "Decline", onClick = onDecline, modifier = Modifier.weight(1f))
                    Button(
                        onClick = onAccept,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Primary, contentColor = OnPrimary),
                    ) {
                        Text("Accept risk", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun GifPickerDialog(
    state: PrivoraUiState,
    onClose: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onSend: (GifResult) -> Unit,
    onLoadGif: suspend (String) -> ByteArray?,
) {
    Dialog(onDismissRequest = onClose) {
        Surface(shape = RoundedCornerShape(20.dp), color = Surface) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("GIFs from GIPHY", color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    CompactAction(text = "Close", onClick = onClose)
                }
                Text(
                    "Search terms are sent to the relay and GIF provider in plaintext.",
                    color = ErrorInk,
                    fontSize = 10.sp,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = state.gifQuery,
                        onValueChange = onQueryChange,
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        enabled = !state.gifLoading,
                        placeholder = { Text("Search GIFs") },
                        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                    )
                    CompactAction(
                        text = if (state.gifLoading) "…" else "Search",
                        onClick = onSearch,
                        enabled = !state.gifLoading && state.gifQuery.isNotBlank(),
                    )
                }
                if (state.gifError.isNotBlank()) {
                    Text(state.gifError, color = ErrorInk, fontSize = 12.sp)
                }
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(state.gifResults, key = { it.id }) { gif ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(enabled = !state.gifLoading) { onSend(gif) }
                                .padding(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            GifPreview(path = gif.previewPath, onLoadGif = onLoadGif)
                            Text(gif.title.ifBlank { "GIF" }, color = Ink, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GifPreview(path: String, onLoadGif: suspend (String) -> ByteArray?) {
    val bitmap = produceState<ImageBitmap?>(null, path) {
        val bytes = onLoadGif(path)
        value = bytes?.let { data ->
            runCatching { BitmapFactory.decodeByteArray(data, 0, data.size)?.asImageBitmap() }.getOrNull()
        }
    }.value
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.heightIn(min = 56.dp, max = 96.dp).fillMaxWidth(0.4f).clip(RoundedCornerShape(10.dp)),
        )
    } else {
        Box(
            modifier = Modifier.heightIn(min = 56.dp).fillMaxWidth(0.4f).background(Canvas, RoundedCornerShape(10.dp)),
        )
    }
}

@Composable
private fun MessageImage(
    bytes: ByteArray?,
    mime: String?,
    contentDescription: String,
    textColor: Color,
    modifier: Modifier = Modifier,
) {
    if (bytes == null) {
        Text("Picture could not be shown.", color = textColor, fontSize = 13.sp)
        return
    }
    if (mime == "image/gif") {
        val drawable = remember(bytes) {
            runCatching { ImageDecoder.decodeDrawable(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))) }.getOrNull()
        }
        if (drawable is AnimatedImageDrawable) {
            LaunchedEffect(drawable) { drawable.start() }
            AndroidView(
                factory = { context ->
                    ImageView(context).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        adjustViewBounds = true
                    }
                },
                update = { view -> view.setImageDrawable(drawable) },
                modifier = modifier,
            )
            return
        }
    }
    val bitmap = remember(bytes) {
        runCatching { ImageCompressor.decodeOriented(bytes)?.asImageBitmap() }.getOrNull()
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap,
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = modifier,
        )
    } else {
        Text("Picture could not be shown.", color = textColor, fontSize = 13.sp)
    }
}

private fun replySnippet(message: StoredChatMessage?): String {
    val text = when {
        message == null -> "Original message not available"
        message.kind == "image" -> "Picture"
        message.kind == "voice" -> "Voice message"
        else -> message.text.trim().ifEmpty { "Message" }
    }
    return if (text.length > 60) text.take(60) + "…" else text
}

@Composable
private fun linkifyMessageText(text: String, linkColor: Color): androidx.compose.ui.text.AnnotatedString {
    val uriHandler = LocalUriHandler.current
    return remember(text, linkColor, uriHandler) {
        buildAnnotatedString {
            val urlRegex = Regex("(https?://[^\\s<]+|www\\.[^\\s<]+)", RegexOption.IGNORE_CASE)
            var last = 0
            urlRegex.findAll(text).forEach { match ->
                if (match.range.first > last) append(text.substring(last, match.range.first))
                var url = match.value
                var trailing = ""
                while (url.isNotEmpty() && url.last() in ".,!?;:") {
                    trailing = url.last() + trailing
                    url = url.dropLast(1)
                }
                if (url.isNotEmpty()) {
                    val href = if (url.startsWith("www.", ignoreCase = true)) "https://$url" else url
                    val style = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)
                    val start = length
                    append(url)
                    addLink(
                        LinkAnnotation.Url(
                            url = href,
                            styles = TextLinkStyles(style),
                            linkInteractionListener = { _ -> uriHandler.openUri(href) },
                        ),
                        start,
                        length,
                    )
                } else {
                    append(match.value)
                }
                if (trailing.isNotEmpty()) append(trailing)
                last = match.range.last + 1
            }
            if (last < text.length) append(text.substring(last))
        }
    }
}

@Composable
private fun ChatMessageBubble(
    message: StoredChatMessage,
    replyTarget: StoredChatMessage?,
    isPlaying: Boolean,
    playbackPositionMs: Int,
    showReactionPicker: Boolean,
    onTogglePlay: () -> Unit,
    onToggleReactionPicker: () -> Unit,
    onReact: (String) -> Unit,
    onReply: () -> Unit,
    viewOnceOpen: Boolean,
    onShowViewOnce: () -> Unit,
    onCloseViewOnce: () -> Unit,
) {
    val outgoing = message.isOutgoing
    val arrangement = if (outgoing) Arrangement.End else Arrangement.Start
    val textColor = if (outgoing) OnPrimary else Ink
    val context = LocalContext.current
    val timeLabel = remember(message.createdAtEpochMs) { formatMessageTime(context, message.createdAtEpochMs) }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = arrangement) {
        Column(
            modifier = Modifier.fillMaxWidth(0.88f),
            horizontalAlignment = if (outgoing) Alignment.End else Alignment.Start,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(if (outgoing) Primary else Surface, RoundedCornerShape(16.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                if (message.replyToId != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(textColor.copy(alpha = 0.12f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = replySnippet(replyTarget),
                            color = textColor.copy(alpha = 0.85f),
                            fontSize = 11.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (message.kind == "image") {
                    if (message.viewOnce == true) {
                        when {
                            outgoing -> Text("View once photo · Sent", color = textColor, fontSize = 13.sp)
                            message.viewed == true -> Text("Photo · Opened", color = textColor, fontSize = 13.sp)
                            message.imageBase64.isNullOrBlank() -> Text("View once photo · Not available", color = textColor, fontSize = 13.sp)
                            viewOnceOpen -> {
                                val imageBytes = remember(message.id) {
                                    message.imageBase64?.let { data ->
                                        runCatching { CryptoPrimitives.base64Decode(data) }.getOrNull()
                                    }
                                }
                                MessageImage(
                                    bytes = imageBytes,
                                    mime = message.imageMime,
                                    contentDescription = "View once photo",
                                    textColor = textColor,
                                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)),
                                )
                                CompactAction(
                                    text = "Close photo",
                                    onClick = onCloseViewOnce,
                                    modifier = Modifier.padding(top = 6.dp),
                                )
                            }
                            else -> CompactAction(
                                text = "View once photo · Tap to view",
                                onClick = onShowViewOnce,
                            )
                        }
                    } else {
                        val imageBytes = remember(message.id) {
                            message.imageBase64?.let { data ->
                                runCatching { CryptoPrimitives.base64Decode(data) }.getOrNull()
                            }
                        }
                        MessageImage(
                            bytes = imageBytes,
                            mime = message.imageMime,
                            contentDescription = "Encrypted picture",
                            textColor = textColor,
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)),
                        )
                    }
                } else if (message.kind == "voice") {
                    val duration = message.audioDurationSec ?: 0.0
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            onClick = onTogglePlay,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                            shape = RoundedCornerShape(999.dp),
                            border = BorderStroke(1.dp, textColor.copy(alpha = 0.75f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = textColor),
                        ) {
                            Text(if (isPlaying) "Stop" else "Play", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                        Text(
                            if (isPlaying) {
                                "${formatDuration(playbackPositionMs / 1000.0)} / ${formatDuration(duration)}"
                            } else {
                                formatDuration(duration)
                            },
                            color = textColor,
                            fontSize = 12.sp,
                        )
                        Text(
                            "VOICE",
                            color = textColor.copy(alpha = 0.75f),
                            fontSize = 9.sp,
                            letterSpacing = 1.sp,
                        )
                    }
                } else {
                    Text(
                        text = linkifyMessageText(message.text, textColor),
                        color = textColor,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                    )
                }
                Row(
                    modifier = Modifier.align(Alignment.End).padding(top = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        timeLabel,
                        color = if (outgoing) OnPrimary.copy(alpha = 0.72f) else MutedInk,
                        fontSize = 9.sp,
                    )
                    Text(
                        message.deliveryStatus.uppercase(),
                        color = if (outgoing) OnPrimary.copy(alpha = 0.72f) else MutedInk,
                        fontSize = 9.sp,
                    )
                }
            }

            Row(
                modifier = Modifier.padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                message.reaction?.let { emoji ->
                    val scale = remember(message.id, emoji) { Animatable(1.3f) }
                    LaunchedEffect(message.id, emoji) {
                        scale.animateTo(1f, animationSpec = tween(260))
                    }
                    OutlinedButton(
                        onClick = { onReact("") },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, Border),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink),
                        modifier = Modifier.heightIn(min = 32.dp).scale(scale.value),
                    ) {
                        Text(emoji, fontSize = 14.sp)
                    }
                }
                OutlinedButton(
                    onClick = onReply,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, Border),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MutedInk),
                    modifier = Modifier.heightIn(min = 32.dp),
                ) {
                    Text("Reply", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
                if (!showReactionPicker) {
                    OutlinedButton(
                        onClick = onToggleReactionPicker,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, Border),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MutedInk),
                        modifier = Modifier.heightIn(min = 32.dp),
                    ) {
                        Text("＋ React", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            if (showReactionPicker) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    REACTION_EMOJIS.forEach { emoji ->
                        OutlinedButton(
                            onClick = { onReact(emoji) },
                            contentPadding = PaddingValues(horizontal = 2.dp, vertical = 0.dp),
                            shape = RoundedCornerShape(999.dp),
                            border = BorderStroke(1.dp, if (message.reaction == emoji) Primary else Border),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Ink),
                            modifier = Modifier.weight(1f).heightIn(min = 38.dp),
                        ) {
                            Text(emoji, fontSize = 16.sp)
                        }
                    }
                }
            }
        }
    }
}
