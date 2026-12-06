package com.camsure.profiler.phase4

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyframeFeedbackProtocolTest {
    @Test
    fun roundTripEncodeDecode() {
        val bytes = KeyframeFeedbackProtocol.encode(
            ssrc = 0x1234ABCDL,
            sequence = 42L,
            reason = KeyframeFeedbackProtocol.REASON_DECODER_RESET
        )
        assertEquals(KeyframeFeedbackProtocol.SIZE, bytes.size)
        val decoded = KeyframeFeedbackProtocol.decode(bytes)
        assertNotNull(decoded)
        assertEquals(KeyframeFeedbackProtocol.REASON_DECODER_RESET, decoded!!.reason)
        assertEquals(0x1234ABCDL, decoded.ssrc)
        assertEquals(42L, decoded.sequence)
    }

    @Test
    fun rejectsMalformedMessages() {
        val valid = KeyframeFeedbackProtocol.encode(0x11223344L, 1L)
        assertNull(KeyframeFeedbackProtocol.decode(valid, 23))
        assertNull(KeyframeFeedbackProtocol.decode(ByteArray(25)))

        val badMagic = valid.copyOf().also { it[0] = 'X'.code.toByte() }
        assertNull(KeyframeFeedbackProtocol.decode(badMagic))

        val badVersion = valid.copyOf().also { it[4] = 2 }
        assertNull(KeyframeFeedbackProtocol.decode(badVersion))

        val badReason = valid.copyOf().also { it[5] = 3 }
        assertNull(KeyframeFeedbackProtocol.decode(badReason))

        val badReservedShort = valid.copyOf().also { it[6] = 1 }
        assertNull(KeyframeFeedbackProtocol.decode(badReservedShort))

        val badReservedTail = valid.copyOf().also { it[23] = 1 }
        assertNull(KeyframeFeedbackProtocol.decode(badReservedTail))

        val zeroSequence = valid.copyOf().also { it[15] = 0 }
        assertNull(KeyframeFeedbackProtocol.decode(zeroSequence))
    }

    @Test
    fun limiterEnforcesCooldown() {
        val limiter = KeyframeRequestLimiter(minIntervalNs = 250_000_000L)
        assertTrue(limiter.allow(1_000_000_000L))
        assertFalse(limiter.allow(1_100_000_000L))
        assertFalse(limiter.allow(1_249_999_999L))
        assertTrue(limiter.allow(1_250_000_000L))
    }
}
