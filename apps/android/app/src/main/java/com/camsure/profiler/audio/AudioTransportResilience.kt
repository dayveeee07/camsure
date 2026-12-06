package com.camsure.profiler.audio

/**
 * Per-transport bounded audio buffering, QoS, redundancy, and transient error budgets.
 * Kept pure-Kotlin so JVM unit tests can verify transport policy without Android framework state.
 */
internal data class AudioTransportPolicy(
    val queueCapacity: Int,
    val maxQueuedAgeNs: Long,
    val sendBufferBytes: Int,
    val trafficClass: Int?,
    val staggeredRedundancy: Boolean,
    val maxConsecutiveSendErrorNs: Long
) {
    companion object {
        const val DSCP_EF_TRAFFIC_CLASS = 0xB8

        fun forTransport(isUsb: Boolean): AudioTransportPolicy = if (isUsb) {
            AudioTransportPolicy(
                queueCapacity = 15,
                maxQueuedAgeNs = 100_000_000L,
                sendBufferBytes = 64 * 1024,
                trafficClass = null,
                staggeredRedundancy = false,
                maxConsecutiveSendErrorNs = 0L
            )
        } else {
            AudioTransportPolicy(
                queueCapacity = 24,
                maxQueuedAgeNs = 250_000_000L,
                sendBufferBytes = 64 * 1024,
                trafficClass = DSCP_EF_TRAFFIC_CLASS,
                staggeredRedundancy = true,
                maxConsecutiveSendErrorNs = 5_000_000_000L
            )
        }
    }
}

/**
 * Repeats the previous 10 ms CSAP packet once after sending the current packet on Wi-Fi.
 * Immediately drops cached unmuted audio on mute or clear so muted transitions never leak prior PCM.
 */
internal class StaggeredAudioRedundancy {
    private var previousPacket: ByteArray? = null

    fun onSend(currentPacket: ByteArray, muted: Boolean, enabled: Boolean): ByteArray? {
        if (!enabled || muted) {
            previousPacket = null
            return null
        }
        val repeat = previousPacket
        previousPacket = currentPacket
        return repeat
    }

    fun clear() {
        previousPacket = null
    }
}

/**
 * Allows brief Wi-Fi socket send errors to recover while still failing closed on USB
 * or sustained multi-second link failures.
 */
internal class TransientSendErrorBudget(private val maxDurationNs: Long) {
    private var firstErrorNs: Long = 0L

    fun onSuccess() {
        firstErrorNs = 0L
    }

    /** Returns true when the error budget is exhausted and streaming should stop. */
    fun onFailure(nowNs: Long): Boolean {
        if (maxDurationNs <= 0L) return true
        if (firstErrorNs == 0L) {
            firstErrorNs = nowNs
            return false
        }
        return nowNs - firstErrorNs >= maxDurationNs
    }
}
