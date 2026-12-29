package com.privora.app.domain.model

import java.util.UUID

// The same reaction list is used by the PWA engine.
val REACTION_EMOJIS = listOf("👍", "❤️", "😍", "😮", "😂", "😢", "🙏", "🔥")

enum class SenderBindAction {
    SEND_REPLY,
    SEND_HELLO,
}

data class QueueCredentials(
    val recipientId: String,
    val senderId: String,
    val secret: String,
    val privateKeyPkcs8: String,
    val publicKeyBase64Url: String,
)

data class OutgoingQueueCredentials(
    val senderId: String,
    val privateKeyPkcs8: String,
    val publicKeyBase64Url: String,
)

data class PendingSenderBind(
    val senderId: String,
    val bindToken: String,
    val action: SenderBindAction,
)

data class PendingOutgoingPacket(
    val messageId: String = UUID.randomUUID().toString(),
    val ciphertextBase64: String,
    val kind: String = "message",
)

data class StoredChatMessage(
    val id: String,
    val text: String,
    val isOutgoing: Boolean,
    val createdAtEpochMs: Long,
    val deliveryStatus: String,
    // Nullable with defaults so older saved messages without these fields still load.
    val kind: String? = null,
    val audioBase64: String? = null,
    val audioMime: String? = null,
    val audioDurationSec: Double? = null,
    val imageBase64: String? = null,
    val imageMime: String? = null,
    val viewOnce: Boolean? = null,
    val viewed: Boolean? = null,
    val reaction: String? = null,
    val replyToId: String? = null,
)

data class PersistedConversation(
    val localRole: String,
    val peerRole: String,
    val relayUrl: String,
    val inbound: QueueCredentials,
    val localInviteCode: String? = null,
    val outgoing: OutgoingQueueCredentials? = null,
    val pendingSenderBind: PendingSenderBind? = null,
    val outbox: List<PendingOutgoingPacket> = emptyList(),
    val messages: List<StoredChatMessage> = emptyList(),
    val handledRelayMessageIds: List<String> = emptyList(),
    val seenSentIds: List<String>? = null,
    val isConnected: Boolean = false,
    val closeReceived: Boolean = false,
    val localCloseRequested: Boolean = false,
    val localClosePacketSent: Boolean = false,
)
