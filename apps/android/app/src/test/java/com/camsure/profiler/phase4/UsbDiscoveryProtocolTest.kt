package com.camsure.profiler.phase4

import java.net.InetAddress
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class UsbDiscoveryProtocolTest {
    private val nonce = "a".repeat(32)
    private val peer = InetAddress.getByName("192.0.2.2")
    private fun response(port: Int = 5004, token: String = nonce, name: String = "Studio · Camera 5004") =
        "CSUSB1!|$token|$port|${Base64.getEncoder().encodeToString(name.toByteArray(Charsets.UTF_8))}".toByteArray()
    @Test fun preservesDiscoveredNameAndNonDefaultMediaPort() {
        assertEquals("Studio · Camera 5004" to 5012, UsbDiscoveryProtocol.parse(response(5012), nonce, peer))
    }
    @Test fun rejectsStaleMalformedAndUnsafeEndpoints() {
        assertNull(UsbDiscoveryProtocol.parse(response(token = "b".repeat(32)), nonce, peer))
        for (port in listOf(0, 5003, 65536)) assertNull(UsbDiscoveryProtocol.parse(response(port), nonce, peer))
        assertNull(UsbDiscoveryProtocol.parse(response(), nonce, InetAddress.getByName("127.0.0.1")))
        assertNull(UsbDiscoveryProtocol.parse(response(), nonce, InetAddress.getByName("224.0.0.1")))
        assertNull(UsbDiscoveryProtocol.parse("CSUSB1!|$nonce|5004|%%%".toByteArray(), nonce, peer))
        assertNull(UsbDiscoveryProtocol.parse(response(name = ""), nonce, peer))
        assertNull(UsbDiscoveryProtocol.parse(response() + "|extra".toByteArray(), nonce, peer))
        assertNull(UsbDiscoveryProtocol.parse(response(name = "x".repeat(600)), nonce, peer))
    }
    @Test fun rejectsAmbiguousOrOffSubnetRouteCandidates() {
        val link = UsbNetworkLink("fixture", InetAddress.getByName("192.0.2.1"), 24, 1)
        assertTrue(link.acceptsPeer(peer))
        assertFalse(link.acceptsPeer(InetAddress.getByName("198.51.100.2")))
        assertFalse(link.acceptsPeer(link.address))
        assertFalse(link.acceptsPeer(InetAddress.getByName("192.0.2.255")))
    }
}
