package com.privora.app.data.storage

import com.privora.app.data.crypto.CryptoPrimitives
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.NoSessionException
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.state.IdentityKeyStore
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.KyberPreKeyStore
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyStore
import org.signal.libsignal.protocol.state.SessionRecord
import org.signal.libsignal.protocol.state.SessionStore
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import org.signal.libsignal.protocol.state.SignedPreKeyStore
import org.signal.libsignal.protocol.InvalidKeyIdException
import org.signal.libsignal.protocol.ecc.ECPublicKey
import java.nio.ByteBuffer

/** Persistent Signal stores. All serialized records are protected by the same device-bound AES-GCM file. */
class PersistentSignalProtocolStore(
    private val keyValueStore: EncryptedKeyValueStore,
) : IdentityKeyStore, SessionStore, PreKeyStore, SignedPreKeyStore, KyberPreKeyStore {

    private val localIdentityKeyPair: IdentityKeyPair by lazy {
        val existing = keyValueStore.getBytes(KEY_LOCAL_IDENTITY)
        if (existing != null) {
            IdentityKeyPair(existing)
        } else {
            IdentityKeyPair.generate().also { generated ->
                keyValueStore.putBytes(KEY_LOCAL_IDENTITY, generated.serialize())
            }
        }
    }

    private val registrationId: Int by lazy {
        // The current PRIVORA relay/Node peer protocol uses registration ID 1.
        // Keep the same value on both bindings for wire compatibility.
        keyValueStore.getBytes(KEY_REGISTRATION_ID)?.let { ByteBuffer.wrap(it).int } ?: 1.also { fixed ->
            keyValueStore.putBytes(KEY_REGISTRATION_ID, ByteBuffer.allocate(Int.SIZE_BYTES).putInt(fixed).array())
        }
    }

    override fun getIdentityKeyPair(): IdentityKeyPair = localIdentityKeyPair

    override fun getLocalRegistrationId(): Int = registrationId

    override fun saveIdentity(
        address: SignalProtocolAddress,
        identityKey: IdentityKey,
    ): IdentityKeyStore.IdentityChange {
        val key = identityKeyStorageKey(address)
        val oldIdentity = keyValueStore.getBytes(key)
        val newIdentity = identityKey.serialize()
        val changed = oldIdentity != null && !oldIdentity.contentEquals(newIdentity)
        if (changed) {
            throw SecurityException("The contact identity changed. Re-pair and verify the safety number out of band.")
        }
        keyValueStore.putBytes(key, newIdentity)
        return if (oldIdentity == null) {
            IdentityKeyStore.IdentityChange.NEW_OR_UNCHANGED
        } else {
            IdentityKeyStore.IdentityChange.NEW_OR_UNCHANGED
        }
    }

    override fun isTrustedIdentity(
        address: SignalProtocolAddress,
        identityKey: IdentityKey,
        direction: IdentityKeyStore.Direction,
    ): Boolean {
        val existing = keyValueStore.getBytes(identityKeyStorageKey(address)) ?: return true
        return existing.contentEquals(identityKey.serialize())
    }

    override fun recordReceivedIdentity(address: SignalProtocolAddress, identityKey: IdentityKey) {
        // LibSignal 0.108+ calls this when a message is accepted on an archived session.
        // Keep the same trust-on-first-use policy as saveIdentity; never silently rotate a peer key.
        saveIdentity(address, identityKey)
    }

    override fun getIdentity(address: SignalProtocolAddress): IdentityKey? {
        val serialized = keyValueStore.getBytes(identityKeyStorageKey(address)) ?: return null
        return IdentityKey(serialized)
    }

    override fun loadSession(address: SignalProtocolAddress): SessionRecord {
        val serialized = keyValueStore.getBytes(sessionStorageKey(address)) ?: return SessionRecord()
        return SessionRecord(serialized)
    }

    override fun loadExistingSessions(addresses: List<SignalProtocolAddress>): List<SessionRecord> =
        addresses.map { address ->
            val serialized = keyValueStore.getBytes(sessionStorageKey(address))
                ?: throw NoSessionException(address, "No stored session for ${address.name} (${address.deviceId}).")
            SessionRecord(serialized)
        }

    override fun getSubDeviceSessions(name: String): List<Int> = keyValueStore.keysWithPrefix(sessionNamePrefix(name))
        .mapNotNull { it.substringAfterLast('.').toIntOrNull() }

    override fun storeSession(address: SignalProtocolAddress, record: SessionRecord) {
        keyValueStore.putBytes(sessionStorageKey(address), record.serialize())
    }

    override fun containsSession(address: SignalProtocolAddress): Boolean =
        keyValueStore.contains(sessionStorageKey(address))

    override fun deleteSession(address: SignalProtocolAddress) {
        keyValueStore.remove(sessionStorageKey(address))
    }

    override fun deleteAllSessions(name: String) {
        keyValueStore.keysWithPrefix(sessionNamePrefix(name)).forEach(keyValueStore::remove)
    }

    override fun loadPreKey(preKeyId: Int): PreKeyRecord =
        keyValueStore.getBytes(preKeyStorageKey(preKeyId))?.let(::PreKeyRecord)
            ?: throw InvalidKeyIdException("No such one-time pre-key: $preKeyId")

    override fun storePreKey(preKeyId: Int, record: PreKeyRecord) {
        keyValueStore.putBytes(preKeyStorageKey(preKeyId), record.serialize())
    }

    override fun containsPreKey(preKeyId: Int): Boolean = keyValueStore.contains(preKeyStorageKey(preKeyId))

    override fun removePreKey(preKeyId: Int) {
        keyValueStore.remove(preKeyStorageKey(preKeyId))
    }

    override fun loadSignedPreKey(signedPreKeyId: Int): SignedPreKeyRecord =
        keyValueStore.getBytes(signedPreKeyStorageKey(signedPreKeyId))?.let(::SignedPreKeyRecord)
            ?: throw InvalidKeyIdException("No such signed pre-key: $signedPreKeyId")

    override fun loadSignedPreKeys(): List<SignedPreKeyRecord> =
        keyValueStore.keysWithPrefix(KEY_SIGNED_PREKEY_PREFIX).mapNotNull { key ->
            keyValueStore.getBytes(key)?.let(::SignedPreKeyRecord)
        }

    override fun storeSignedPreKey(signedPreKeyId: Int, record: SignedPreKeyRecord) {
        keyValueStore.putBytes(signedPreKeyStorageKey(signedPreKeyId), record.serialize())
    }

    override fun containsSignedPreKey(signedPreKeyId: Int): Boolean =
        keyValueStore.contains(signedPreKeyStorageKey(signedPreKeyId))

    override fun removeSignedPreKey(signedPreKeyId: Int) {
        keyValueStore.remove(signedPreKeyStorageKey(signedPreKeyId))
    }

    override fun loadKyberPreKey(kyberPreKeyId: Int): KyberPreKeyRecord =
        keyValueStore.getBytes(kyberStorageKey(kyberPreKeyId))?.let(::KyberPreKeyRecord)
            ?: throw InvalidKeyIdException("No such Kyber pre-key: $kyberPreKeyId")

    override fun loadKyberPreKeys(): List<KyberPreKeyRecord> =
        keyValueStore.keysWithPrefix(KEY_KYBER_PREKEY_PREFIX).mapNotNull { key ->
            keyValueStore.getBytes(key)?.let(::KyberPreKeyRecord)
        }

    override fun storeKyberPreKey(kyberPreKeyId: Int, record: KyberPreKeyRecord) {
        keyValueStore.putBytes(kyberStorageKey(kyberPreKeyId), record.serialize())
    }

    override fun containsKyberPreKey(kyberPreKeyId: Int): Boolean =
        keyValueStore.contains(kyberStorageKey(kyberPreKeyId))

    override fun markKyberPreKeyUsed(kyberPreKeyId: Int, signedPreKeyId: Int, baseKey: ECPublicKey) {
        // PRIVORA publishes one-time Kyber pre-keys (not a last-resort key), matching
        // chat/device.mjs. Remove the private key after the first successful use so a
        // replay cannot establish another session from the same published key.
        check(containsKyberPreKey(kyberPreKeyId)) {
            "The one-time Kyber pre-key was already consumed."
        }
        keyValueStore.remove(kyberStorageKey(kyberPreKeyId))
    }


    fun forgetPeer(peerName: String) {
        val identityKey = "signal.identity.${safeName(peerName)}.1"
        keyValueStore.transaction {
            keyValueStore.remove(identityKey)
            keyValueStore.remove("${sessionNamePrefix(peerName)}1")
        }
    }

    private fun identityKeyStorageKey(address: SignalProtocolAddress): String =
        "signal.identity.${safeName(address.name)}.${address.deviceId}"

    private fun sessionStorageKey(address: SignalProtocolAddress): String =
        "${sessionNamePrefix(address.name)}${address.deviceId}"

    private fun sessionNamePrefix(name: String): String = "signal.session.${safeName(name)}."

    private fun safeName(value: String): String = CryptoPrimitives.base64UrlEncode(value.toByteArray())

    private fun preKeyStorageKey(id: Int): String = "$KEY_PREKEY_PREFIX$id"

    private fun signedPreKeyStorageKey(id: Int): String = "$KEY_SIGNED_PREKEY_PREFIX$id"

    private fun kyberStorageKey(id: Int): String = "$KEY_KYBER_PREKEY_PREFIX$id"

    private companion object {
        const val KEY_LOCAL_IDENTITY = "signal.local.identity"
        const val KEY_REGISTRATION_ID = "signal.local.registration"
        const val KEY_PREKEY_PREFIX = "signal.prekey."
        const val KEY_SIGNED_PREKEY_PREFIX = "signal.signed-prekey."
        const val KEY_KYBER_PREKEY_PREFIX = "signal.kyber-prekey."
    }
}
