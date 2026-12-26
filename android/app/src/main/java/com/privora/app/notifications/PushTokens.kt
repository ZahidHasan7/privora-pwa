package com.privora.app.notifications

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** Gets the Firebase Cloud Messaging token when Firebase is configured in this build. */
internal object PushTokens {
    suspend fun fetch(context: Context): String? {
        if (FirebaseApp.getApps(context).isEmpty()) return null
        return try {
            suspendCancellableCoroutine { continuation ->
                FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                    if (continuation.isActive) {
                        val value = if (task.isSuccessful) task.result else null
                        continuation.resume(value?.takeIf { it.isNotBlank() })
                    }
                }
            }
        } catch (error: Throwable) {
            null
        }
    }
}
