package com.privora.app.domain.repository

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.privora.app.data.crypto.CryptoPrimitives
import com.privora.app.data.crypto.InviteCodec
import com.privora.app.data.crypto.RelayRequestSigner
import com.privora.app.data.network.GifResult
import com.privora.app.data.network.RelayClient
import com.privora.app.data.storage.EncryptedKeyValueStore
import com.privora.app.data.storage.PersistentSignalProtocolStore
import com.privora.app.domain.crypto.LibSignalProtocolEngine
import com.privora.app.domain.model.OutgoingQueueCredentials
import com.privora.app.domain.model.PendingOutgoingPacket
import com.privora.app.domain.model.PendingSenderBind
import com.privora.app.domain.model.PersistedConversation
import com.privora.app.domain.model.QueueCredentials
import com.privora.app.domain.model.SenderBindAction
import com.privora.app.domain.model.StoredChatMessage
import com.privora.app.domain.model.REACTION_EMOJIS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Owns the invitation handshake, encrypted outbox, relay polling and local conversation state. */
class PrivoraChatRepository(
    private val keyValueStore: EncryptedKeyValueStore,
    private val signalStore: PersistentSignalProtocolStore,
    private val signalEngine: LibSignalProtocolEngine,
    private val inviteCodec: InviteCodec = InviteCodec(),
    private val gson: Gson = Gson(),
) {
    private val operationMutex = Mutex()
    private val mutableConversation = MutableStateFlow(loadConversation())
    val conversation: StateFlow<PersistedConversation?> = mutableConversation.asStateFlow()

    fun restore(): PersistedConversation? = mutableConversation.value

    suspend fun createInvitation(relayUrl: String): String = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            check(mutableConversation.value == null) { "End the current conversation before creating another one." }
            val normalizedRelayUrl = normalizeRelayUrl(relayUrl)
            val bundle = signalEngine.createLocalPreKeyBundle()
            val inboundSigner = RelayRequestSigner.generate()
            val secret = inviteSecret()
            val bindToken = inviteCodec.bindToken(secret)
            val encryptedBundle = inviteCodec.encryptBundle(bundle, secret)
            val queue = RelayClient(normalizedRelayUrl).createQueue(
                recipientKey = inboundSigner.publicKeyBase64Url(),
                bindHash = inviteCodec.bindHash(secret),
                encryptedBundleBase64 = encryptedBundle,
            )
            val credentials = QueueCredentials(
                recipientId = queue.recipientId,
                senderId = queue.senderId,
                secret = secret,
                privateKeyPkcs8 = inboundSigner.exportPrivateKeyPkcs8(),
                publicKeyBase64Url = inboundSigner.publicKeyBase64Url(),
            )
            val next = PersistedConversation(
                localRole = ROLE_INVITER,
                peerRole = ROLE_JOINER,
                relayUrl = normalizedRelayUrl,
                inbound = credentials,
            )
            val inviteCode = "INVITE " + inviteCodec.buildInviteCode(normalizedRelayUrl, queue.senderId, secret, bundle)
            persist(next.copy(localInviteCode = inviteCode))
            inviteCode
        }
    }

    suspend fun joinInvitation(inviteCode: String): String = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            check(mutableConversation.value == null) { "End the current conversation before joining another one." }
            val invite = inviteCodec.parseInvite(inviteCode)
            val relay = RelayClient(invite.relayUrl)
            val sealedBundle = relay.fetchInviteBundle(invite.senderId, inviteCodec.bindToken(invite.secret))
            val remoteBundle = inviteCodec.decryptBundle(sealedBundle, invite.secret, invite.identityHash)

            signalEngine.processRemotePreKeyBundle(ROLE_JOINER, ROLE_INVITER, remoteBundle)

            val inboundSigner = RelayRequestSigner.generate()
            val joinerSecret = inviteSecret()
            val encryptedEmptyBundle = inviteCodec.encryptBundle(emptyList(), joinerSecret)
            val joinerQueue = relay.createQueue(
                recipientKey = inboundSigner.publicKeyBase64Url(),
                bindHash = inviteCodec.bindHash(joinerSecret),
                encryptedBundleBase64 = encryptedEmptyBundle,
            )
            val inbound = QueueCredentials(
                recipientId = joinerQueue.recipientId,
                senderId = joinerQueue.senderId,
                secret = joinerSecret,
                privateKeyPkcs8 = inboundSigner.exportPrivateKeyPkcs8(),
                publicKeyBase64Url = inboundSigner.publicKeyBase64Url(),
            )
            val outgoingSigner = RelayRequestSigner.generate()
            val next = PersistedConversation(
                localRole = ROLE_JOINER,
                peerRole = ROLE_INVITER,
                relayUrl = invite.relayUrl,
                inbound = inbound,
                outgoing = OutgoingQueueCredentials(
                    senderId = invite.senderId,
                    privateKeyPkcs8 = outgoingSigner.exportPrivateKeyPkcs8(),
                    publicKeyBase64Url = outgoingSigner.publicKeyBase64Url(),
                ),
                pendingSenderBind = PendingSenderBind(
                    senderId = invite.senderId,
                    bindToken = inviteCodec.bindToken(invite.secret),
                    action = SenderBindAction.SEND_REPLY,
                ),
            )
            persist(next)
            completePendingBind()
            "Connected to invitation relay. Waiting for the other device to finish pairing."
        }
    }

    suspend fun sendText(text: String, replyToId: String? = null) = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            val current = requireConversation()
            check(current.isConnected) { "The secure conversation is not connected yet." }
            val normalizedText = text.trim()
            require(normalizedText.isNotEmpty()) { "Enter a message first." }
            require(normalizedText.toByteArray(StandardCharsets.UTF_8).size <= MAX_MESSAGE_BYTES) {
                "Messages must be ${MAX_MESSAGE_BYTES / 1024} KB or smaller."
            }
            val messageId = UUID.randomUUID().toString()
            val payload = JsonObject().apply {
                addProperty("text", normalizedText)
                addProperty("id", messageId)
                if (!replyToId.isNullOrBlank()) addProperty("replyTo", replyToId)
            }
            enqueueEncryptedPayload(
                payload = payload,
                packetKind = "message",
                messageIdOverride = messageId,
                messageBuilder = {
                    StoredChatMessage(
                        id = messageId,
                        text = normalizedText,
                        isOutgoing = true,
                        createdAtEpochMs = System.currentTimeMillis(),
                        deliveryStatus = DELIVERY_QUEUED,
                        kind = KIND_TEXT,
                        replyToId = replyToId,
                    )
                },
            )
        }
    }

    suspend fun searchGifs(query: String): List<GifResult> = withContext(Dispatchers.IO) {
        RelayClient(requireConversation().relayUrl).searchGifs(query)
    }

    suspend fun fetchGif(path: String): ByteArray = withContext(Dispatchers.IO) {
        RelayClient(requireConversation().relayUrl).fetchGif(path)
    }

    suspend fun sendGif(gifPath: String) {
        val bytes = fetchGif(gifPath)
        require(bytes.size <= MAX_IMAGE_BYTES) { "This GIF is too large to send." }
        sendImage(CryptoPrimitives.base64Encode(bytes), "image/gif")
    }

    suspend fun sendImage(imageBase64: String, mime: String, viewOnce: Boolean = false) = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            val current = requireConversation()
            check(current.isConnected) { "The secure conversation is not connected yet." }
            val imageMime = mime.trim().lowercase()
            require(IMAGE_MIME_PATTERN.matches(imageMime)) { "Unsupported picture format." }
            val bytes = runCatching {
                com.privora.app.data.crypto.CryptoPrimitives.base64Decode(imageBase64)
            }.getOrElse { throw IllegalArgumentException("The picture is damaged.") }
            require(bytes.isNotEmpty()) { "The picture is empty." }
            require(bytes.size <= MAX_IMAGE_BYTES) {
                "Pictures must be ${MAX_IMAGE_BYTES / 1024} KB or smaller."
            }
            val image = JsonObject().apply {
                addProperty("mime", imageMime)
                addProperty("data", imageBase64)
                addProperty("viewOnce", viewOnce)
            }
            val messageId = UUID.randomUUID().toString()
            val payload = JsonObject().apply {
                add("image", image)
                addProperty("id", messageId)
            }
            enqueueEncryptedPayload(
                payload = payload,
                packetKind = "message",
                messageIdOverride = messageId,
                messageBuilder = {
                    StoredChatMessage(
                        id = messageId,
                        text = "",
                        isOutgoing = true,
                        createdAtEpochMs = System.currentTimeMillis(),
                        deliveryStatus = DELIVERY_QUEUED,
                        kind = KIND_IMAGE,
                        imageBase64 = imageBase64,
                        imageMime = imageMime,
                        viewOnce = viewOnce,
                    )
                },
            )
        }
    }

    suspend fun sendVoice(audioBase64: String, mime: String, durationSeconds: Double) = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            val current = requireConversation()
            check(current.isConnected) { "The secure conversation is not connected yet." }
            val audioMime = mime.trim()
            require(VOICE_MIME_PATTERN.matches(audioMime)) { "Unsupported voice message format." }
            val bytes = runCatching {
                com.privora.app.data.crypto.CryptoPrimitives.base64Decode(audioBase64)
            }.getOrElse { throw IllegalArgumentException("The voice message is damaged.") }
            require(bytes.isNotEmpty()) { "The recording was empty." }
            require(bytes.size <= MAX_VOICE_BYTES) {
                "Voice messages must be ${MAX_VOICE_BYTES / 1024} KB or smaller."
            }
            require(durationSeconds.isFinite() && durationSeconds > 0 && durationSeconds <= MAX_VOICE_SECONDS + 2) {
                "Voice messages must be ${MAX_VOICE_SECONDS.toInt()} seconds or shorter."
            }
            val duration = (durationSeconds * 10).roundToInt() / 10.0
            val voice = JsonObject().apply {
                addProperty("mime", audioMime)
                addProperty("duration", duration)
                addProperty("data", audioBase64)
            }
            val messageId = UUID.randomUUID().toString()
            val payload = JsonObject().apply {
                add("voice", voice)
                addProperty("id", messageId)
            }
            enqueueEncryptedPayload(
                payload = payload,
                packetKind = "message",
                messageIdOverride = messageId,
                messageBuilder = {
                    StoredChatMessage(
                        id = messageId,
                        text = "",
                        isOutgoing = true,
                        createdAtEpochMs = System.currentTimeMillis(),
                        deliveryStatus = DELIVERY_QUEUED,
                        kind = KIND_VOICE,
                        audioBase64 = audioBase64,
                        audioMime = audioMime,
                        audioDurationSec = duration,
                    )
                },
            )
        }
    }

    /** Sends a reaction to one message. The same emoji again removes it. */
    suspend fun sendReaction(targetMessageId: String, emoji: String) = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            val current = requireConversation()
            check(current.isConnected) { "The secure conversation is not connected yet." }
            val target = current.messages.firstOrNull {
                it.id == targetMessageId && it.deliveryStatus != DELIVERY_SYSTEM
            } ?: throw IllegalArgumentException("That message is no longer available.")
            val requested = emoji.trim()
            require(requested.isEmpty() || REACTION_EMOJIS.contains(requested)) { "Unsupported reaction." }
            val nextEmoji = if (requested.isNotEmpty() && requested == target.reaction) "" else requested
            val reaction = JsonObject().apply {
                addProperty("target", targetMessageId)
                addProperty("emoji", nextEmoji)
            }
            val payload = JsonObject().apply { add("reaction", reaction) }
            enqueueEncryptedPayload(payload = payload, packetKind = "message")
            val latest = requireConversation()
            persist(latest.copy(messages = applyReaction(latest.messages, targetMessageId, nextEmoji)))
        }
    }

    suspend fun openViewOnce(messageId: String) = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            val current = requireConversation()
            val message = current.messages.firstOrNull { it.id == messageId } ?: return@withLock
            if (message.isOutgoing || message.viewOnce != true || message.imageBase64.isNullOrBlank()) return@withLock
            val nextMessages = current.messages.map { stored ->
                if (stored.id == messageId) stored.copy(imageBase64 = null, viewed = true) else stored
            }
            persist(current.copy(messages = nextMessages))
        }
    }

    suspend fun flushPending() = withContext(Dispatchers.IO) {
        operationMutex.withLock { flushOutbox() }
    }

    suspend fun pollOnce() = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            if (mutableConversation.value == null) return@withLock
            val initialConversation = requireConversation()
            if (initialConversation.localCloseRequested) {
                completeLocalClose()
                return@withLock
            }
            if (initialConversation.closeReceived) {
                closeConversationAfterRemoteRequest()
                return@withLock
            }
            completePendingBind()
            flushOutbox()
            val current = requireConversation()
            val relay = RelayClient(current.relayUrl)
            val inboundSigner = restoreInboundSigner(current.inbound)
            val incoming = relay.getMessages(current.inbound.recipientId, inboundSigner)

            incoming.forEach { relayMessage ->
                val latest = mutableConversation.value ?: return@forEach
                if (!latest.closeReceived && !latest.handledRelayMessageIds.contains(relayMessage.id)) {
                    val wireMessage = runCatching {
                        com.privora.app.data.crypto.CryptoPrimitives.base64Decode(relayMessage.bodyBase64)
                    }.getOrElse { error ->
                        recordRejectedMessage(relayMessage.id, "Rejected a malformed relay packet.")
                        relay.acknowledgeMessage(latest.inbound.recipientId, relayMessage.id, inboundSigner)
                        return@forEach
                    }
                    runCatching {
                        signalEngine.decryptAndCommit(latest.localRole, latest.peerRole, wireMessage) { plaintext ->
                            val payload = parsePayloadSafely(plaintext)
                            val currentState = requireConversation()
                            persist(applyIncomingPayload(currentState, relayMessage.id, payload))
                        }
                    }.onFailure { error ->
                        recordRejectedMessage(
                            relayMessage.id,
                            "A message could not be authenticated or decrypted. It was discarded.",
                        )
                    }
                }
                relay.acknowledgeMessage(latest.inbound.recipientId, relayMessage.id, inboundSigner)
            }

            if (mutableConversation.value?.closeReceived == true) {
                closeConversationAfterRemoteRequest()
                return@withLock
            }
            // Tell the other device which of its messages have been seen on this device.
            val afterIncoming = requireConversation()
            val alreadySent = (afterIncoming.seenSentIds ?: emptyList()).toSet()
            val seenIds = afterIncoming.messages
                .filter { !it.isOutgoing && it.deliveryStatus != DELIVERY_SYSTEM && !alreadySent.contains(it.id) }
                .map { it.id }
                .distinct()
            if (seenIds.isNotEmpty() && afterIncoming.outgoing != null) {
                runCatching {
                    val seenPayload = JsonObject().apply {
                        add("seen", JsonObject().apply {
                            add("ids", com.google.gson.JsonArray().apply {
                                seenIds.forEach { add(it) }
                            })
                        })
                    }
                    enqueueEncryptedPayload(payload = seenPayload, packetKind = "seen")
                    val latest = requireConversation()
                    persist(latest.copy(seenSentIds = ((latest.seenSentIds ?: emptyList()) + seenIds).takeLast(512)))
                }
            }
            completePendingBind()
            flushOutbox()
        }
    }

    suspend fun registerPushToken(token: String) = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            val current = requireConversation()
            RelayClient(current.relayUrl).registerPushToken(
                recipientId = current.inbound.recipientId,
                token = token,
                signer = restoreInboundSigner(current.inbound),
            )
        }
    }

    suspend fun safetyNumber(): String = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            val current = requireConversation()
            signalEngine.safetyNumber(current.localRole, current.peerRole)
        }
    }

    suspend fun endConversation() = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            val current = mutableConversation.value ?: return@withLock
            if (!current.localCloseRequested) {
                // Persist user intent before any network operation. Polling can then
                // finish the close even if the app is killed or the relay is offline.
                persist(current.copy(isConnected = false, localCloseRequested = true))
            }
            completeLocalClose()
        }
    }

    private suspend fun completeLocalClose() {
        var current = requireConversation()
        if (current.pendingSenderBind != null) {
            completePendingBind()
            current = requireConversation()
        }

        // Drain already-ratcheted packets first so the close packet is always last
        // and remains within the relay's bounded queue limit.
        if (current.outgoing != null && current.outbox.isNotEmpty()) {
            flushOutbox()
            current = requireConversation()
        }

        if (current.outgoing != null && !current.localClosePacketSent && current.outbox.none { it.kind == "close" }) {
            val closePayload = JsonObject().apply { addProperty("close", 1) }
            enqueueEncryptedPayload(
                closePayload,
                packetKind = "close",
                markLocalCloseRequested = true,
            )
            current = requireConversation()
        }

        // Retain the close packet until relay acceptance. If there was no secure route,
        // setup packets are not sent.
        if (current.outbox.any { it.kind == "close" }) {
            flushOutbox()
            current = requireConversation()
        } else if (current.outgoing == null && current.outbox.isNotEmpty()) {
            persist(current.copy(outbox = emptyList()))
            current = requireConversation()
        }

        RelayClient(current.relayUrl).deleteQueue(
            current.inbound.recipientId,
            restoreInboundSigner(current.inbound),
        )
        clearLocalConversation(current)
    }

    private suspend fun closeConversationAfterRemoteRequest() {
        val current = requireConversation()
        // Keep closeReceived persisted until the relay confirms deletion; the next poll retries.
        RelayClient(current.relayUrl).deleteQueue(
            current.inbound.recipientId,
            restoreInboundSigner(current.inbound),
        )
        clearLocalConversation(current)
    }

    private fun clearLocalConversation(current: PersistedConversation) {
        keyValueStore.transaction {
            signalStore.forgetPeer(current.peerRole)
            keyValueStore.remove(CONVERSATION_KEY)
        }
        mutableConversation.value = null
    }

    private suspend fun completePendingBind() {
        var current = mutableConversation.value ?: return
        val pendingBind = current.pendingSenderBind ?: return
        var outgoing = current.outgoing
        if (outgoing == null) {
            val signer = RelayRequestSigner.generate()
            outgoing = OutgoingQueueCredentials(
                senderId = pendingBind.senderId,
                privateKeyPkcs8 = signer.exportPrivateKeyPkcs8(),
                publicKeyBase64Url = signer.publicKeyBase64Url(),
            )
            current = current.copy(outgoing = outgoing)
            persist(current)
        }

        val signer = restoreOutgoingSigner(outgoing)
        RelayClient(current.relayUrl).bindSender(
            senderId = pendingBind.senderId,
            senderKey = signer.publicKeyBase64Url(),
            bindToken = pendingBind.bindToken,
        )
        current = requireConversation()

        when (pendingBind.action) {
            SenderBindAction.SEND_REPLY -> {
                val reply = JsonObject().apply {
                    add("reply", JsonObject().apply {
                        addProperty("s", current.inbound.senderId)
                        addProperty("k", current.inbound.secret)
                    })
                }
                enqueueEncryptedPayload(
                    reply,
                    packetKind = "reply",
                    clearPendingBindAction = pendingBind.action,
                )
            }
            SenderBindAction.SEND_HELLO -> {
                val hello = JsonObject().apply { addProperty("hello", 1) }
                enqueueEncryptedPayload(
                    hello,
                    packetKind = "hello",
                    clearPendingBindAction = pendingBind.action,
                )
            }
        }
    }

    private suspend fun enqueueEncryptedPayload(
        payload: JsonObject,
        packetKind: String,
        messageBuilder: ((String) -> StoredChatMessage)? = null,
        messageIdOverride: String? = null,
        clearPendingBindAction: SenderBindAction? = null,
        markLocalCloseRequested: Boolean = false,
    ) {
        val current = requireConversation()
        check(current.outgoing != null) { "The outgoing relay queue has not been bound." }
        check(current.outbox.size < MAX_PENDING_OUTBOX_MESSAGES) {
            "The encrypted send queue is full. Reconnect to the relay before sending more messages."
        }
        val jsonBytes = payload.toString().toByteArray(StandardCharsets.UTF_8)
        val paddingLength = PADDING_BLOCK_BYTES - (jsonBytes.size % PADDING_BLOCK_BYTES)
        val paddedText = payload.toString() + " ".repeat(paddingLength)
        val plaintext = paddedText.toByteArray(StandardCharsets.UTF_8)
        val messageId = messageIdOverride ?: UUID.randomUUID().toString()

        signalEngine.encryptAndCommit(current.localRole, current.peerRole, plaintext) { wireMessage ->
            val latest = requireConversation()
            val packet = PendingOutgoingPacket(
                messageId = messageId,
                ciphertextBase64 = com.privora.app.data.crypto.CryptoPrimitives.base64Encode(wireMessage),
                kind = packetKind,
            )
            val messages = if (messageBuilder == null) {
                latest.messages
            } else {
                boundedMessages(latest.messages + messageBuilder(messageId))
            }
            if (clearPendingBindAction != null) {
                check(latest.pendingSenderBind?.action == clearPendingBindAction) {
                    "The pending pairing action changed before it was committed."
                }
            }
            persist(
                latest.copy(
                    outbox = latest.outbox + packet,
                    messages = messages,
                    pendingSenderBind = if (clearPendingBindAction != null) null else latest.pendingSenderBind,
                    isConnected = if (markLocalCloseRequested) false else latest.isConnected,
                    localCloseRequested = latest.localCloseRequested || markLocalCloseRequested,
                ),
            )
        }
    }

    private fun flushOutbox() {
        while (true) {
            val current = mutableConversation.value ?: return
            val packet = current.outbox.firstOrNull() ?: return
            val outgoing = current.outgoing ?: return
            val signer = restoreOutgoingSigner(outgoing)
            val ciphertext = com.privora.app.data.crypto.CryptoPrimitives.base64Decode(packet.ciphertextBase64)
            RelayClient(current.relayUrl).sendMessage(outgoing.senderId, ciphertext, signer)
            val latest = requireConversation()
            val messages = latest.messages.map { message ->
                if (message.id == packet.messageId) message.copy(deliveryStatus = DELIVERY_SENT) else message
            }
            persist(
                latest.copy(
                    outbox = latest.outbox.filterNot { it.messageId == packet.messageId },
                    messages = messages,
                    isConnected = if (latest.localCloseRequested) false else latest.isConnected || packet.kind == "hello",
                    localClosePacketSent = latest.localClosePacketSent || packet.kind == "close",
                ),
            )
        }
    }

    private fun applyIncomingPayload(
        current: PersistedConversation,
        relayMessageId: String,
        payload: JsonObject?,
    ): PersistedConversation {
        val handledIds = boundedHandledIds(current.handledRelayMessageIds + relayMessageId)
        if (payload == null) {
            return current.copy(
                handledRelayMessageIds = handledIds,
                messages = boundedMessages(current.messages + systemMessage("Received an unsupported encrypted payload.")),
            )
        }

        if (payload.has("reply") && current.localRole == ROLE_INVITER && current.outgoing == null) {
            val reply = payload.getAsJsonObject("reply")
            val senderId = reply.get("s")?.asString.orEmpty()
            val secret = reply.get("k")?.asString.orEmpty()
            if (senderId.matches(InviteCodec.RELAY_ID_PATTERN) &&
                secret.matches(InviteCodec.BASE64_URL_32_BYTES_PATTERN)
            ) {
                return current.copy(
                    handledRelayMessageIds = handledIds,
                    pendingSenderBind = PendingSenderBind(
                        senderId = senderId,
                        bindToken = inviteCodec.bindToken(secret),
                        action = SenderBindAction.SEND_HELLO,
                    ),
                )
            }
        }

        if (payload.has("close")) {
            return current.copy(
                handledRelayMessageIds = handledIds,
                isConnected = false,
                closeReceived = true,
                messages = boundedMessages(current.messages + systemMessage("Your contact ended this conversation.")),
            )
        }

        if (payload.has("hello")) {
            return current.copy(handledRelayMessageIds = handledIds, isConnected = true)
        }

        if (payload.has("image") && payload.get("image").isJsonObject) {
            val image = payload.getAsJsonObject("image")
            val imageMime = image.get("mime")?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.lowercase().orEmpty()
            val imageData = image.get("data")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            val bytes = runCatching {
                com.privora.app.data.crypto.CryptoPrimitives.base64Decode(imageData)
            }.getOrNull()
            if (IMAGE_MIME_PATTERN.matches(imageMime) &&
                bytes != null &&
                bytes.isNotEmpty() &&
                bytes.size <= MAX_IMAGE_BYTES
            ) {
                return current.copy(
                    handledRelayMessageIds = handledIds,
                    messages = boundedMessages(current.messages + StoredChatMessage(
                        id = incomingMessageId(payload, relayMessageId),
                        text = "",
                        isOutgoing = false,
                        createdAtEpochMs = System.currentTimeMillis(),
                        deliveryStatus = DELIVERY_RECEIVED,
                        kind = KIND_IMAGE,
                        imageBase64 = imageData,
                        imageMime = imageMime,
                        viewOnce = image.get("viewOnce")?.takeIf { it.isJsonPrimitive }?.asBoolean,
                        replyToId = payload.get("replyTo")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { MESSAGE_ID_PATTERN.matches(it) },
                    )),
                )
            }
            return current.copy(
                handledRelayMessageIds = handledIds,
                messages = boundedMessages(current.messages + systemMessage("Rejected an unsupported picture.")),
            )
        }

        if (payload.has("voice") && payload.get("voice").isJsonObject) {
            val voice = payload.getAsJsonObject("voice")
            val audioMime = voice.get("mime")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
            val audioData = voice.get("data")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            val duration = runCatching { voice.get("duration")?.asDouble }.getOrNull()
            val bytes = runCatching {
                com.privora.app.data.crypto.CryptoPrimitives.base64Decode(audioData)
            }.getOrNull()
            if (VOICE_MIME_PATTERN.matches(audioMime) &&
                bytes != null &&
                bytes.isNotEmpty() &&
                bytes.size <= MAX_VOICE_BYTES &&
                duration != null &&
                duration.isFinite() &&
                duration > 0 &&
                duration <= MAX_VOICE_SECONDS + 2
            ) {
                val roundedDuration = (duration * 10).roundToInt() / 10.0
                return current.copy(
                    handledRelayMessageIds = handledIds,
                    messages = boundedMessages(current.messages + StoredChatMessage(
                        id = incomingMessageId(payload, relayMessageId),
                        text = "",
                        isOutgoing = false,
                        createdAtEpochMs = System.currentTimeMillis(),
                        deliveryStatus = DELIVERY_RECEIVED,
                        kind = KIND_VOICE,
                        audioBase64 = audioData,
                        audioMime = audioMime,
                        audioDurationSec = roundedDuration,
                        replyToId = payload.get("replyTo")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { MESSAGE_ID_PATTERN.matches(it) },
                    )),
                )
            }
            return current.copy(
                handledRelayMessageIds = handledIds,
                messages = boundedMessages(current.messages + systemMessage("Rejected an unsupported voice message.")),
            )
        }

        if (payload.has("reaction") && payload.get("reaction").isJsonObject) {
            val reaction = payload.getAsJsonObject("reaction")
            val target = reaction.get("target")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            val emoji = reaction.get("emoji")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            if (target.isNotEmpty() &&
                target.length <= MAX_REACTION_TARGET_LENGTH &&
                (emoji.isEmpty() || REACTION_EMOJIS.contains(emoji))
            ) {
                return current.copy(
                    handledRelayMessageIds = handledIds,
                    messages = applyReaction(current.messages, target, emoji),
                )
            }
            return current.copy(handledRelayMessageIds = handledIds)
        }

        if (payload.has("seen") && payload.get("seen").isJsonObject) {
            val seen = payload.getAsJsonObject("seen")
            val ids = seen.get("ids")?.takeIf { it.isJsonArray }?.asJsonArray
                ?.mapNotNull { element -> element.takeIf { it.isJsonPrimitive }?.asString }
                ?.filter { MESSAGE_ID_PATTERN.matches(it) }
                .orEmpty()
            if (ids.isNotEmpty()) {
                return current.copy(
                    handledRelayMessageIds = handledIds,
                    messages = applySeen(current.messages, ids),
                )
            }
            return current.copy(handledRelayMessageIds = handledIds)
        }

        if (payload.has("text") && payload.get("text").isJsonPrimitive) {
            val text = payload.get("text").asString
            if (text.isNotBlank()) {
                return current.copy(
                    handledRelayMessageIds = handledIds,
                    messages = boundedMessages(current.messages + StoredChatMessage(
                        id = incomingMessageId(payload, relayMessageId),
                        text = text,
                        isOutgoing = false,
                        createdAtEpochMs = System.currentTimeMillis(),
                        deliveryStatus = DELIVERY_RECEIVED,
                        replyToId = payload.get("replyTo")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { MESSAGE_ID_PATTERN.matches(it) },
                    )),
                )
            }
        }

        return current.copy(handledRelayMessageIds = handledIds)
    }

    // Uses the shared message id from the payload so reactions can find the message.
    private fun incomingMessageId(payload: JsonObject, relayMessageId: String): String {
        val id = payload.get("id")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
        return if (MESSAGE_ID_PATTERN.matches(id)) id else relayMessageId
    }

    // Sets or removes the reaction on one message. An empty emoji removes it.
    private fun applyReaction(
        messages: List<StoredChatMessage>,
        targetId: String,
        emoji: String,
    ): List<StoredChatMessage> {
        var changed = false
        val next = messages.map { message ->
            if (message.id != targetId || message.deliveryStatus == DELIVERY_SYSTEM) {
                message
            } else {
                changed = true
                message.copy(reaction = emoji.ifEmpty { null })
            }
        }
        return if (changed) next else messages
    }

    // Marks this device's outgoing messages as seen when the other device reports them.
    private fun applySeen(
        messages: List<StoredChatMessage>,
        ids: List<String>,
    ): List<StoredChatMessage> {
        val seenIds = ids.toSet()
        var changed = false
        val next = messages.map { message ->
            if (!message.isOutgoing || message.deliveryStatus == DELIVERY_SYSTEM || !seenIds.contains(message.id)) {
                message
            } else {
                if (message.deliveryStatus == DELIVERY_SEEN) {
                    message
                } else {
                    changed = true
                    message.copy(deliveryStatus = DELIVERY_SEEN)
                }
            }
        }
        return if (changed) next else messages
    }

    private fun parsePayloadSafely(plaintext: ByteArray): JsonObject? = runCatching {
        JsonParser.parseString(String(plaintext, StandardCharsets.UTF_8).trim()).asJsonObject
    }.getOrNull()

    private fun recordRejectedMessage(relayMessageId: String, explanation: String) {
        val current = mutableConversation.value ?: return
        if (current.handledRelayMessageIds.contains(relayMessageId)) return
        persist(
            current.copy(
                handledRelayMessageIds = boundedHandledIds(current.handledRelayMessageIds + relayMessageId),
                messages = boundedMessages(current.messages + systemMessage(explanation)),
            ),
        )
    }

    private fun systemMessage(text: String) = StoredChatMessage(
        id = UUID.randomUUID().toString(),
        text = text,
        isOutgoing = false,
        createdAtEpochMs = System.currentTimeMillis(),
        deliveryStatus = DELIVERY_SYSTEM,
    )

    private fun boundedHandledIds(ids: List<String>): List<String> = ids.takeLast(MAX_HANDLED_RELAY_IDS)

    private fun boundedMessages(messages: List<StoredChatMessage>): List<StoredChatMessage> =
        messages.takeLast(MAX_STORED_MESSAGES)

    private fun requireConversation(): PersistedConversation =
        mutableConversation.value ?: throw IllegalStateException("No conversation is active.")

    private fun persist(conversation: PersistedConversation) {
        keyValueStore.transaction {
            keyValueStore.putString(CONVERSATION_KEY, gson.toJson(conversation))
        }
        mutableConversation.value = conversation
    }

    private fun loadConversation(): PersistedConversation? = keyValueStore.getString(CONVERSATION_KEY)?.let { json ->
        runCatching { gson.fromJson(json, PersistedConversation::class.java) }
            .getOrElse { error -> throw IllegalStateException("Saved conversation data is damaged. Do not clear it without a recovery backup.", error) }
    }

    private fun restoreInboundSigner(credentials: QueueCredentials): RelayRequestSigner =
        RelayRequestSigner.restore(credentials.privateKeyPkcs8, credentials.publicKeyBase64Url)

    private fun restoreOutgoingSigner(credentials: OutgoingQueueCredentials): RelayRequestSigner =
        RelayRequestSigner.restore(credentials.privateKeyPkcs8, credentials.publicKeyBase64Url)

    private fun inviteSecret(): String = com.privora.app.data.crypto.CryptoPrimitives.base64UrlEncode(
        com.privora.app.data.crypto.CryptoPrimitives.randomBytes(INVITE_SECRET_BYTES),
    )

    private fun normalizeRelayUrl(value: String): String {
        val uri = java.net.URI(value.trim())
        require(uri.scheme.equals("https", ignoreCase = true)) { "Relay URL must use HTTPS." }
        require(!uri.host.isNullOrBlank() && uri.userInfo == null) { "Enter a valid relay URL." }
        require(uri.rawPath.isNullOrEmpty() || uri.rawPath == "/") {
            "Relay URL must be the HTTPS origin only, without a path prefix."
        }
        require(uri.rawQuery == null && uri.rawFragment == null) { "Relay URL must not include a query or fragment." }
        return java.net.URI(uri.scheme, null, uri.host, uri.port, null, null, null).toString().trimEnd('/')
    }

    companion object {
        private const val CONVERSATION_KEY = "app.conversation.v1"
        private const val ROLE_INVITER = "inviter"
        private const val ROLE_JOINER = "joiner"
        private const val INVITE_SECRET_BYTES = 32
        private const val PADDING_BLOCK_BYTES = 256
        private const val MAX_MESSAGE_BYTES = 256 * 1024
        private const val MAX_VOICE_BYTES = 64 * 1024
        private const val MAX_VOICE_SECONDS = 30.0
        private const val MAX_IMAGE_BYTES = 128 * 1024
        private val VOICE_MIME_PATTERN = Regex("^audio/[A-Za-z0-9.+-]+(?:;\\s*codecs=[A-Za-z0-9.,\"_-]+)?$")
        private val IMAGE_MIME_PATTERN = Regex("^image/(jpeg|png|webp|gif)$")
        private const val KIND_TEXT = "text"
        private const val KIND_VOICE = "voice"
        private const val KIND_IMAGE = "image"
        private const val MAX_REACTION_TARGET_LENGTH = 64
        private val MESSAGE_ID_PATTERN = Regex("^[A-Za-z0-9_-]{8,64}$")
        private const val MAX_HANDLED_RELAY_IDS = 512
        private const val MAX_STORED_MESSAGES = 5_000
        private const val MAX_PENDING_OUTBOX_MESSAGES = 500
        private const val DELIVERY_QUEUED = "queued"
        private const val DELIVERY_SENT = "sent"
        private const val DELIVERY_RECEIVED = "received"
        private const val DELIVERY_SEEN = "seen"
        private const val DELIVERY_SYSTEM = "system"
    }
}
