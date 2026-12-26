package com.privora.app.notifications

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/** Receives the FCM device token and messages. Notifications use generic text only. */
class PrivoraMessagingService : FirebaseMessagingService() {
    override fun onCreate() {
        super.onCreate()
        MessageNotifications.ensureChannel(this)
    }

    override fun onNewToken(token: String) {
        PushTokenStore.saveToken(this, token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        // Android shows notification messages while the app is in the background or closed.
        // In the foreground, the open chat updates through its normal relay polling.
    }
}
