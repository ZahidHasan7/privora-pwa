package com.privora.app.ui

import android.app.Application
import android.content.res.Configuration
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.viewModelScope
import com.privora.app.BuildConfig
import com.privora.app.data.crypto.InviteCodec
import com.privora.app.data.network.GifResult
import com.privora.app.data.storage.EncryptedKeyValueStore
import com.privora.app.data.storage.PersistentSignalProtocolStore
import com.privora.app.domain.crypto.LibSignalProtocolEngine
import com.privora.app.domain.model.PersistedConversation
import com.privora.app.domain.model.StoredChatMessage
import com.privora.app.domain.repository.PrivoraChatRepository
import com.privora.app.notifications.MessageNotifications
import com.privora.app.notifications.PushTokenStore
import com.privora.app.notifications.PushTokens
import com.privora.app.ui.media.ImageCompressor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.net.URI

internal enum class AppScreen {
    HOME,
    CREATE_INVITE,
    JOIN_INVITE,
    CONVERSATION,
    VERIFY,
}

internal data class PrivoraUiState(
    val screen: AppScreen = AppScreen.HOME,
    val relayUrl: String = "",
    val inviteCode: String = "",
    val generatedInviteCode: String = "",
    val statusMessage: String = "Choose a relay address to begin.",
    val statusIsError: Boolean = false,
    val relayIsValid: Boolean = false,
    val usesDefaultRelay: Boolean = false,
    val joinedRelayUrl: String? = null,
    val isLoading: Boolean = false,
    val isConversationActive: Boolean = false,
    val isConnected: Boolean = false,
    val draftMessage: String = "",
    val messages: List<StoredChatMessage> = emptyList(),
    val replyToMessageId: String? = null,
    val safetyNumber: String = "",
    val themePreference: String? = null,
    val pushEnabled: Boolean = false,
    val pushConsentPending: Boolean = false,
    val gifEnabled: Boolean = false,
    val gifConsentPending: Boolean = false,
    val gifOpen: Boolean = false,
    val gifQuery: String = "",
    val gifResults: List<GifResult> = emptyList(),
    val gifLoading: Boolean = false,
    val gifError: String = "",
)

