package com.privora.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.viewmodel.compose.viewModel
import com.privora.app.ui.screens.ConversationScreen
import com.privora.app.ui.screens.CreateInviteScreen
import com.privora.app.ui.screens.HomeScreen
import com.privora.app.ui.screens.JoinInviteScreen
import com.privora.app.ui.screens.VerificationScreen

@Composable
internal fun PrivoraApp(mainViewModel: MainViewModel = viewModel()) {
    val uiState by mainViewModel.state.collectAsState()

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
            onEndConversation = mainViewModel::endConversation,
        )
        AppScreen.VERIFY -> VerificationScreen(
            state = uiState,
            onBack = { mainViewModel.navigate(AppScreen.CONVERSATION) },
            onRefresh = mainViewModel::showVerification,
        )
    }
}
