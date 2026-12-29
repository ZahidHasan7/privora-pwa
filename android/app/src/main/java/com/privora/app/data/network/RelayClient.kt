package com.privora.app.data.network

import com.privora.app.data.crypto.RelayRequestSigner
import com.privora.app.domain.model.QueueCreated
import com.privora.app.domain.model.RelayMessage
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URI
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

class RelayClient(
    relayBaseUrl: String,
    private val httpClient: OkHttpClient = defaultHttpClient(),
) {
    private val baseUrl: String = normalizeRelayUrl(relayBaseUrl)

    fun createQueue(recipientKey: String, bindHash: String, encryptedBundleBase64: String): QueueCreated {
        val body = JsonObject().apply {
            addProperty("recipientKey", recipientKey)
            addProperty("bindHash", bindHash)
            addProperty("bundle", encryptedBundleBase64)
            addProperty("ttlSeconds", INVITE_TTL_SECONDS)
        }.toString()
        val response = execute("POST", "/queues", body.toByteArray(), contentType = JSON_MEDIA_TYPE)
        val json = JsonParser.parseString(response).asJsonObject
        return QueueCreated(json.get("recipientId").asString, json.get("senderId").asString)
    }

    fun fetchInviteBundle(senderId: String, bindToken: String): String {
        val response = execute("GET", "/queues/${pathSegment(senderId)}/bundle", token = bindToken)
        return JsonParser.parseString(response).asJsonObject.get("bundle").asString
    }

    fun bindSender(senderId: String, senderKey: String, bindToken: String) {
        val body = JsonObject().apply {
            addProperty("senderKey", senderKey)
            addProperty("bindToken", bindToken)
        }.toString()
        execute("POST", "/queues/${pathSegment(senderId)}/key", body.toByteArray(), contentType = JSON_MEDIA_TYPE)
    }

    fun sendMessage(senderId: String, ciphertext: ByteArray, signer: RelayRequestSigner) {
        execute("POST", "/queues/${pathSegment(senderId)}/messages", ciphertext, signer = signer)
    }

    fun registerPushToken(recipientId: String, token: String, signer: RelayRequestSigner) {
        execute(
            "POST",
            "/queues/${pathSegment(recipientId)}/push",
            token.toByteArray(Charsets.UTF_8),
            signer = signer,
        )
    }

    fun getMessages(recipientId: String, signer: RelayRequestSigner): List<RelayMessage> {
        val response = execute("GET", "/queues/${pathSegment(recipientId)}/messages", signer = signer)
        val messageArray = JsonParser.parseString(response).asJsonObject.getAsJsonArray("messages")
        return messageArray.map { messageElement ->
            val message = messageElement.asJsonObject
            RelayMessage(message.get("id").asString, message.get("body").asString)
        }
    }

    fun acknowledgeMessage(recipientId: String, messageId: String, signer: RelayRequestSigner) {
        execute(
            "DELETE",
            "/queues/${pathSegment(recipientId)}/messages/${pathSegment(messageId)}",
            signer = signer,
        )
    }

    fun deleteQueue(recipientId: String, signer: RelayRequestSigner) {
        execute("DELETE", "/queues/${pathSegment(recipientId)}", signer = signer)
    }

    fun searchGifs(query: String): List<GifResult> {
        val request = Request.Builder().url("$baseUrl/gifs/search?q=${pathSegment(query)}").get().build()
        try {
            httpClient.newCall(request).execute().use { response ->
                if (response.code == 503) throw RelayException("GIF search is not set up on the relay yet. Relay: $baseUrl")
                if (response.code == 504) throw RelayException("GIF search timed out. Try again.")
                if (!response.isSuccessful) throw RelayException("GIF search is not available right now. HTTP ${response.code}. Relay: $baseUrl")
                val gifs = JsonParser.parseString(response.body?.string().orEmpty()).asJsonObject.getAsJsonArray("gifs")
                return gifs.mapNotNull { element ->
                    runCatching {
                        val gif = element.asJsonObject
                        GifResult(
                            id = gif.get("id").asString,
                            title = gif.get("title").asString,
                            previewPath = gif.get("preview").asString,
                            gifPath = gif.get("gif").asString,
                        )
                    }.getOrNull()
                }
            }
        } catch (error: IOException) {
            throw RelayException("Could not reach the relay at $baseUrl.")
        }
    }

    fun fetchGif(path: String): ByteArray {
        require(path.startsWith("/gifs/")) { "Invalid GIF address." }
        val request = Request.Builder().url(baseUrl + path).get().build()
        try {
            httpClient.newCall(request).execute().use { response ->
                if (response.code == 413) throw RelayException("This GIF is too large to send.")
                if (response.code == 504) throw RelayException("Loading the GIF timed out. Try again.")
                if (!response.isSuccessful) throw RelayException("Could not load the GIF. HTTP ${response.code}. Relay: $baseUrl")
                val bytes = response.body?.bytes() ?: ByteArray(0)
                if (bytes.isEmpty()) throw RelayException("Could not load the GIF.")
                return bytes
            }
        } catch (error: IOException) {
            throw RelayException("Could not reach the relay at $baseUrl.")
        }
    }

    private fun execute(
        method: String,
        path: String,
        body: ByteArray? = null,
        contentType: String? = null,
        token: String? = null,
        signer: RelayRequestSigner? = null,
    ): String {
        val requestUrl = baseUrl + path
        val bodyBytes = body ?: ByteArray(0)
        val requestBuilder = Request.Builder().url(requestUrl)
        token?.let { requestBuilder.header("x-bind-token", it) }

        if (signer != null) {
            val timestamp = System.currentTimeMillis().toString()
            val nonce = randomNonce()
            requestBuilder
                .header("x-ts", timestamp)
                .header("x-nonce", nonce)
                .header("x-sig", signer.sign(method, path, timestamp, nonce, bodyBytes))
        }

        val requestBody = when {
            method == "GET" -> null
            contentType == JSON_MEDIA_TYPE -> bodyBytes.toRequestBody(JSON_MEDIA_TYPE.toMediaType())
            body != null -> body.toRequestBody(BINARY_MEDIA_TYPE.toMediaType())
            else -> ByteArray(0).toRequestBody(BINARY_MEDIA_TYPE.toMediaType())
        }

        requestBuilder.method(method, requestBody)
        contentType?.let { requestBuilder.header("content-type", it) }
        val request = requestBuilder.build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw RelayException("Relay request failed (${response.code}).")
            }
            return response.body?.string().orEmpty()
        }
    }

    private fun randomNonce(): String = ByteArray(NONCE_BYTES)
        .also(SecureRandom()::nextBytes)
        .joinToString("") { byte -> "%02x".format(byte) }

    private fun pathSegment(value: String): String =
        java.net.URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

    private fun normalizeRelayUrl(value: String): String {
        val uri = URI(value.trim())
        require(uri.scheme.equals("https", ignoreCase = true)) { "Relay URL must use HTTPS." }
        require(uri.host != null && uri.userInfo == null) { "Enter a valid relay URL." }
        require(uri.rawPath.isNullOrEmpty() || uri.rawPath == "/") {
            "Relay URL must be the HTTPS origin only, without a path prefix."
        }
        require(uri.rawQuery == null && uri.rawFragment == null) { "Relay URL must not include a query or fragment." }
        return URI(uri.scheme, null, uri.host, uri.port, null, null, null).toString().trimEnd('/')
    }

    companion object {
        private const val INVITE_TTL_SECONDS = 86_400
        private const val NONCE_BYTES = 16
        private const val JSON_MEDIA_TYPE = "application/json"
        private const val BINARY_MEDIA_TYPE = "application/octet-stream"

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }
}

class RelayException(message: String) : IllegalStateException(message)

data class GifResult(
    val id: String,
    val title: String,
    val previewPath: String,
    val gifPath: String,
)
