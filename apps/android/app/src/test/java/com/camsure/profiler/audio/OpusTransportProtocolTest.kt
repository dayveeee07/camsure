package com.camsure.profiler.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpusTransportProtocolTest {
    @Test
    fun roundTripsMonoAndStereoWithRedundantFec() {
        val primary = byteArrayOf(0x10, 0x20, 0x30, 0x40)
        val redundant = byteArrayOf(0x01, 0x02, 0x03)
        val wire = CsaoPacketProtocol.encode(
            videoSsrc = 0xABCD1234L,
            sequence = 12,
            ptsUs = 2_020_000L,
            channels = 2,
            muted = false,
            primaryPayload = primary,
            redundantPayload = redundant,
            redundantPtsUs = 2_000_000L
        )
        assertEquals(CsaoPacketProtocol.HEADER_BYTES + 7, wire.size)
        val decoded = CsaoPacketProtocol.decode(wire)
        assertNotNull(decoded)
        assertEquals(0xABCD1234L, decoded!!.videoSsrc)
        assertEquals(12, decoded.sequence)
        assertEquals(2_020_000L, decoded.ptsUs)
        assertEquals(2, decoded.channels)
        assertFalse(decoded.muted)
        assertArrayEquals(primary, decoded.primaryPayload)
        assertArrayEquals(redundant, decoded.redundantPayload)
        assertEquals(2_000_000L, decoded.redundantPtsUs)
    }

    @Test
    fun muteClearsRedundancyImmediately() {
        val state = OpusRedundancyState()
        val first = state.next(byteArrayOf(1, 2, 3), 1_000_000L, muted = false)
        assertNull(first.first)

        val mutedStep = state.next(byteArrayOf(4, 5, 6), 1_020_000L, muted = true)
        assertNull(mutedStep.first)
        assertEquals(0L, mutedStep.second)

        val afterUnmute = state.next(byteArrayOf(7, 8, 9), 1_040_000L, muted = false)
        assertNull(afterUnmute.first)

        val mutedWire = CsaoPacketProtocol.encode(
            videoSsrc = 1L,
            sequence = 2,
            ptsUs = 1_020_000L,
            channels = 1,
            muted = true,
            primaryPayload = byteArrayOf(9, 9, 9),
            redundantPayload = byteArrayOf(8, 8, 8),
            redundantPtsUs = 1_000_000L
        )
        assertEquals(CsaoPacketProtocol.HEADER_BYTES, mutedWire.size)
        val decoded = CsaoPacketProtocol.decode(mutedWire)!!
        assertTrue(decoded.muted)
        assertEquals(0, decoded.primaryPayload.size)
        assertNull(decoded.redundantPayload)
    }

    @Test
    fun codecPolicyHonorsApiTransportAndPeerSupport() {
        assertFalse(shouldUseOpus(28, false, AudioCodecPreference.OPUS, true, true))
        assertFalse(shouldUseOpus(33, true, AudioCodecPreference.OPUS, true, true))
        assertFalse(shouldUseOpus(33, false, AudioCodecPreference.PCM, true, true))
        assertFalse(shouldUseOpus(33, false, AudioCodecPreference.AUTO, false, false))
        assertTrue(shouldUseOpus(33, false, AudioCodecPreference.AUTO, true, false))
        assertTrue(shouldUseOpus(33, false, AudioCodecPreference.AUTO, false, true))
    }
}
