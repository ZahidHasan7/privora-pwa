package com.privora.app.data.storage

import android.content.Context
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.nio.charset.StandardCharsets
import java.util.Base64

/**
 * Small transactional key/value database stored as one AES-GCM encrypted AtomicFile.
 * Signal ratchet state and the application outbox share this database so callers can
 * commit both changes together before sending a packet to the relay.
 */
class EncryptedKeyValueStore(context: Context) {
    private val encryptedStateStore = EncryptedStateStore(context)
    private val lock = Any()
    private var values: MutableMap<String, String> = loadValues()
    private var transactionDepth = 0
    private var transactionSnapshot: MutableMap<String, String>? = null
    private var transactionDirty = false

    fun <T> transaction(block: () -> T): T = synchronized(lock) {
        val outermost = transactionDepth == 0
        if (outermost) {
            transactionSnapshot = values.toMutableMap()
            transactionDirty = false
        }
        transactionDepth += 1

        val result = try {
            block()
        } catch (error: Throwable) {
            transactionDepth -= 1
            if (outermost) {
                values = transactionSnapshot ?: values
                transactionSnapshot = null
                transactionDirty = false
            }
            throw error
        }

        transactionDepth -= 1
        if (outermost) {
            try {
                if (transactionDirty) persistValues()
            } catch (error: Throwable) {
                values = transactionSnapshot ?: values
                transactionSnapshot = null
                transactionDirty = false
                throw error
            }
            transactionSnapshot = null
            transactionDirty = false
        }
        result
    }

    fun getBytes(key: String): ByteArray? = synchronized(lock) {
        values[key]?.let(Base64.getDecoder()::decode)
    }

    fun putBytes(key: String, value: ByteArray) = synchronized(lock) {
        values[key] = Base64.getEncoder().encodeToString(value)
        markDirty()
    }

    fun getString(key: String): String? = synchronized(lock) {
        values[key]?.let { String(Base64.getDecoder().decode(it), StandardCharsets.UTF_8) }
    }

    fun putString(key: String, value: String) = putBytes(key, value.toByteArray(StandardCharsets.UTF_8))

    fun contains(key: String): Boolean = synchronized(lock) { values.containsKey(key) }

    fun remove(key: String) = synchronized(lock) {
        if (values.remove(key) != null) markDirty()
    }

    fun keysWithPrefix(prefix: String): List<String> = synchronized(lock) {
        values.keys.filter { it.startsWith(prefix) }.sorted()
    }

    fun clearApplicationValues() = synchronized(lock) {
        val keys = values.keys.filterNot { it.startsWith(SIGNAL_KEY_PREFIX) }.toList()
        keys.forEach(values::remove)
        if (keys.isNotEmpty()) markDirty()
    }

    private fun markDirty() {
        transactionDirty = true
        if (transactionDepth == 0) {
            persistValues()
            transactionDirty = false
        }
    }

    private fun loadValues(): MutableMap<String, String> {
        val raw = encryptedStateStore.read() ?: return mutableMapOf()
        val json = JsonParser.parseString(String(raw, StandardCharsets.UTF_8)).asJsonObject
        return json.entrySet().associate { (key, value) -> key to value.asString }.toMutableMap()
    }

    private fun persistValues() {
        val json = JsonObject()
        values.forEach { (key, value) -> json.addProperty(key, value) }
        encryptedStateStore.write(json.toString().toByteArray(StandardCharsets.UTF_8))
    }

    companion object {
        private const val SIGNAL_KEY_PREFIX = "signal."
    }
}
