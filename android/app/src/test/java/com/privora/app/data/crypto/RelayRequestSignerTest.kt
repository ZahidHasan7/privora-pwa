package com.privora.app.data.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

class RelayRequestSignerTest {
    @Test
    fun signatureVerifiesUsingTheRelayPublicKeyAndCanonicalRequestBytes() {
        val signer = RelayRequestSigner.generate()
        val method = "POST"
        val path = "/queues/example/messages"
        val timestamp = "1765584000000"
        val nonce = "00112233445566778899aabbccddeeff"
        val body = "ciphertext".toByteArray()
        val bodyHash = CryptoPrimitives.sha256Base64Url(body)
        val signingInput = listOf(
            "privora-relay-v1",
            method,
            path,
            timestamp,
            nonce,
            bodyHash,
        ).joinToString("\n").toByteArray(Charsets.UTF_8)
        val publicKeyPrefix = byteArrayOf(
            0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00,
        )
        val rawPublicKey = Base64.getUrlDecoder().decode(signer.publicKeyBase64Url())
        val publicKey = KeyFactory.getInstance("Ed25519").generatePublic(
            X509EncodedKeySpec(publicKeyPrefix + rawPublicKey),
        )
        val verifier = Signature.getInstance("Ed25519")
        verifier.initVerify(publicKey)
        verifier.update(signingInput)

        assertEquals(true, verifier.verify(Base64.getUrlDecoder().decode(
            signer.sign(method, path, timestamp, nonce, body),
        )))
    }

    @Test
    fun generatedSignerCanBeRestoredAndSignsRequestsDeterministicallyForSameNonce() {
        val signer = RelayRequestSigner.generate()
        val restored = RelayRequestSigner.restore(
            signer.exportPrivateKeyPkcs8(),
            signer.publicKeyBase64Url(),
        )
        val body = "payload".toByteArray()

        val first = signer.sign("POST", "/queues/abc/messages", "1700000000000", "0123456789abcdef", body)
        val second = restored.sign("POST", "/queues/abc/messages", "1700000000000", "0123456789abcdef", body)
        val changedPath = signer.sign("POST", "/queues/other/messages", "1700000000000", "0123456789abcdef", body)

        assertEquals(first, second)
        assertNotEquals(first, changedPath)
    }
}
