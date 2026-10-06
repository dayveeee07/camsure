package com.camsure.profiler.control

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Fixed-size versioned zoom channel, independent of RTP/audio. */
data class ZoomMessage(
    val type: Int, val ssrc: Long, val request: Long, val nonce: Long,
    val minimum: Float = 0f, val maximum: Float = 0f,
    val requested: Float = 1f, val submitted: Float = 1f,
    val reported: Float = Float.NaN, val status: Int = 0
) {
    fun encode(): ByteArray = ByteBuffer.allocate(64).order(ByteOrder.BIG_ENDIAN).apply {
        putInt(0x43535a31); putInt(type); putInt(ssrc.toInt()); putInt(request.toInt()); putLong(nonce)
        putFloat(minimum); putFloat(maximum); putFloat(requested); putFloat(submitted); putFloat(reported); putInt(status)
    }.array()
    companion object {
        fun decode(bytes: ByteArray): ZoomMessage {
            require(bytes.size == 64)
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            require(b.int == 0x43535a31)
            val m = ZoomMessage(b.int, b.int.toLong() and 0xffffffffL, b.int.toLong() and 0xffffffffL,
                b.long, b.float, b.float, b.float, b.float, b.float, b.int)
            require(m.type in 1..5 && m.status in 0..4 && bytes.drop(48).all { it == 0.toByte() })
            require(m.requested.isFinite() && m.submitted.isFinite() && m.minimum.isFinite() && m.maximum.isFinite())
            require(m.reported.isNaN() || m.reported.isFinite())
            return m
        }
    }
}
