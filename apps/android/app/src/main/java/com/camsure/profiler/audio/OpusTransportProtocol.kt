package com.camsure.profiler.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class AudioCodecPreference(val id: String, val label: String) {
    AUTO("auto", "Auto (Opus + FEC on Wi-Fi)"),
    OPUS("opus", "Opus (Low-bandwidth + FEC)"),
    PCM("pcm", "Uncompressed PCM (Legacy)");

    companion object {
        fun fromId(id: String?): AudioCodecPreference =
            entries.firstOrNull { it.id == id } ?: AUTO
    }
}

data class CsaoPacket(
    val videoSsrc: Long,
    val sequence: Int,
    val ptsUs: Long,
    val frameSamples: Int,
    val channels: Int,
    val muted: Boolean,
    val primaryPayload: ByteArray,
    val redundantPayload: ByteArray?,
    val redundantPtsUs: Long
)

/**
 * 40-byte CSAO v1 UDP datagram (little-endian) carrying a 20 ms Opus primary frame
 * plus an optional piggybacked N-1 redundant Opus frame for single-drop FEC.
 */
object CsaoPacketProtocol {
    const val MAGIC = 0x4F415343 // "CSAO" in little-endian
    const val VERSION = 1
    const val HEADER_BYTES = 40
    const val FRAME_SAMPLES_20MS = 960
    const val MAX_OPUS_PAYLOAD_BYTES = 512
    const val FLAG_MUTED = 0x01
    const val FLAG_HAS_REDUNDANT = 0x02

    fun encode(
        videoSsrc: Long,
        sequence: Int,
        ptsUs: Long,
        channels: Int,
        muted: Boolean,
        primaryPayload: ByteArray,
        redundantPayload: ByteArray? = null,
        redundantPtsUs: Long = 0L,
        frameSamples: Int = FRAME_SAMPLES_20MS
    ): ByteArray {
        require(channels == 1 || channels == 2) { "channels must be 1 or 2" }
        require(frameSamples == FRAME_SAMPLES_20MS) { "frameSamples must be 960" }
        require(ptsUs >= 0L && ptsUs <= Long.MAX_VALUE / 1000L) { "ptsUs out of bounds" }
        val effectivePrimary = if (muted) ByteArray(0) else primaryPayload
        val effectiveRedundant = if (muted) null else redundantPayload
        if (!muted) {
            require(effectivePrimary.size in 1..MAX_OPUS_PAYLOAD_BYTES) { "primaryPayload length out of bounds" }
            if (effectiveRedundant != null) {
                require(effectiveRedundant.size in 1..MAX_OPUS_PAYLOAD_BYTES) { "redundantPayload length out of bounds" }
                require(redundantPtsUs in 0L until ptsUs) { "redundantPtsUs must be >= 0 and < ptsUs" }
            }
        }
        val flags = (if (muted) FLAG_MUTED else 0) or (if (effectiveRedundant != null) FLAG_HAS_REDUNDANT else 0)
        val redLen = effectiveRedundant?.size ?: 0
        val redPts = if (effectiveRedundant != null) redundantPtsUs else 0L
        val total = HEADER_BYTES + effectivePrimary.size + redLen
        val out = ByteArray(total)
        val buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(MAGIC)
        buf.putInt(VERSION)
        buf.putInt(videoSsrc.toInt())
        buf.putInt(sequence)
        buf.putLong(ptsUs)
        buf.putShort(frameSamples.toShort())
        buf.put(channels.toByte())
        buf.put(flags.toByte())
        buf.putShort(effectivePrimary.size.toShort())
        buf.putShort(redLen.toShort())
        buf.putLong(redPts)
        if (effectivePrimary.isNotEmpty()) effectivePrimary.copyInto(out, HEADER_BYTES)
        if (effectiveRedundant != null) effectiveRedundant.copyInto(out, HEADER_BYTES + effectivePrimary.size)
        return out
    }

    fun decode(bytes: ByteArray, length: Int = bytes.size): CsaoPacket? {
        if (length < HEADER_BYTES || bytes.size < length) return null
        val buf = ByteBuffer.wrap(bytes, 0, length).order(ByteOrder.LITTLE_ENDIAN)
        if (buf.int != MAGIC || buf.int != VERSION) return null
        val videoSsrc = buf.int.toLong() and 0xffff_ffffL
        val sequence = buf.int
        val ptsUs = buf.long
        val frameSamples = buf.short.toInt() and 0xffff
        val channels = buf.get().toInt() and 0xff
        val flags = buf.get().toInt() and 0xff
        val primaryLen = buf.short.toInt() and 0xffff
        val redundantLen = buf.short.toInt() and 0xffff
        val redundantPtsUs = buf.long
        if (ptsUs < 0L || ptsUs > Long.MAX_VALUE / 1000L) return null
        if (frameSamples != FRAME_SAMPLES_20MS || (channels != 1 && channels != 2)) return null
        if ((flags and (FLAG_MUTED or FLAG_HAS_REDUNDANT).inv()) != 0) return null
        val muted = (flags and FLAG_MUTED) != 0
        val hasRedundant = (flags and FLAG_HAS_REDUNDANT) != 0
        if (muted) {
            if (hasRedundant || primaryLen != 0 || redundantLen != 0 || redundantPtsUs != 0L) return null
        } else {
            if (primaryLen !in 1..MAX_OPUS_PAYLOAD_BYTES) return null
            if (hasRedundant) {
                if (redundantLen !in 1..MAX_OPUS_PAYLOAD_BYTES || redundantPtsUs < 0L || redundantPtsUs >= ptsUs) return null
            } else if (redundantLen != 0 || redundantPtsUs != 0L) {
                return null
            }
        }
        if (HEADER_BYTES + primaryLen + redundantLen != length) return null
        val primary = if (primaryLen == 0) ByteArray(0) else bytes.copyOfRange(HEADER_BYTES, HEADER_BYTES + primaryLen)
        val redundant = if (redundantLen == 0) null else bytes.copyOfRange(HEADER_BYTES + primaryLen, length)
        return CsaoPacket(videoSsrc, sequence, ptsUs, frameSamples, channels, muted, primary, redundant, redundantPtsUs)
    }
}

/**
 * Tracks the previous unmuted Opus frame for N-1 piggybacked FEC and clears immediately
 * on mute or transport gaps so pre-mute audio is never leaked.
 */
internal class OpusRedundancyState {
    private var prevPayload: ByteArray? = null
    private var prevPtsUs: Long = 0L

    fun next(payload: ByteArray, ptsUs: Long, muted: Boolean): Pair<ByteArray?, Long> {
        if (muted) {
            clear()
            return null to 0L
        }
        val redundant = prevPayload to prevPtsUs
        prevPayload = payload.copyOf()
        prevPtsUs = ptsUs
        return redundant
    }

    fun clear() {
        prevPayload = null
        prevPtsUs = 0L
    }
}

internal fun shouldUseOpus(
    apiLevel: Int,
    isUsb: Boolean,
    preference: AudioCodecPreference,
    slotSupportsOpus: Boolean,
    peerConfirmedModern: Boolean
): Boolean {
    if (apiLevel < 29 || isUsb) return false
    return when (preference) {
        AudioCodecPreference.OPUS -> true
        AudioCodecPreference.PCM -> false
        AudioCodecPreference.AUTO -> slotSupportsOpus || peerConfirmedModern
    }
}
