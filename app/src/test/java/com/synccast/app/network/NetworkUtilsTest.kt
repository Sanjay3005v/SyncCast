package com.synccast.app.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NetworkUtilsTest {

    @Test
    fun parseHostAndPort_withIpOnly_usesDefaultPort() {
        assertEquals("192.168.1.42" to 8400, NetworkUtils.parseHostAndPort("192.168.1.42", 8400))
    }

    @Test
    fun parseHostAndPort_withIpAndPort_parsesBoth() {
        assertEquals("192.168.1.42" to 9001, NetworkUtils.parseHostAndPort(" 192.168.1.42:9001 ", 8400))
    }

    @Test
    fun parseHostAndPort_withInvalidPortOrEmpty_returnsNull() {
        assertNull(NetworkUtils.parseHostAndPort("", 8400))
        assertNull(NetworkUtils.parseHostAndPort("192.168.1.42:0", 8400))
        assertNull(NetworkUtils.parseHostAndPort("192.168.1.42:70000", 8400))
        assertNull(NetworkUtils.parseHostAndPort("192.168.1.42:abc", 8400))
        assertNull(NetworkUtils.parseHostAndPort("a:b:c", 8400))
    }
}
