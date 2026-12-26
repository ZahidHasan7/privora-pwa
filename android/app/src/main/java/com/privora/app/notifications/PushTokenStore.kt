package com.privora.app.notifications

import android.content.Context

/** Saves the FCM device token and the last queue that accepted it. */
internal object PushTokenStore {
    private const val PREFS = "privora_push"
    private const val TOKEN_KEY = "fcm_token"
    private const val REGISTERED_PREFIX = "registered_"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun token(context: Context): String? = prefs(context).getString(TOKEN_KEY, null)?.takeIf { it.isNotBlank() }

    fun saveToken(context: Context, token: String) {
        if (token.isNotBlank()) prefs(context).edit().putString(TOKEN_KEY, token).apply()
    }

    fun isRegistered(context: Context, recipientId: String): Boolean {
        val current = token(context) ?: return false
        return prefs(context).getString(REGISTERED_PREFIX + recipientId, null) == current
    }

    fun markRegistered(context: Context, recipientId: String, token: String) {
        prefs(context).edit().putString(REGISTERED_PREFIX + recipientId, token).apply()
    }
}
