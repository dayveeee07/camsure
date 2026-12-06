package com.camsure.profiler.phase4

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.util.UUID

class WirelessSlotProtocolTest {
    private val id = "0123456789abcdef0123456789abcdef"
    private fun request() = WirelessSlotProtocol.request(2, id, ByteArray(16) { 7 }, UUID(1, 2), 0x12345678)
    @Test fun sharedWireLayoutAndReplies() {
        val request = request()
        assertEquals(96, request.size)
        assertEquals("CSWS", request.copyOfRange(0, 4).toString(Charsets.US_ASCII))
        assertEquals(id, request.copyOfRange(24, 56).toString(Charsets.US_ASCII))
        assertEquals(1L, ByteBuffer.wrap(request, 72, 8).long)
        assertEquals(0x12345678, ByteBuffer.wrap(request, 88, 4).int)
        val reply = request.copyOf().apply { this[5] = 0x82.toByte(); this[6] = 1 }
        assertEquals(1, WirelessSlotProtocol.responseStatus(reply, 96, request))
        reply[6] = 2
        assertEquals(2, WirelessSlotProtocol.responseStatus(reply, 96, request))
    }
    @Test fun staleWrongSlotAndMalformedRepliesAreRejected() {
        val request = request()
        val good = request.copyOf().apply { this[5] = 0x82.toByte(); this[6] = 1 }
        for (offset in listOf(0, 4, 5, 7, 8, 24, 56, 72, 88, 95)) {
            val bad = good.copyOf(); bad[offset] = (bad[offset].toInt() xor 1).toByte()
            assertNull("offset $offset", WirelessSlotProtocol.responseStatus(bad, 96, request))
        }
        assertNull(WirelessSlotProtocol.responseStatus(good, 95, request))
        assertNull(WirelessSlotProtocol.responseStatus(good, 97, request))
        assertNull(WirelessSlotProtocol.responseStatus(good, 96, request()))
    }
}
