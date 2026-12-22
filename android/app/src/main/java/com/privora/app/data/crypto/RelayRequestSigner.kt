package com.privora.app.data.crypto

import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec

/** Ed25519 request authentication compatible with relay/src/app.ts. Android 13+ is required. */
class RelayRequestSigner private constructor(private val privateKey: PrivateKey, private val publicKeyRaw: ByteArray) {
    fun publicKeyBase64Url(): String = CryptoPrimitives.base64UrlEncode(publicKeyRaw)

    fun sign(method: String, path: String, timestamp: String, nonce: String, body: ByteArray): String {
        val bodyHash = CryptoPrimitives.sha256Base64Url(body)
        val signingInput = listOf("privora-relay-v1", method.uppercase(), path, timestamp, nonce, bodyHash)
            .joinToString("\n")
            .toByteArray(Charsets.UTF_8)
        val signature = Signature.getInstance(ED25519_ALGORITHM)
        signature.initSign(privateKey)
        signature.update(signingInput)
        return CryptoPrimitives.base64UrlEncode(signature.sign())
    }

    fun exportPrivateKeyPkcs8(): String = CryptoPrimitives.base64Encode(privateKey.encoded)

    companion object {
        private const val ED25519_ALGORITHM = "Ed25519"
        private const val ED25519_PUBLIC_KEY_LENGTH = 32

        fun generate(): RelayRequestSigner {
            val keyPair = KeyPairGenerator.getInstance(ED25519_ALGORITHM).generateKeyPair()
            return fromKeyPair(keyPair)
        }

        fun restore(privateKeyPkcs8: String, publicKeyBase64Url: String): RelayRequestSigner {
            val privateKey = KeyFactory.getInstance(ED25519_ALGORITHM)
                .generatePrivate(PKCS8EncodedKeySpec(CryptoPrimitives.base64Decode(privateKeyPkcs8)))
            val publicKey = CryptoPrimitives.base64UrlDecode(publicKeyBase64Url)
            require(publicKey.size == ED25519_PUBLIC_KEY_LENGTH) { "Invalid Ed25519 public key." }
            return RelayRequestSigner(privateKey, publicKey)
        }

        private fun fromKeyPair(keyPair: KeyPair): RelayRequestSigner {
            val publicKeyEncoded = keyPair.public.encoded
            val rawPublicKey = publicKeyEncoded.copyOfRange(
                publicKeyEncoded.size - ED25519_PUBLIC_KEY_LENGTH,
                publicKeyEncoded.size,
            )
            return RelayRequestSigner(keyPair.private, rawPublicKey)
        }
    }
}
