package com.privora.app.domain.model

data class QueueCreated(
    val recipientId: String,
    val senderId: String,
)

data class RelayMessage(
    val id: String,
    val bodyBase64: String,
)

data class InvitePayload(
    val relayUrl: String,
    val senderId: String,
    val secret: String,
    val identityHash: String,
)

data class EncryptedInviteBundle(
    val encoded: String,
)