internal class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val keyValueStore = EncryptedKeyValueStore(application)
    private val signalStore = PersistentSignalProtocolStore(keyValueStore)
    private val signalEngine = LibSignalProtocolEngine(
        store = signalStore,
        keyValueStore = keyValueStore,
    )
    private val repository = PrivoraChatRepository(
        keyValueStore = keyValueStore,
        signalStore = signalStore,
        signalEngine = signalEngine,
        inviteCodec = InviteCodec(),
    )

    private val defaultRelayUrl: String = BuildConfig.DEFAULT_RELAY_URL.trim()

    private val mutableState = MutableStateFlow(
        initialUiState(repository.restore()).copy(
            themePreference = storedThemePreference(),
            pushEnabled = keyValueStore.getString(PUSH_ENABLED_KEY) == "true",
            gifEnabled = keyValueStore.getString(GIF_ENABLED_KEY) == "true",
        ),
    )
    val state: StateFlow<PrivoraUiState> = mutableState.asStateFlow()
    private var pollingJob: Job? = null
    private var lastPushQueueId: String? = null
    private var pushSyncTick = 0

    init {
        viewModelScope.launch {
            repository.conversation.collect { conversation ->
                notifyNewIncomingMessages(conversation)
                syncConversationState(conversation)
                if (conversation != null) {
                    if (conversation.inbound.recipientId != lastPushQueueId) {
                        lastPushQueueId = conversation.inbound.recipientId
                        viewModelScope.launch { runCatching { syncPushRegistration() } }
                    }
                    startPolling()
                } else {
                    lastPushQueueId = null
                    pollingJob?.cancel()
                    pollingJob = null
                }
            }
        }
        if (repository.restore() != null) startPolling()
    }

    fun setRelayUrl(value: String) {
        mutableState.update { current -> current.copy(relayUrl = value, relayIsValid = false) }
    }

    fun setInviteCode(value: String) {
        mutableState.update { current -> current.copy(inviteCode = value, joinedRelayUrl = null) }
    }

    fun setDraftMessage(value: String) {
        mutableState.update { current -> current.copy(draftMessage = value) }
    }

    fun toggleTheme() {
        val systemDark = (getApplication<Application>().resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val isDark = when (mutableState.value.themePreference) {
            THEME_DARK -> true
            THEME_LIGHT -> false
            else -> systemDark
        }
        val next = if (isDark) THEME_LIGHT else THEME_DARK
        runCatching { keyValueStore.putString(THEME_KEY, next) }
        mutableState.update { it.copy(themePreference = next) }
    }

    private fun storedThemePreference(): String? =
        keyValueStore.getString(THEME_KEY)?.takeIf { it == THEME_DARK || it == THEME_LIGHT }

    fun togglePushNotifications() {
        if (mutableState.value.pushEnabled) {
            runCatching { keyValueStore.putString(PUSH_ENABLED_KEY, "false") }
            mutableState.update { it.copy(pushEnabled = false, pushConsentPending = false) }
        } else {
            mutableState.update { it.copy(pushConsentPending = true) }
        }
    }

    fun confirmPushEnabled() {
        runCatching { keyValueStore.putString(PUSH_ENABLED_KEY, "true") }
        mutableState.update { it.copy(pushEnabled = true, pushConsentPending = false) }
        lastPushQueueId = null
        viewModelScope.launch { runCatching { syncPushRegistration() } }
    }

    fun dismissPushConsent() {
        mutableState.update { it.copy(pushConsentPending = false) }
    }

    fun toggleGifSearch() {
        val enabled = !mutableState.value.gifEnabled
        runCatching { keyValueStore.putString(GIF_ENABLED_KEY, if (enabled) "true" else "false") }
        mutableState.update { it.copy(gifEnabled = enabled, gifConsentPending = false) }
    }

    fun showGifConsent() {
        mutableState.update { it.copy(gifConsentPending = true) }
    }

    fun dismissGifConsent() {
        mutableState.update { it.copy(gifConsentPending = false) }
    }

    fun navigate(screen: AppScreen) {
        mutableState.update { current -> current.copy(screen = screen, statusIsError = false) }
    }

    fun validateRelay() {
        val relayUrl = mutableState.value.relayUrl.trim()
        val isValid = runCatching {
            val uri = URI(relayUrl)
            require(uri.scheme.equals("https", ignoreCase = true))
            require(!uri.host.isNullOrBlank() && uri.userInfo == null)
            require(uri.rawPath.isNullOrEmpty() || uri.rawPath == "/")
            require(uri.rawQuery == null && uri.rawFragment == null)
        }.isSuccess

        mutableState.update { current ->
            current.copy(
                relayIsValid = isValid,
                statusMessage = if (isValid) {
                    "Relay address format is valid."
                } else {
                    "Enter an HTTPS relay origin only, without a path, query or fragment."
                },
                statusIsError = !isValid,
            )
        }
    }

    fun createInvitation() {
        val relayUrl = mutableState.value.relayUrl.trim()
        if (!isValidRelayUrl(relayUrl)) {
            showError(IllegalArgumentException("Enter a valid HTTPS relay URL first."))
            return
        }
        mutableState.update { it.copy(isLoading = true, statusIsError = false, statusMessage = "Creating encrypted invitation…") }
        viewModelScope.launch {
            runCatching { repository.createInvitation(relayUrl) }
                .onSuccess { code ->
                    mutableState.update { current ->
                        current.copy(
                            screen = AppScreen.CREATE_INVITE,
                            generatedInviteCode = code,
                            isLoading = false,
                            statusIsError = false,
                            statusMessage = "Invitation created. Share it privately; it expires after 24 hours.",
                            relayIsValid = true,
                        )
                    }
                    startPolling()
                }
                .onFailure(::showError)
        }
    }

    fun joinInvitation() {
        val inviteCode = mutableState.value.inviteCode.trim()
        if (inviteCode.isBlank()) {
            showError(IllegalArgumentException("Paste an invitation code first."))
            return
        }
        mutableState.update { it.copy(isLoading = true, statusIsError = false, statusMessage = "Verifying invitation and establishing the Signal session…") }
        viewModelScope.launch {
            runCatching { repository.joinInvitation(inviteCode) }
                .onSuccess { message ->
                    mutableState.update { current ->
                        current.copy(
                            screen = AppScreen.CONVERSATION,
                            isLoading = false,
                            isConversationActive = true,
                            statusMessage = message,
                            statusIsError = false,
                        )
                    }
                    startPolling()
                }
                .onFailure(::showError)
        }
    }

    fun setReplyTo(messageId: String) {
        mutableState.update { it.copy(replyToMessageId = messageId) }
    }

    fun clearReplyTo() {
        mutableState.update { it.copy(replyToMessageId = null) }
    }

    fun sendMessage() {
        val text = mutableState.value.draftMessage
        if (text.isBlank()) return
        val replyTo = mutableState.value.replyToMessageId
        mutableState.update { it.copy(isLoading = true, statusIsError = false) }
        viewModelScope.launch {
            runCatching { repository.sendText(text, replyTo) }
                .onSuccess {
                    mutableState.update { current ->
                        current.copy(draftMessage = "", replyToMessageId = null, isLoading = false, statusIsError = false)
                    }
                    flushAfterSend()
                }
                .onFailure(::showError)
        }
    }

    fun sendPicture(uri: Uri, viewOnce: Boolean = false) {
        if (!mutableState.value.isConnected) return
        mutableState.update { it.copy(isLoading = true, statusIsError = false) }
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val image = ImageCompressor.prepare(getApplication(), uri)
                    repository.sendImage(image.dataBase64, image.mime, viewOnce)
                }
            }
                .onSuccess {
                    mutableState.update { current -> current.copy(isLoading = false, statusIsError = false) }
                    flushAfterSend()
                }
                .onFailure(::showError)
        }
    }

    private fun flushAfterSend() = viewModelScope.launch { runCatching { repository.flushPending() } }

    fun openGifs() {
        if (!mutableState.value.gifEnabled) {
            showGifConsent()
            return
        }
        mutableState.update { it.copy(gifOpen = true, gifError = "") }
    }

    fun closeGifs() {
        mutableState.update { it.copy(gifOpen = false, gifError = "") }
    }

    fun setGifQuery(value: String) {
        mutableState.update { it.copy(gifQuery = value) }
    }

    fun searchGifs() {
        val query = mutableState.value.gifQuery.trim()
        if (query.isEmpty() || mutableState.value.gifLoading) return
        mutableState.update { it.copy(gifLoading = true, gifError = "") }
        viewModelScope.launch {
            runCatching { repository.searchGifs(query) }
                .onSuccess { gifs ->
                    mutableState.update {
                        it.copy(
                            gifResults = gifs,
                            gifLoading = false,
                            gifError = if (gifs.isEmpty()) "No GIFs found." else "",
                        )
                    }
                }
                .onFailure { error ->
                    mutableState.update {
                        it.copy(
                            gifResults = emptyList(),
                            gifLoading = false,
                            gifError = error.message ?: "Could not load GIFs.",
                        )
                    }
                }
        }
    }

    fun sendGif(gif: GifResult) {
        if (!mutableState.value.isConnected || mutableState.value.gifLoading) return
        mutableState.update { it.copy(gifLoading = true, gifError = "") }
        viewModelScope.launch {
            runCatching { repository.sendGif(gif.gifPath) }
                .onSuccess {
                    mutableState.update {
                        it.copy(gifLoading = false, gifOpen = false, gifQuery = "", gifResults = emptyList())
                    }
                    flushAfterSend()
                }
                .onFailure { error ->
                    mutableState.update {
                        it.copy(gifLoading = false, gifError = error.message ?: "The GIF was not sent.")
                    }
                }
        }
    }

    suspend fun loadGifPreview(path: String): ByteArray? =
        runCatching { repository.fetchGif(path) }.getOrNull()

    fun openViewOnce(messageId: String) {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) { repository.openViewOnce(messageId) }
            }.onFailure(::showError)
        }
    }

    fun sendVoiceMessage(audioBase64: String, mime: String, durationSeconds: Double) {
        if (!mutableState.value.isConnected) return
        mutableState.update { it.copy(isLoading = true, statusIsError = false) }
        viewModelScope.launch {
            runCatching { repository.sendVoice(audioBase64, mime, durationSeconds) }
                .onSuccess {
                    mutableState.update { current -> current.copy(isLoading = false, statusIsError = false) }
                    flushAfterSend()
                }
                .onFailure(::showError)
        }
    }

    fun reactToMessage(messageId: String, emoji: String) {
        if (!mutableState.value.isConnected) return
        viewModelScope.launch {
            runCatching { repository.sendReaction(messageId, emoji) }
                .onSuccess { flushAfterSend() }
                .onFailure(::showError)
        }
    }

    fun showVerification() {
        mutableState.update { current ->
            current.copy(screen = AppScreen.VERIFY, isLoading = true, safetyNumber = "", statusIsError = false)
        }
        viewModelScope.launch {
            runCatching { repository.safetyNumber() }
                .onSuccess { safetyNumber ->
                    mutableState.update { current ->
                        current.copy(
                            safetyNumber = safetyNumber,
                            isLoading = false,
                            statusMessage = "Compare every digit with your contact using a separate trusted channel.",
                            statusIsError = false,
                        )
                    }
                }
                .onFailure(::showError)
        }
    }

    fun endConversation() {
        mutableState.update { it.copy(isLoading = true, statusMessage = "Closing conversation…", statusIsError = false) }
        viewModelScope.launch {
            runCatching { repository.endConversation() }
                .onSuccess {
                    pollingJob?.cancel()
                    pollingJob = null
                    val current = mutableState.value
                    mutableState.value = freshState("Conversation ended. Device identity keys remain stored locally.")
                        .copy(themePreference = current.themePreference, pushEnabled = current.pushEnabled, gifEnabled = current.gifEnabled)
                }
                .onFailure(::showError)
        }
    }

    private fun startPolling() {
        if (pollingJob?.isActive == true) return
        pollingJob = viewModelScope.launch {
            while (isActive) {
                runCatching { repository.pollOnce() }
                    .onFailure { error ->
                        mutableState.update { current ->
                            if (current.isConversationActive) current.copy(
                                statusMessage = error.message ?: "Relay connection temporarily unavailable.",
                                statusIsError = true,
                            ) else current
                        }
                    }
                if (pushSyncTick <= 0) {
                    pushSyncTick = PUSH_SYNC_TICKS
                    runCatching { syncPushRegistration() }
                } else {
                    pushSyncTick -= 1
                }
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    private suspend fun syncPushRegistration() {
        if (!mutableState.value.pushEnabled) return
        val conversation = repository.restore() ?: return
        val app = getApplication<Application>()
        val recipientId = conversation.inbound.recipientId
        if (PushTokenStore.isRegistered(app, recipientId)) return
        val token = PushTokenStore.token(app)
            ?: PushTokens.fetch(app)?.also { PushTokenStore.saveToken(app, it) }
            ?: return
        if (PushTokenStore.isRegistered(app, recipientId)) return
        repository.registerPushToken(token)
        PushTokenStore.markRegistered(app, recipientId, token)
    }

    private fun notifyNewIncomingMessages(conversation: PersistedConversation?) {
        if (conversation == null) return
        // FCM shows notifications for the background and closed app. Keep local
        // notifications only as a fallback when Firebase is not configured.
        if (PushTokenStore.token(getApplication()) != null) return
        if (ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        val knownIds = mutableState.value.messages.mapTo(HashSet()) { it.id }
        val count = conversation.messages.count {
            !it.isOutgoing && it.deliveryStatus != "system" && it.id !in knownIds
        }
        if (count > 0) MessageNotifications.show(getApplication(), count)
    }

    private fun syncConversationState(conversation: PersistedConversation?) {
        if (conversation == null) {
            val hasDefault = hasDefaultRelay()
            mutableState.update { current ->
                if (!current.isConversationActive) current
                else current.copy(
                    screen = AppScreen.HOME,
                    isConversationActive = false,
                    isConnected = false,
                    relayUrl = if (hasDefault) defaultRelayUrl else current.relayUrl,
                    relayIsValid = hasDefault || current.relayIsValid,
                    usesDefaultRelay = hasDefault,
                    generatedInviteCode = "",
                    messages = emptyList(),
                    replyToMessageId = null,
                    safetyNumber = "",
                    statusMessage = "The secure conversation has ended.",
                    statusIsError = false,
                )
            }
            return
        }
        mutableState.update { current ->
            current.copy(
                relayUrl = conversation.relayUrl,
                generatedInviteCode = conversation.localInviteCode.orEmpty(),
                screen = if (conversation.isConnected && !current.isConnected && current.screen != AppScreen.VERIFY) {
                    AppScreen.CONVERSATION
                } else {
                    current.screen
                },
                isConversationActive = true,
                isConnected = conversation.isConnected,
                messages = conversation.messages,
                statusMessage = when {
                    conversation.localCloseRequested -> "Closing conversation. Waiting for relay cleanup to finish."
                    conversation.isConnected -> "End-to-end encrypted session connected."
                    conversation.localRole == ROLE_INVITER -> "Invitation is active. Waiting for the other device to join."
                    else -> "Secure pairing started. Waiting for the inviter to confirm the session."
                },
                statusIsError = false,
            )
        }
    }

    private fun showError(error: Throwable) {
        mutableState.update { current ->
            current.copy(
                statusMessage = error.message ?: "The requested action could not be completed.",
                statusIsError = true,
                isLoading = false,
            )
        }
    }

    private fun isValidRelayUrl(value: String): Boolean = runCatching {
        val uri = URI(value)
        uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank() &&
            uri.userInfo == null && (uri.rawPath.isNullOrEmpty() || uri.rawPath == "/") &&
            uri.rawQuery == null && uri.rawFragment == null
    }.getOrDefault(false)

    private fun hasDefaultRelay(): Boolean = defaultRelayUrl.isNotBlank() && isValidRelayUrl(defaultRelayUrl)

    // State for a device with no active conversation. When a relay address is built in,
    // it is filled in and valid, so the user never has to type or validate an address.
    private fun freshState(statusMessage: String? = null): PrivoraUiState {
        val hasDefault = hasDefaultRelay()
        return PrivoraUiState(
            relayUrl = if (hasDefault) defaultRelayUrl else "",
            relayIsValid = hasDefault,
            usesDefaultRelay = hasDefault,
            statusMessage = statusMessage
                ?: if (hasDefault) "Ready. Tap Create a one-time invitation to begin." else "Choose a relay address to begin.",
        )
    }

    private fun initialUiState(conversation: PersistedConversation?): PrivoraUiState =
        if (conversation == null) freshState()
        else PrivoraUiState(
            screen = if (!conversation.isConnected && !conversation.localInviteCode.isNullOrBlank()) {
                AppScreen.CREATE_INVITE
            } else {
                AppScreen.CONVERSATION
            },
            relayUrl = conversation.relayUrl,
            usesDefaultRelay = hasDefaultRelay(),
            statusMessage = "Restoring your encrypted conversation…",
            isConversationActive = true,
            isConnected = conversation.isConnected,
            messages = conversation.messages,
        )

    private companion object {
        const val POLL_INTERVAL_MS = 2_000L
        const val PUSH_SYNC_TICKS = 5
        const val ROLE_INVITER = "inviter"
        const val THEME_KEY = "app.theme"
        const val PUSH_ENABLED_KEY = "app.push.enabled"
        const val GIF_ENABLED_KEY = "app.gif.enabled"
    }
}
