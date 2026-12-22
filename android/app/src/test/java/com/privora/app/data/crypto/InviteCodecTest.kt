package com.privora.app.data.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class InviteCodecTest {
    private val codec = InviteCodec()

    @Test
    fun encryptedBundleCanBeOpenedWithInviteSecret() {
        val secret = CryptoPrimitives.base64UrlEncode(ByteArray(32) { it.toByte() })
        val fields = listOf("one-time-pre-key", "signed-pre-key", "signature", "aW5pdGlhbC1rZXk=", "kyber-key", "kyber-signature")
        val encrypted = codec.encryptBundle(fields, secret)
        val expectedHash = CryptoPrimitives.sha256Base64Url(Base64.getDecoder().decode(fields[3]))

        val decrypted = codec.decryptBundle(encrypted, secret, expectedHash)

        assertEquals(fields, decrypted)
    }

    @Test
    fun anEmptyBundleCanBeSealedForTheJoiningDevicesInboundQueue() {
        val secret = CryptoPrimitives.base64UrlEncode(ByteArray(32) { 3 })
        val encrypted = codec.encryptBundle(emptyList(), secret)
        assertTrue(encrypted.isNotBlank())
        assertTrue(Base64.getDecoder().decode(encrypted).size > 28)
    }

    @Test(expected = IllegalArgumentException::class)
    fun inviteRejectsMalformedRelayQueueIds() {
        val secret = CryptoPrimitives.base64UrlEncode(ByteArray(32) { 4 })
        val fields = listOf("a", "b", "c", "aWQ=", "e", "f")
        codec.parseInvite(codec.buildInviteCode("https://relay.example.test", "not-a-relay-id", secret, fields))
    }

    @Test(expected = IllegalArgumentException::class)
    fun inviteRejectsRelayPathPrefixThatWouldBreakRelaySignatureValidation() {
        val secret = CryptoPrimitives.base64UrlEncode(ByteArray(32) { 8 })
        val fields = listOf("a", "b", "c", "aWQ=", "e", "f")
        codec.buildInviteCode("https://relay.example.test/proxy", "A".repeat(32), secret, fields)
    }

    @Test
    fun inviteCodeRoundTripsAndContainsHttpsRelay() {
        val secret = CryptoPrimitives.base64UrlEncode(ByteArray(32) { 9 })
        val fields = listOf("a", "b", "c", "aWQ=", "e", "f")
        val senderId = "A".repeat(32)
        val code = codec.buildInviteCode("https://relay.example.test/", senderId, secret, fields)

        val invite = codec.parseInvite(code)

        assertEquals("https://relay.example.test", invite.relayUrl)
        assertEquals(senderId, invite.senderId)
        assertEquals(secret, invite.secret)
        assertTrue(codec.bindToken(secret).length == 43)
    }
}
