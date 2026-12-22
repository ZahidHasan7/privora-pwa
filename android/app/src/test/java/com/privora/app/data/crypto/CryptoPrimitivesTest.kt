package com.privora.app.data.crypto

import org.junit.Assert.assertEquals
import org.junit.Test

class CryptoPrimitivesTest {
    @Test
    fun inviteKeyDerivationsMatchTheNodeClientRfc5869Output() {
        val inputKeyMaterial = ByteArray(32) { it.toByte() }

        assertEquals(
            "jRZiys53YECljRS7O0w0maz3UlCp0Tj8zKbYnTbX6-k",
            CryptoPrimitives.base64UrlEncode(
                CryptoPrimitives.hkdfSha256(inputKeyMaterial, "privora-invite-enc"),
            ),
        )
        assertEquals(
            "pw8WEy6eKTu6SHfHKAtsaw9U9ZVRaz7rM7w-1kxPOQM",
            CryptoPrimitives.base64UrlEncode(
                CryptoPrimitives.hkdfSha256(inputKeyMaterial, "privora-invite-bind"),
            ),
        )
    }
}
