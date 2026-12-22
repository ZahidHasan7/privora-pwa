package com.privora.app.data.crypto

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal object CryptoPrimitives {
    private const val HMAC_SHA256 = "HmacSHA256"

    fun randomBytes(size: Int): ByteArray = ByteArray(size).also(java.security.SecureRandom()::nextBytes)

    fun base64UrlEncode(value: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(value)

    fun base64UrlDecode(value: String): ByteArray = Base64.getUrlDecoder().decode(value)

    fun base64Encode(value: ByteArray): String = Base64.getEncoder().encodeToString(value)

    fun base64Decode(value: String): ByteArray = Base64.getDecoder().decode(value)

    fun sha256(value: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(value)

    fun sha256Base64Url(value: ByteArray): String = base64UrlEncode(sha256(value))

    fun hkdfSha256(inputKeyMaterial: ByteArray, info: String, outputLength: Int = 32): ByteArray {
        require(outputLength in 1..(255 * 32))
        val salt = ByteArray(32)
        val extract = Mac.getInstance(HMAC_SHA256)
        extract.init(SecretKeySpec(salt, HMAC_SHA256))
        val pseudorandomKey = extract.doFinal(inputKeyMaterial)

        val expand = Mac.getInstance(HMAC_SHA256)
        expand.init(SecretKeySpec(pseudorandomKey, HMAC_SHA256))
        val infoBytes = info.toByteArray(StandardCharsets.UTF_8)
        val output = ByteBuffer.allocate(outputLength)
        var previousBlock = ByteArray(0)
        var blockIndex = 1

        while (output.hasRemaining()) {
            expand.reset()
            expand.update(previousBlock)
            expand.update(infoBytes)
            expand.update(blockIndex.toByte())
            previousBlock = expand.doFinal()
            val bytesToCopy = minOf(previousBlock.size, output.remaining())
            output.put(previousBlock, 0, bytesToCopy)
            blockIndex += 1
        }

        return output.array()
    }
}
