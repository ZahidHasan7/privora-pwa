package com.privora.app.domain.crypto

/** Application boundary for the Signal protocol implementation. */
interface SignalProtocolEngine {
    suspend fun createLocalPreKeyBundle(): List<String>
    suspend fun processRemotePreKeyBundle(localName: String, remoteName: String, bundle: List<String>)
    suspend fun encrypt(localName: String, remoteName: String, plaintext: ByteArray): ByteArray
    suspend fun decrypt(localName: String, remoteName: String, wireMessage: ByteArray): ByteArray
    suspend fun safetyNumber(localName: String, remoteName: String): String
}
