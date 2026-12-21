package com.prism.music.connect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.InetAddress

/** #641 (1.8.9): cast URLs never send link-local IPv6 (`fe80::`), falling back to Wi-Fi IPv4 while keeping global IPv6. */
class CastAddressTest {
    @Test fun linkLocalIpv6FallsBackToWifiIpv4() {
        val fe80 = InetAddress.getByName("fe80::1234:5678:9abc:def0")
        assertEquals("192.168.1.42", RendererControl.castHostAddress(fe80) { "192.168.1.42" })
    }

    @Test fun globalIpv6IsKeptBracketed() {
        val global = InetAddress.getByName("2001:db8::1")
        val result = RendererControl.castHostAddress(global) { "192.168.1.42" }
        assertEquals("[${global.hostAddress}]", result)
    }

    @Test fun ipv4IsKeptDirectly() {
        val ipv4 = InetAddress.getByName("192.168.1.10")
        assertEquals("192.168.1.10", RendererControl.castHostAddress(ipv4) { "192.168.1.99" })
    }

    @Test fun anyLocalOrNullFallsBackToWifiIpv4() {
        val any = InetAddress.getByName("0.0.0.0")
        assertEquals("192.168.1.42", RendererControl.castHostAddress(any) { "192.168.1.42" })
        assertEquals("192.168.1.42", RendererControl.castHostAddress(null) { "192.168.1.42" })
        assertNull(RendererControl.castHostAddress(null) { null })
    }

    @Test fun speakerAddressPrefersIpv4ThenGlobalIpv6() {
        val fe80 = InetAddress.getByName("fe80::1")
        val global = InetAddress.getByName("2001:db8::5")
        val ipv4 = InetAddress.getByName("192.168.1.20")
        assertEquals("192.168.1.20", Cast.pickSpeakerAddress(listOf(fe80, global, ipv4)))
        assertEquals(global.hostAddress, Cast.pickSpeakerAddress(listOf(fe80, global)))
        assertEquals(fe80.hostAddress, Cast.pickSpeakerAddress(listOf(fe80)))
        assertNull(Cast.pickSpeakerAddress(emptyList()))
    }
}
