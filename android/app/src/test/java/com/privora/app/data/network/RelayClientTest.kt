package com.privora.app.data.network

import org.junit.Test

class RelayClientTest {
    @Test(expected = IllegalArgumentException::class)
    fun relayClientRejectsPathPrefixes() {
        RelayClient("https://relay.example.test/api")
    }

    @Test
    fun relayClientAcceptsHttpsOrigin() {
        RelayClient("https://relay.example.test/")
    }

    @Test(expected = IllegalArgumentException::class)
    fun relayClientRejectsPlainHttp() {
        RelayClient("http://relay.example.test")
    }
}
