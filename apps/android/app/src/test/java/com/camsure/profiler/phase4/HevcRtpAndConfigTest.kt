package com.camsure.profiler.phase4

import com.camsure.profiler.phase3.VideoCodecId
import com.camsure.profiler.phase3.VideoCodecPreference
import com.camsure.profiler.phase3.VideoDynamicRange
import com.camsure.profiler.phase3.resolveBitrateBps
import com.camsure.profiler.phase3.resolveEffectiveCodecAndRange
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HevcRtpAndConfigTest {

    private fun hevcHeader(type: Int, layerId: Int = 0, tid: Int = 1): ByteArray {
        val b0 = ((type and 0x3f) shl 1) or ((layerId ushr 5) and 0x01)
        val b1 = ((layerId and 0x1f) shl 3) or (tid and 0x07)
        return byteArrayOf(b0.toByte(), b1.toByte())
    }

    @Test
    fun `parses HEVC Annex-B parameter sets and IRAP NAL units`() {
        val vps = hevcHeader(32) + byteArrayOf(0x01, 0x02)
        val sps = hevcHeader(33) + byteArrayOf(0x03, 0x04)
        val pps = hevcHeader(34) + byteArrayOf(0x05, 0x06)
        val idr = hevcHeader(19) + byteArrayOf(0x11, 0x22, 0x33)
        val slice = hevcHeader(1) + byteArrayOf(0x44, 0x55)

        val sc4 = byteArrayOf(0, 0, 0, 1)
        val sc3 = byteArrayOf(0, 0, 1)
        val keyAu = sc4 + vps + sc3 + sps + sc4 + pps + sc4 + idr
        val keyRanges = HevcNalUnits.ranges(keyAu, keyAu.size)
        assertEquals(listOf(32, 33, 34, 19), keyRanges.map { it.nalType })
        assertTrue(HevcNalUnits.containsType(keyRanges, HevcNalUnits.NAL_VPS))
        assertTrue(HevcNalUnits.containsType(keyRanges, HevcNalUnits.NAL_SPS))
        assertTrue(HevcNalUnits.containsType(keyRanges, HevcNalUnits.NAL_PPS))
        assertTrue(HevcNalUnits.containsIrap(keyRanges))

        val pAu = sc4 + slice
        val pRanges = HevcNalUnits.ranges(pAu, pAu.size)
        assertEquals(listOf(1), pRanges.map { it.nalType })
        assertFalse(HevcNalUnits.containsIrap(pRanges))

        // Reject forbidden_zero_bit = 1
        val badNal = byteArrayOf((0x80 or (19 shl 1)).toByte(), 0x01, 0x11)
        assertTrue(HevcNalUnits.ranges(badNal, badNal.size).isEmpty())
    }

    @Test
    fun `CodecConfiguration completeness enforces VPS+SPS+PPS for HEVC and SPS+PPS for H264`() {
        val h264 = CodecConfiguration(1, listOf(byteArrayOf(0x67), byteArrayOf(0x68)), spsCount = 1, ppsCount = 1, codec = VideoCodecId.H264)
        assertTrue(h264.isComplete)

        val hevcMissingVps = CodecConfiguration(1, listOf(hevcHeader(33), hevcHeader(34)), spsCount = 1, ppsCount = 1, vpsCount = 0, codec = VideoCodecId.HEVC)
        assertFalse(hevcMissingVps.isComplete)

        val hevcComplete = CodecConfiguration(1, listOf(hevcHeader(32), hevcHeader(33), hevcHeader(34)), spsCount = 1, ppsCount = 1, vpsCount = 1, codec = VideoCodecId.HEVC)
        assertTrue(hevcComplete.isComplete)
    }

    @Test
    fun `RFC 7798 single NAL and FU fragmentation reconstructs exact original NAL`() {
        val singleNal = hevcHeader(19, layerId = 3, tid = 2) + ByteArray(20) { (it + 1).toByte() }
        val singleChunks = mutableListOf<Pair<ByteArray, Boolean>>()
        HevcRtpPacketizer.packetizeNal(singleNal, payloadCapacity = 100, finalNal = true) { bytes, off, len, marker, _ ->
            singleChunks += bytes.copyOfRange(off, off + len) to marker
        }
        assertEquals(1, singleChunks.size)
        assertTrue(singleChunks[0].second)
        assertArrayEquals(singleNal, singleChunks[0].first)

        val payload = ByteArray(100) { (it * 3 + 7).toByte() }
        val largeNal = hevcHeader(19, layerId = 5, tid = 4) + payload
        val fragments = mutableListOf<Pair<ByteArray, Boolean>>()
        HevcRtpPacketizer.packetizeNal(largeNal, payloadCapacity = 30, finalNal = true) { bytes, off, len, marker, _ ->
            fragments += bytes.copyOfRange(off, off + len) to marker
        }
        assertTrue(fragments.size >= 4)

        val reassembled = ArrayList<Byte>()
        fragments.forEachIndexed { idx, (pkt, marker) ->
            val b0 = pkt[0].toInt() and 0xff
            val b1 = pkt[1].toInt() and 0xff
            val fu = pkt[2].toInt() and 0xff
            assertEquals(49, (b0 ushr 1) and 0x3f)
            assertEquals(0, b0 and 0x80)
            assertEquals(idx == 0, (fu and 0x80) != 0)
            assertEquals(idx == fragments.lastIndex, (fu and 0x40) != 0)
            assertEquals(idx == fragments.lastIndex, marker)
            assertEquals(19, fu and 0x3f)
            if (idx == 0) {
                val origB0 = ((b0 and 0x81) or ((fu and 0x3f) shl 1)).toByte()
                val origB1 = b1.toByte()
                reassembled.add(origB0)
                reassembled.add(origB1)
            }
            for (i in 3 until pkt.size) reassembled.add(pkt[i])
        }
        assertArrayEquals(largeNal, reassembled.toByteArray())
        assertEquals(97, VideoCodecId.HEVC.rtpPayloadType)
    }

    @Test
    fun `resolves codec and dynamic range across preferences and capabilities`() {
        assertEquals(
            VideoCodecId.H264 to VideoDynamicRange.SDR,
            resolveEffectiveCodecAndRange(VideoCodecPreference.AUTO, 1920, 1080, false, true, true, true)
        )
        assertEquals(
            VideoCodecId.HEVC to VideoDynamicRange.SDR,
            resolveEffectiveCodecAndRange(VideoCodecPreference.AUTO, 3840, 2160, false, true, false, true)
        )
        assertEquals(
            VideoCodecId.H264 to VideoDynamicRange.SDR,
            resolveEffectiveCodecAndRange(VideoCodecPreference.AUTO, 3840, 2160, false, true, true, false)
        )
        assertEquals(
            VideoCodecId.HEVC to VideoDynamicRange.HLG10,
            resolveEffectiveCodecAndRange(VideoCodecPreference.AUTO, 1920, 1080, true, true, true, true)
        )
        assertEquals(
            VideoCodecId.H264 to VideoDynamicRange.SDR,
            resolveEffectiveCodecAndRange(VideoCodecPreference.AUTO, 1920, 1080, true, true, false, true)
        )
        assertEquals(
            VideoCodecId.HEVC to VideoDynamicRange.SDR,
            resolveEffectiveCodecAndRange(VideoCodecPreference.HEVC, 1920, 1080, false, true, false, true)
        )
    }

    @Test
    fun `auto bitrate scaling preserves 1080p H264 baseline and scales 4K and HEVC`() {
        assertEquals(8_000_000, resolveBitrateBps(0, 1920, 1080, 1_000_000, 100_000_000, VideoCodecId.H264))
        assertEquals(5_600_000, resolveBitrateBps(0, 1920, 1080, 1_000_000, 100_000_000, VideoCodecId.HEVC))
        assertEquals(32_000_000, resolveBitrateBps(0, 3840, 2160, 1_000_000, 100_000_000, VideoCodecId.H264))
        assertEquals(22_400_000, resolveBitrateBps(0, 3840, 2160, 1_000_000, 100_000_000, VideoCodecId.HEVC))
    }

    @Test
    fun `ethernet always outranks wifi and VPN is excluded`() {
        val ethRank = rankLanTransport(isEthernet = true, isWifi = false, isVpn = false)
        val wifiRank = rankLanTransport(isEthernet = false, isWifi = true, isVpn = false)
        val vpnRank = rankLanTransport(isEthernet = true, isWifi = false, isVpn = true)
        assertTrue(ethRank < wifiRank)
        assertTrue(wifiRank < vpnRank)
        assertEquals(Int.MAX_VALUE, vpnRank)
    }
}
