package com.camsure.profiler.phase4

import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.UUID

/** Setup only; RTP and PCM formats are unchanged. Bytes 24..55 are a stable OBS UUID. */
object WirelessSlotProtocol {
    const val SIZE = 96
    const val RENEW_WITH_VIDEO = 5
    const val LIVE_VIDEO = 5
    fun validId(value: String): Boolean = value.length == 32 && value.all { it in "0123456789abcdef" }
    fun request(operation: Int, slotId: String, token: ByteArray, installId: UUID, ssrc: Long): ByteArray {
        require(operation in 1..RENEW_WITH_VIDEO && validId(slotId) && token.size == 16)
        return ByteArray(SIZE).also { bytes ->
            "CSWS".toByteArray(Charsets.US_ASCII).copyInto(bytes)
            bytes[4] = 1; bytes[5] = operation.toByte()
            ByteArray(16).also { SecureRandom().nextBytes(it) }.copyInto(bytes, 8)
            slotId.toByteArray(Charsets.US_ASCII).copyInto(bytes, 24)
            token.copyInto(bytes, 56)
            ByteBuffer.wrap(bytes).apply { position(72) }.putLong(installId.mostSignificantBits)
                .putLong(installId.leastSignificantBits).putInt(ssrc.toInt())
        }
    }
    fun responseStatus(reply: ByteArray, length: Int, request: ByteArray): Int? {
        if (length != SIZE || reply.size < SIZE || request.size != SIZE) return null
        if (!reply.copyOfRange(0, 5).contentEquals(request.copyOfRange(0, 5)) ||
            (reply[5].toInt() and 0xff) != (request[5].toInt() or 0x80) || reply[7] != 0.toByte() ||
            !reply.copyOfRange(8, 96).contentEquals(request.copyOfRange(8, 96))) return null
        return (reply[6].toInt() and 0xff).takeIf {
            it in 0..4 || (request[5].toInt() == RENEW_WITH_VIDEO && it == LIVE_VIDEO)
        }
    }
}

data class WirelessSlotIdentity(val id: String, val installId: UUID)
