package com.camsure.profiler.phase4

import java.nio.ByteBuffer
import java.nio.ByteOrder

data class KeyframeRequest(val reason: Int, val ssrc: Long, val sequence: Long)

/**
 * Fixed 24-byte big-endian UDP feedback message ("CSKF" v1) sent by a receiver
 * back to the active RTP sender socket when packet loss or decode recovery needs
 * an immediate IDR sync frame.
 */
object KeyframeFeedbackProtocol {
    const val SIZE = 24
    const val MAGIC = 0x43534B46 // "CSKF"
    const val VERSION = 1
    const val REASON_PACKET_LOSS = 1
    const val REASON_DECODER_RESET = 2
    const val MIN_INTERVAL_NS = 250_000_000L

    fun encode(ssrc: Long, sequence: Long, reason: Int = REASON_PACKET_LOSS): ByteArray {
        require(reason in REASON_PACKET_LOSS..REASON_DECODER_RESET) { "Invalid CSKF reason: $reason" }
        require(sequence in 1L..0xFFFF_FFFFL) { "CSKF sequence must be in 1..2^32-1" }
        return ByteBuffer.allocate(SIZE).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(MAGIC)
            put(VERSION.toByte())
            put(reason.toByte())
            putShort(0)
            putInt(ssrc.toInt())
            putInt(sequence.toInt())
            putLong(0L)
        }.array()
    }

    fun decode(bytes: ByteArray, length: Int = bytes.size): KeyframeRequest? {
        if (length != SIZE || bytes.size < SIZE) return null
        val buffer = ByteBuffer.wrap(bytes, 0, SIZE).order(ByteOrder.BIG_ENDIAN)
        if (buffer.int != MAGIC) return null
        val version = buffer.get().toInt() and 0xff
        val reason = buffer.get().toInt() and 0xff
        val reservedShort = buffer.short.toInt() and 0xffff
        val ssrc = buffer.int.toLong() and 0xFFFF_FFFFL
        val sequence = buffer.int.toLong() and 0xFFFF_FFFFL
        val reservedLong = buffer.long
        if (version != VERSION || reason !in REASON_PACKET_LOSS..REASON_DECODER_RESET ||
            reservedShort != 0 || reservedLong != 0L || sequence == 0L
        ) return null
        return KeyframeRequest(reason = reason, ssrc = ssrc, sequence = sequence)
    }
}

class KeyframeRequestLimiter(private val minIntervalNs: Long = KeyframeFeedbackProtocol.MIN_INTERVAL_NS) {
    private val lock = Any()
    private var hasApplied = false
    private var lastAppliedNs = 0L

    fun allow(nowNs: Long): Boolean = synchronized(lock) {
        if (hasApplied && nowNs - lastAppliedNs < minIntervalNs) return false
        hasApplied = true
        lastAppliedNs = nowNs
        true
    }
}
