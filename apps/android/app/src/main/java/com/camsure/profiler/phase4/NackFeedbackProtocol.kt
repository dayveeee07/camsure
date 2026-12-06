package com.camsure.profiler.phase4

data class NackFeedbackMessage(
    val missingSequences: IntArray,
    val lossPermille: Int,
    val ssrc: Long,
    val feedbackSeq: Long,
    val jitterUs: Long
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is NackFeedbackMessage) return false
        return missingSequences.contentEquals(other.missingSequences) &&
            lossPermille == other.lossPermille &&
            ssrc == other.ssrc &&
            feedbackSeq == other.feedbackSeq &&
            jitterUs == other.jitterUs
    }

    override fun hashCode(): Int {
        var result = missingSequences.contentHashCode()
        result = 31 * result + lossPermille
        result = 31 * result + ssrc.hashCode()
        result = 31 * result + feedbackSeq.hashCode()
        result = 31 * result + jitterUs.hashCode()
        return result
    }
}

/** 24-byte CSNK v1 UDP selective NACK and receiver telemetry datagram (big-endian). */
object NackFeedbackProtocol {
    const val SIZE = 24
    const val MAGIC = 0x43534E4BL // "CSNK"
    const val VERSION = 1
    const val MAX_MISSING_COUNT = 17
    const val MAX_LOSS_PERMILLE = 1000

    fun encode(
        ssrc: Long,
        feedbackSeq: Long,
        missingSequences: IntArray = intArrayOf(),
        lossPermille: Int = 0,
        jitterUs: Long = 0L
    ): ByteArray {
        require(feedbackSeq in 1L..0xffff_ffffL) { "feedbackSeq must be uint32 >= 1" }
        require(lossPermille in 0..MAX_LOSS_PERMILLE) { "lossPermille must be 0..1000" }
        require(jitterUs in 0L..0xffff_ffffL) { "jitterUs must be uint32" }
        val sortedUnique = missingSequences.map { it and 0xffff }.distinct()
        var missingCount = 0
        var baseSeq = 0
        var extraBitmap = 0
        if (sortedUnique.isNotEmpty()) {
            baseSeq = sortedUnique[0]
            missingCount = 1
            for (i in 1 until sortedUnique.size) {
                val delta = (sortedUnique[i] - baseSeq) and 0xffff
                if (delta in 1..16) {
                    val bit = 1 shl (delta - 1)
                    if ((extraBitmap and bit) == 0) {
                        extraBitmap = extraBitmap or bit
                        missingCount++
                    }
                }
            }
        }
        return ByteArray(SIZE).also { bytes ->
            put32(bytes, 0, MAGIC)
            bytes[4] = VERSION.toByte()
            bytes[5] = missingCount.toByte()
            put16(bytes, 6, lossPermille)
            put32(bytes, 8, ssrc and 0xffff_ffffL)
            put32(bytes, 12, feedbackSeq)
            put16(bytes, 16, baseSeq)
            put16(bytes, 18, extraBitmap)
            put32(bytes, 20, jitterUs)
        }
    }

    fun decode(bytes: ByteArray, length: Int = bytes.size): NackFeedbackMessage? {
        if (length != SIZE || bytes.size < SIZE) return null
        if (read32(bytes, 0) != MAGIC) return null
        val version = bytes[4].toInt() and 0xff
        val missingCount = bytes[5].toInt() and 0xff
        val lossPermille = read16(bytes, 6)
        val ssrc = read32(bytes, 8)
        val feedbackSeq = read32(bytes, 12)
        val baseSeq = read16(bytes, 16)
        val extraBitmap = read16(bytes, 18)
        val jitterUs = read32(bytes, 20)
        if (version != VERSION || feedbackSeq == 0L || lossPermille > MAX_LOSS_PERMILLE) return null
        val missing = if (missingCount == 0) {
            if (baseSeq != 0 || extraBitmap != 0) return null
            intArrayOf()
        } else {
            if (missingCount > MAX_MISSING_COUNT || missingCount != 1 + Integer.bitCount(extraBitmap)) return null
            IntArray(missingCount).also { out ->
                out[0] = baseSeq
                var idx = 1
                for (bit in 0 until 16) {
                    if (((extraBitmap ushr bit) and 1) != 0) {
                        out[idx++] = (baseSeq + 1 + bit) and 0xffff
                    }
                }
            }
        }
        return NackFeedbackMessage(missing, lossPermille, ssrc, feedbackSeq, jitterUs)
    }

    private fun read16(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)

    private fun read32(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xffL) shl 24) or
            ((bytes[offset + 1].toLong() and 0xffL) shl 16) or
            ((bytes[offset + 2].toLong() and 0xffL) shl 8) or
            (bytes[offset + 3].toLong() and 0xffL)

    private fun put16(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value ushr 8).toByte()
        bytes[offset + 1] = value.toByte()
    }

    private fun put32(bytes: ByteArray, offset: Int, value: Long) {
        bytes[offset] = (value ushr 24).toByte()
        bytes[offset + 1] = (value ushr 16).toByte()
        bytes[offset + 2] = (value ushr 8).toByte()
        bytes[offset + 3] = value.toByte()
    }
}

/**
 * Fixed-slot circular RTP retransmission buffer with zero per-packet heap allocations.
 * Stores up to [capacity] (must be a power of 2) recent datagrams indexed by `seq & mask`.
 */
internal class RtpRetransmissionBuffer(
    private val capacity: Int = 256,
    private val minRetransmitIntervalNs: Long = 8_000_000L,
    private val maxPacketAgeNs: Long = 150_000_000L
) {
    init {
        require(capacity > 0 && (capacity and (capacity - 1)) == 0) { "capacity must be power of 2" }
    }

    private class Slot(val bytes: ByteArray) {
        var valid = false
        var sequence = 0
        var length = 0
        var firstSentAtNs = 0L
        var lastSentAtNs = 0L
    }

    private val mask = capacity - 1
    private val slots = Array(capacity) { Slot(ByteArray(RtpH264Sender.MAX_RTP_PACKET_BYTES)) }

    @Synchronized
    fun recordSent(packet: ByteArray, length: Int, sequence: Int, nowNs: Long) {
        if (length <= 0 || length > RtpH264Sender.MAX_RTP_PACKET_BYTES) return
        val seq = sequence and 0xffff
        val slot = slots[seq and mask]
        packet.copyInto(slot.bytes, destinationOffset = 0, startIndex = 0, endIndex = length)
        slot.sequence = seq
        slot.length = length
        slot.firstSentAtNs = nowNs
        slot.lastSentAtNs = nowNs
        slot.valid = true
    }

    @Synchronized
    fun copyForRetransmit(sequence: Int, nowNs: Long, destination: ByteArray): Int {
        val seq = sequence and 0xffff
        val slot = slots[seq and mask]
        if (!slot.valid || slot.sequence != seq) return 0
        if (slot.length <= 0 || slot.length > destination.size) return 0
        val ageNs = nowNs - slot.firstSentAtNs
        if (ageNs < 0L || ageNs > maxPacketAgeNs) return 0
        if (nowNs - slot.lastSentAtNs < minRetransmitIntervalNs) return 0
        slot.bytes.copyInto(destination, destinationOffset = 0, startIndex = 0, endIndex = slot.length)
        slot.lastSentAtNs = nowNs
        return slot.length
    }
}
