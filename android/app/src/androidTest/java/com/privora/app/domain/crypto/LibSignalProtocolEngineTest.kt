package com.privora.app.domain.crypto

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.privora.app.data.storage.EncryptedKeyValueStore
import com.privora.app.data.storage.PersistentSignalProtocolStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class LibSignalProtocolEngineTest {
    @Test
    fun twoIndependentDevicesCanEstablishPersistAndUseASignalSession() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val testRoot = File(appContext.cacheDir, "privora-signal-${UUID.randomUUID()}")
        val inviterContext = isolatedContext(appContext, File(testRoot, "inviter"))
        val joinerContext = isolatedContext(appContext, File(testRoot, "joiner"))

        val inviterValues = EncryptedKeyValueStore(inviterContext)
        val inviterStore = PersistentSignalProtocolStore(inviterValues)
        val inviter = LibSignalProtocolEngine(inviterStore, inviterValues)

        val joinerValues = EncryptedKeyValueStore(joinerContext)
        val joinerStore = PersistentSignalProtocolStore(joinerValues)
        val joiner = LibSignalProtocolEngine(joinerStore, joinerValues)

        val bundle = kotlinx.coroutines.runBlocking { inviter.createLocalPreKeyBundle() }
        assertEquals(6, bundle.size)
        kotlinx.coroutines.runBlocking { joiner.processRemotePreKeyBundle("joiner", "inviter", bundle) }

        val firstPlaintext = "PRIVORA initial reply".toByteArray()
        val firstWire = kotlinx.coroutines.runBlocking { joiner.encrypt("joiner", "inviter", firstPlaintext) }
        assertArrayEquals(firstPlaintext, kotlinx.coroutines.runBlocking { inviter.decrypt("inviter", "joiner", firstWire) })

        // Recreate both protocol stores to prove that serialized identity, pre-key, and
        // ratchet state survive process recreation instead of living only in memory.
        val restoredInviterValues = EncryptedKeyValueStore(inviterContext)
        val restoredInviter = LibSignalProtocolEngine(
            PersistentSignalProtocolStore(restoredInviterValues),
            restoredInviterValues,
        )
        val restoredJoinerValues = EncryptedKeyValueStore(joinerContext)
        val restoredJoiner = LibSignalProtocolEngine(
            PersistentSignalProtocolStore(restoredJoinerValues),
            restoredJoinerValues,
        )

        val secondPlaintext = "PRIVORA encrypted response".toByteArray()
        val secondWire = kotlinx.coroutines.runBlocking { restoredInviter.encrypt("inviter", "joiner", secondPlaintext) }
        assertArrayEquals(secondPlaintext, kotlinx.coroutines.runBlocking { restoredJoiner.decrypt("joiner", "inviter", secondWire) })

        val inviterSafetyNumber = kotlinx.coroutines.runBlocking { restoredInviter.safetyNumber("inviter", "joiner") }
        val joinerSafetyNumber = kotlinx.coroutines.runBlocking { restoredJoiner.safetyNumber("joiner", "inviter") }
        assertEquals(inviterSafetyNumber, joinerSafetyNumber)

        testRoot.deleteRecursively()
    }

    private fun isolatedContext(base: Context, directory: File): Context = object : ContextWrapper(base) {
        override fun getNoBackupFilesDir(): File = directory.apply { mkdirs() }
    }
}
