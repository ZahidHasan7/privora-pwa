package com.privora.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.viewmodel.compose.viewModel
import com.privora.app.ui.screens.ConversationScreen
import com.privora.app.ui.screens.CreateInviteScreen
import com.privora.app.ui.screens.HomeScreen
import com.privora.app.ui.screens.JoinInviteScreen
import com.privora.app.ui.screens.VerificationScreen
import com.privora.app.ui.theme.PrivoraTheme

@Composable
internal fun PrivoraApp(mainViewModel: MainViewModel = viewModel()) {
    val uiState by mainViewModel.state.collectAsState()
    val darkTheme = when (uiState.themePreference) {
        THEME_DARK -> true
        THEME_LIGHT -> false
        else -> isSystemInDarkTheme()
    }

    PrivoraTheme(darkTheme = darkTheme, onToggleTheme = mainViewModel::toggleTheme) {
        when (uiState.screen) {
            AppScreen.HOME -> HomeScreen(
                state = uiState,
                onRelayChange = mainViewModel::setRelayUrl,
                onValidateRelay = mainViewModel::validateRelay,
                onCreateInvite = { mainViewModel.navigate(AppScreen.CREATE_INVITE) },
                onJoinInvite = { mainViewModel.navigate(AppScreen.JOIN_INVITE) },
                onResumeConversation = {
                    val target = if (!uiState.isConnected && uiState.generatedInviteCode.isNotBlank()) AppScreen.CREATE_INVITE else AppScreen.CONVERSATION
                    mainViewModel.navigate(target)
                },
            )
            AppScreen.CREATE_INVITE -> CreateInviteScreen(
                state = uiState,
                onBack = { mainViewModel.navigate(AppScreen.HOME) },
                onCreate = mainViewModel::createInvitation,
            )
            AppScreen.JOIN_INVITE -> JoinInviteScreen(
                state = uiState,
                onBack = { mainViewModel.navigate(AppScreen.HOME) },
                onInviteChange = mainViewModel::setInviteCode,
                onJoin = mainViewModel::joinInvitation,
            )
            AppScreen.CONVERSATION -> ConversationScreen(
                state = uiState,
                onBack = { mainViewModel.navigate(AppScreen.HOME) },
                onVerify = mainViewModel::showVerification,
                onDraftChange = mainViewModel::setDraftMessage,
                onSend = mainViewModel::sendMessage,
                replyToMessageId = uiState.replyToMessageId,
                onReplyTo = mainViewModel::setReplyTo,
                onClearReply = mainViewModel::clearReplyTo,
                onSendVoice = mainViewModel::sendVoiceMessage,
                onPickPicture = { uri, viewOnce -> mainViewModel.sendPicture(uri, viewOnce) },
                onOpenGifs = mainViewModel::openGifs,
                onCloseGifs = mainViewModel::closeGifs,
                onGifQueryChange = mainViewModel::setGifQuery,
                onSearchGifs = mainViewModel::searchGifs,
                onSendGif = mainViewModel::sendGif,
                onLoadGif = mainViewModel::loadGifPreview,
                onOpenViewOnce = mainViewModel::openViewOnce,
                onReact = mainViewModel::reactToMessage,
                onEndConversation = mainViewModel::endConversation,
                onTogglePush = mainViewModel::togglePushNotifications,
                onConfirmPush = mainViewModel::confirmPushEnabled,
                onDismissPushConsent = mainViewModel::dismissPushConsent,
                onToggleGif = mainViewModel::toggleGifSearch,
                onDismissGifConsent = mainViewModel::dismissGifConsent,
            )
            AppScreen.VERIFY -> VerificationScreen(
                state = uiState,
                onBack = { mainViewModel.navigate(AppScreen.CONVERSATION) },
                onRefresh = mainViewModel::showVerification,
            )
        }
    }
}

internal const val THEME_DARK = "dark"
internal const val THEME_LIGHT = "light"
