package com.privora.app.data.crypto

import com.privora.app.domain.model.InvitePayload
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.nio.charset.StandardCharsets
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Implements the invite envelope used by the existing PRIVORA Node client. */
class InviteCodec {
    fun encryptBundle(bundleFields: List<String>, secret: String): String {
        require(bundleFields.isEmpty() || bundleFields.size == SIGNAL_BUNDLE_FIELD_COUNT) { "Unexpected Signal pre-key bundle." }
        val key = deriveInviteKey(secret)
        val iv = CryptoPrimitives.randomBytes(GCM_IV_LENGTH)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, AES_KEY_ALGORITHM), GCMParameterSpec(GCM_TAG_BITS, iv))
        val bundleJson = JsonArray().apply { bundleFields.forEach(::add) }
        val plaintext = bundleJson.toString().toByteArray(StandardCharsets.UTF_8)
        return CryptoPrimitives.base64Encode(iv + cipher.doFinal(plaintext))
    }

    fun buildInviteCode(
        relayUrl: String,
        senderId: String,
        secret: String,
        bundleFields: List<String>,
    ): String {
        require(bundleFields.size == SIGNAL_BUNDLE_FIELD_COUNT) { "Unexpected Signal pre-key bundle." }
        val relayUri = java.net.URI(relayUrl.trim())
        require(relayUri.scheme.equals("https", ignoreCase = true) && !relayUri.host.isNullOrBlank()) {
            "Invitation relay must use HTTPS."
        }
        require(relayUri.userInfo == null && (relayUri.rawPath.isNullOrEmpty() || relayUri.rawPath == "/") &&
            relayUri.rawQuery == null && relayUri.rawFragment == null
        ) {
            "Invitation relay URL must be an HTTPS origin without a path, query or fragment."
        }
        require(senderId.matches(RELAY_ID_PATTERN)) { "Invitation sender ID is invalid." }
        require(secret.matches(BASE64_URL_32_BYTES_PATTERN)) { "Invitation secret is invalid." }
        val normalizedRelayUrl = java.net.URI(
            relayUri.scheme,
            null,
            relayUri.host,
            relayUri.port,
            null,
            null,
            null,
        ).toString().trimEnd('/')
        val payload = JsonObject().apply {
            addProperty("r", normalizedRelayUrl)
            addProperty("s", senderId)
            addProperty("k", secret)
            addProperty("h", CryptoPrimitives.sha256Base64Url(CryptoPrimitives.base64Decode(bundleFields[3])))
        }
        return CryptoPrimitives.base64UrlEncode(payload.toString().toByteArray(StandardCharsets.UTF_8))
    }

    fun parseInvite(code: String): InvitePayload {
        val normalizedCode = code.trim().removePrefix("INVITE ").trim()
        require(normalizedCode.isNotBlank()) { "Enter an invitation code." }
        require(normalizedCode.length <= MAX_INVITE_CODE_LENGTH) { "Invitation code is too long." }
        require(normalizedCode.matches(INVITE_CODE_PATTERN)) { "Invitation code contains unsupported characters." }
        val payload = JsonParser.parseString(
            String(CryptoPrimitives.base64UrlDecode(normalizedCode), StandardCharsets.UTF_8),
        ).asJsonObject
        val relayUrl = payload.get("r")?.asString.orEmpty()
        val senderId = payload.get("s")?.asString.orEmpty()
        val secret = payload.get("k")?.asString.orEmpty()
        val identityHash = payload.get("h")?.asString.orEmpty()
        val relayUri = runCatching { java.net.URI(relayUrl) }.getOrElse {
            throw IllegalArgumentException("Invitation relay URL is invalid.", it)
        }
        require(relayUri.scheme.equals("https", ignoreCase = true) && !relayUri.host.isNullOrBlank()) {
            "Invitation relay must use HTTPS."
        }
        require(relayUri.userInfo == null && (relayUri.rawPath.isNullOrEmpty() || relayUri.rawPath == "/") &&
            relayUri.rawQuery == null && relayUri.rawFragment == null
        ) {
            "Invitation relay URL must be an HTTPS origin without a path, query or fragment."
        }
        require(senderId.matches(RELAY_ID_PATTERN)) { "Invitation sender ID is invalid." }
        require(secret.matches(BASE64_URL_32_BYTES_PATTERN)) { "Invitation secret is invalid." }
        require(identityHash.matches(BASE64_URL_32_BYTES_PATTERN)) { "Invitation identity hash is invalid." }
        val normalizedRelayUrl = java.net.URI(
            relayUri.scheme,
            null,
            relayUri.host,
            relayUri.port,
            null,
            null,
            null,
        ).toString().trimEnd('/')
        return InvitePayload(normalizedRelayUrl, senderId, secret, identityHash)
    }

    fun decryptBundle(encodedBundle: String, secret: String, expectedIdentityHash: String): List<String> {
        val sealed = CryptoPrimitives.base64Decode(encodedBundle)
        require(sealed.size > GCM_IV_LENGTH + GCM_TAG_LENGTH) { "Invitation bundle is malformed." }
        val iv = sealed.copyOfRange(0, GCM_IV_LENGTH)
        val ciphertext = sealed.copyOfRange(GCM_IV_LENGTH, sealed.size)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(deriveInviteKey(secret), AES_KEY_ALGORITHM),
            GCMParameterSpec(GCM_TAG_BITS, iv),
        )
        val plaintext = cipher.doFinal(ciphertext)
        val fieldsJson = JsonParser.parseString(String(plaintext, StandardCharsets.UTF_8)).asJsonArray
        val fields = fieldsJson.map { it.asString }
        require(fields.size == SIGNAL_BUNDLE_FIELD_COUNT) { "Invitation has an unsupported pre-key bundle." }

        val actualIdentityHash = CryptoPrimitives.sha256Base64Url(CryptoPrimitives.base64Decode(fields[3]))
        require(actualIdentityHash == expectedIdentityHash) {
            "Identity key does not match this invitation. Do not continue."
        }
        return fields
    }

    fun bindToken(secret: String): String = CryptoPrimitives.base64UrlEncode(
        CryptoPrimitives.hkdfSha256(
            CryptoPrimitives.base64UrlDecode(secret),
            INVITE_BIND_LABEL,
        ),
    )

    fun bindHash(secret: String): String = CryptoPrimitives.sha256Base64Url(
        bindToken(secret).toByteArray(StandardCharsets.UTF_8),
    )

    private fun deriveInviteKey(secret: String): ByteArray = CryptoPrimitives.hkdfSha256(
        CryptoPrimitives.base64UrlDecode(secret),
        INVITE_ENCRYPTION_LABEL,
    )

    companion object {
        internal val RELAY_ID_PATTERN = Regex("^[A-Za-z0-9_-]{32}$")
        internal val BASE64_URL_32_BYTES_PATTERN = Regex("^[A-Za-z0-9_-]{43}$")
        private val INVITE_CODE_PATTERN = Regex("^[A-Za-z0-9_-]+$")

        private const val INVITE_ENCRYPTION_LABEL = "privora-invite-enc"
        const val INVITE_BIND_LABEL = "privora-invite-bind"
        const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        const val AES_KEY_ALGORITHM = "AES"
        const val GCM_IV_LENGTH = 12
        const val GCM_TAG_LENGTH = 16
        const val GCM_TAG_BITS = 128
        const val SIGNAL_BUNDLE_FIELD_COUNT = 6
        private const val MAX_INVITE_CODE_LENGTH = 4_096
    }
}
