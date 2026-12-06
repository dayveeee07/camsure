package com.camsure.profiler.phase4

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class NackFeedbackProtocolTest {
    @Test
    fun roundTripsTelemetryGreetingWithZeroMissing() {
        val encoded = NackFeedbackProtocol.encode(
            ssrc = 0x11223344L,
            feedbackSeq = 7L,
            missingSequences = intArrayOf(),
            lossPermille = 12,
            jitterUs = 4500L
        )
        assertEquals(NackFeedbackProtocol.SIZE, encoded.size)
        val decoded = NackFeedbackProtocol.decode(encoded)
        assertNotNull(decoded)
        assertEquals(0x11223344L, decoded!!.ssrc)
        assertEquals(7L, decoded.feedbackSeq)
        assertEquals(12, decoded.lossPermille)
        assertEquals(4500L, decoded.jitterUs)
        assertEquals(0, decoded.missingSequences.size)
    }

    @Test
    fun roundTripsSelectiveNackWithWraparound() {
        val missing = intArrayOf(65534, 65535, 0, 2, 14)
        val encoded = NackFeedbackProtocol.encode(
            ssrc = 0xCAFEBABEL,
            feedbackSeq = 42L,
            missingSequences = missing,
            lossPermille = 35,
            jitterUs = 8200L
        )
        val decoded = NackFeedbackProtocol.decode(encoded)
        assertNotNull(decoded)
        assertArrayEquals(missing, decoded!!.missingSequences)
        assertEquals(35, decoded.lossPermille)
        assertEquals(8200L, decoded.jitterUs)
    }

    @Test
    fun rejectsMalformedNackMessages() {
        val valid = NackFeedbackProtocol.encode(0x1234L, 1L, intArrayOf(10, 12), 5, 100L)
        assertNull(NackFeedbackProtocol.decode(valid.copyOf(23)))
        assertNull(NackFeedbackProtocol.decode(valid.copyOf().apply { this[4] = 2 }))
        assertNull(NackFeedbackProtocol.decode(valid.copyOf().apply { this[5] = 3 })) // popcount mismatch
        assertNull(NackFeedbackProtocol.decode(valid.copyOf().apply { this[6] = 0x04; this[7] = 0x00 })) // 1024 > 1000
        assertNull(NackFeedbackProtocol.decode(valid.copyOf().apply { this[12] = 0; this[13] = 0; this[14] = 0; this[15] = 0 }))
    }

    @Test
    fun retransmissionBufferEnforcesCooldownAndExpiry() {
        val buffer = RtpRetransmissionBuffer(capacity = 8, minRetransmitIntervalNs = 8_000_000L, maxPacketAgeNs = 150_000_000L)
        val pkt = ByteArray(100) { (it + 1).toByte() }
        val out = ByteArray(RtpH264Sender.MAX_RTP_PACKET_BYTES)
        buffer.recordSent(pkt, pkt.size, sequence = 10, nowNs = 1_000_000_000L)
        // Too soon (< 8 ms cooldown)
        assertEquals(0, buffer.copyForRetransmit(10, 1_004_000_000L, out))
        // After 8 ms cooldown
        assertEquals(100, buffer.copyForRetransmit(10, 1_009_000_000L, out))
        assertArrayEquals(pkt, out.copyOf(100))
        // Cooldown enforced again
        assertEquals(0, buffer.copyForRetransmit(10, 1_012_000_000L, out))
        // After expiry (> 150 ms)
        assertEquals(0, buffer.copyForRetransmit(10, 1_200_000_000L, out))
    }
}
