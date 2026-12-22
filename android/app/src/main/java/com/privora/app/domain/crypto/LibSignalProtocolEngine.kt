package com.privora.app.domain.crypto

import com.privora.app.data.storage.EncryptedKeyValueStore
import com.privora.app.data.storage.PersistentSignalProtocolStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.SessionBuilder
import org.signal.libsignal.protocol.SessionCipher
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.fingerprint.NumericFingerprintGenerator
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.kem.KEMPublicKey
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.signal.libsignal.protocol.message.PreKeySignalMessage
import org.signal.libsignal.protocol.message.SignalMessage
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyBundle
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import java.nio.charset.StandardCharsets

/**
 * Android implementation of the same six-field PQXDH pre-key bundle and ciphertext
 * envelope used by PRIVORA's existing Node client.
 */
class LibSignalProtocolEngine(
    private val store: PersistentSignalProtocolStore,
    private val keyValueStore: EncryptedKeyValueStore,
) : SignalProtocolEngine {

    override suspend fun createLocalPreKeyBundle(): List<String> = withContext(Dispatchers.IO) {
        keyValueStore.transaction {
            val identity = store.getIdentityKeyPair()
            val signedPreKeyPair = ECKeyPair.generate()
            val oneTimePreKeyPair = ECKeyPair.generate()
            val kyberKeyPair = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
            val timestamp = System.currentTimeMillis()

            val signedPreKeySignature = identity.privateKey.calculateSignature(signedPreKeyPair.publicKey.serialize())
            val kyberPreKeySignature = identity.privateKey.calculateSignature(kyberKeyPair.publicKey.serialize())

            store.storeSignedPreKey(
                SIGNED_PREKEY_ID,
                SignedPreKeyRecord(SIGNED_PREKEY_ID, timestamp, signedPreKeyPair, signedPreKeySignature),
            )
            store.storePreKey(ONE_TIME_PREKEY_ID, PreKeyRecord(ONE_TIME_PREKEY_ID, oneTimePreKeyPair))
            store.storeKyberPreKey(
                KYBER_PREKEY_ID,
                KyberPreKeyRecord(KYBER_PREKEY_ID, timestamp, kyberKeyPair, kyberPreKeySignature),
            )

            listOf(
                oneTimePreKeyPair.publicKey.serialize(),
                signedPreKeyPair.publicKey.serialize(),
                signedPreKeySignature,
                identity.publicKey.serialize(),
                kyberKeyPair.publicKey.serialize(),
                kyberPreKeySignature,
            ).map(com.privora.app.data.crypto.CryptoPrimitives::base64Encode)
        }
    }

    override suspend fun processRemotePreKeyBundle(
        localName: String,
        remoteName: String,
        bundle: List<String>,
    ) = withContext(Dispatchers.IO) {
        require(bundle.size == BUNDLE_FIELD_COUNT) { "Invitation contains an unsupported pre-key bundle." }
        keyValueStore.transaction {
            val decoded = bundle.map(com.privora.app.data.crypto.CryptoPrimitives::base64Decode)
            val localAddress = SignalProtocolAddress(localName, DEVICE_ID)
            val remoteAddress = SignalProtocolAddress(remoteName, DEVICE_ID)
            val preKeyBundle = PreKeyBundle(
                REGISTRATION_ID,
                DEVICE_ID,
                ONE_TIME_PREKEY_ID,
                ECPublicKey(decoded[0]),
                SIGNED_PREKEY_ID,
                ECPublicKey(decoded[1]),
                decoded[2],
                IdentityKey(decoded[3]),
                KYBER_PREKEY_ID,
                KEMPublicKey(decoded[4]),
                decoded[5],
            )
            SessionBuilder(
                store,
                store,
                store,
                store,
                remoteAddress,
                localAddress,
            ).process(preKeyBundle)
        }
    }

    override suspend fun encrypt(localName: String, remoteName: String, plaintext: ByteArray): ByteArray =
        withContext(Dispatchers.IO) {
            keyValueStore.transaction { encryptSync(localName, remoteName, plaintext) }
        }

    suspend fun encryptAndCommit(
        localName: String,
        remoteName: String,
        plaintext: ByteArray,
        commitOutbox: (ByteArray) -> Unit,
    ): ByteArray = withContext(Dispatchers.IO) {
        keyValueStore.transaction {
            val wireMessage = encryptSync(localName, remoteName, plaintext)
            commitOutbox(wireMessage)
            wireMessage
        }
    }

    override suspend fun decrypt(localName: String, remoteName: String, wireMessage: ByteArray): ByteArray =
        withContext(Dispatchers.IO) {
            keyValueStore.transaction { decryptSync(localName, remoteName, wireMessage) }
        }

    suspend fun decryptAndCommit(
        localName: String,
        remoteName: String,
        wireMessage: ByteArray,
        commitReceivedState: (ByteArray) -> Unit,
    ): ByteArray = withContext(Dispatchers.IO) {
        keyValueStore.transaction {
            val plaintext = decryptSync(localName, remoteName, wireMessage)
            commitReceivedState(plaintext)
            plaintext
        }
    }

    private fun encryptSync(localName: String, remoteName: String, plaintext: ByteArray): ByteArray {
        val localAddress = SignalProtocolAddress(localName, DEVICE_ID)
        val remoteAddress = SignalProtocolAddress(remoteName, DEVICE_ID)
        check(store.containsSession(remoteAddress)) { "Secure session is not established yet." }
        val ciphertext = SessionCipher(
            store,
            store,
            store,
            store,
            store,
            localAddress,
            remoteAddress,
        ).encrypt(plaintext)
        return byteArrayOf(ciphertext.type.toByte()) + ciphertext.serialize()
    }

    private fun decryptSync(localName: String, remoteName: String, wireMessage: ByteArray): ByteArray {
        require(wireMessage.size > 1) { "Encrypted message is empty or malformed." }
        val localAddress = SignalProtocolAddress(localName, DEVICE_ID)
        val remoteAddress = SignalProtocolAddress(remoteName, DEVICE_ID)
        val cipher = SessionCipher(
            store,
            store,
            store,
            store,
            store,
            localAddress,
            remoteAddress,
        )
        val type = wireMessage[0].toInt() and 0xff
        val body = wireMessage.copyOfRange(1, wireMessage.size)
        return when (type) {
            CiphertextMessage.PREKEY_TYPE -> cipher.decrypt(PreKeySignalMessage(body))
            CiphertextMessage.WHISPER_TYPE -> cipher.decrypt(SignalMessage(body))
            else -> throw IllegalArgumentException("Unsupported Signal ciphertext type: $type")
        }
    }

    override suspend fun safetyNumber(localName: String, remoteName: String): String = withContext(Dispatchers.IO) {
        val remoteAddress = SignalProtocolAddress(remoteName, DEVICE_ID)
        val remoteIdentity = store.getIdentity(remoteAddress)
            ?: throw IllegalStateException("The contact identity has not been received yet.")
        val localStableId = localName.toByteArray(StandardCharsets.UTF_8)
        val remoteStableId = remoteName.toByteArray(StandardCharsets.UTF_8)
        val fingerprint = NumericFingerprintGenerator(FINGERPRINT_ITERATIONS).createFor(
            FINGERPRINT_VERSION,
            localStableId,
            store.getIdentityKeyPair().publicKey,
            remoteStableId,
            remoteIdentity,
        )
        fingerprint.displayableFingerprint.displayText
    }

    companion object {
        private const val DEVICE_ID = 1
        private const val REGISTRATION_ID = 1
        private const val ONE_TIME_PREKEY_ID = 1
        private const val SIGNED_PREKEY_ID = 1
        private const val KYBER_PREKEY_ID = 1
        private const val BUNDLE_FIELD_COUNT = 6
        private const val FINGERPRINT_ITERATIONS = 5_200
        private const val FINGERPRINT_VERSION = 2
    }
}
