package com.camsure.profiler.phase4

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.UUID

/** One lease and bounded heartbeat worker per sender; no work runs on Camera2/UI. */
class WirelessSlotLease(
    private val endpoint: FixedReceiverEndpoint,
    private val identity: WirelessSlotIdentity,
    private val ssrc: Long,
    private val onVideoStatus: (Boolean?) -> Unit = {},
    private val onLost: () -> Unit
) : AutoCloseable {
    private val token = ByteArray(16).also { SecureRandom().nextBytes(it) }
    private val socket = DatagramSocket().apply {
        endpoint.network?.bindSocket(this)
        soTimeout = 350; connect(endpoint.address, endpoint.port)
    }
    @Volatile private var closed = false
    private var acquired = false
    private val worker = Thread({
        var misses = 0
        var feedbackSupported = false
        var hadVideo = false
        var videoLostAt = 0L
        try {
            while (!closed) {
                Thread.sleep(1_000)
                if (closed) break
                val feedback = exchange(WirelessSlotProtocol.RENEW_WITH_VIDEO)
                val status = feedback ?: exchange(3)
                if (closed) break
                if (status == 1 || status == WirelessSlotProtocol.LIVE_VIDEO) {
                    misses = 0
                    if (feedback != null) {
                        feedbackSupported = true
                        val live = status == WirelessSlotProtocol.LIVE_VIDEO
                        if (live) { hadVideo = true; videoLostAt = 0 }
                        else if (hadVideo && videoLostAt == 0L) videoLostAt = System.nanoTime()
                        onVideoStatus(live)
                    } else if (!feedbackSupported) onVideoStatus(null)
                    if (videoLostAt != 0L && System.nanoTime() - videoLostAt >= 6_000_000_000L) {
                        if (!closed) onLost()
                        break
                    }
                } else misses++
                if (misses >= 3) { if (!closed) onLost(); break }
            }
        } catch (_: Exception) { if (!closed) onLost() }
        finally { release(); socket.close() }
    }, "camsure-wireless-slot").apply { isDaemon = true }

    fun acquire() {
        try {
            var status: Int? = null
            for (attempt in 0 until 3) { status = exchange(2); if (status != null) break }
            check(status == 1) { if (status == 2) "Camera slot is in use by another phone." else "Camera slot unavailable. Check OBS and retry." }
            acquired = true
            if (closed) { release(); error("Camera slot cancelled.") }
            worker.start()
        } catch (error: Exception) { socket.close(); throw error }
    }
    private fun exchange(operation: Int): Int? {
        val request = WirelessSlotProtocol.request(operation, identity.id, token, identity.installId, ssrc)
        socket.send(DatagramPacket(request, request.size))
        val reply = ByteArray(WirelessSlotProtocol.SIZE + 1)
        val deadline = System.nanoTime() + 350_000_000L
        while (!closed && System.nanoTime() < deadline) {
            try {
                val packet = DatagramPacket(reply, reply.size)
                socket.receive(packet)
                WirelessSlotProtocol.responseStatus(reply, packet.length, request)?.let { return it }
            } catch (_: SocketTimeoutException) { return null }
        }
        return null
    }
    private fun release() {
        if (!acquired || socket.isClosed) return
        try {
            val request = WirelessSlotProtocol.request(4, identity.id, token, identity.installId, ssrc)
            socket.send(DatagramPacket(request, request.size))
        } catch (_: Exception) { }
    }
    override fun close() {
        closed = true
        worker.interrupt()
        if (worker.state == Thread.State.NEW) { release(); socket.close() }
        else if (Thread.currentThread() !== worker) {
            try { worker.join(450) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
            socket.close()
        }
    }
    companion object {
        /** Reachability/status only; no reservation. Call off the UI thread. */
        fun probe(endpoint: FixedReceiverEndpoint, id: String): Int? {
            return try {
                WirelessSlotLease(endpoint, WirelessSlotIdentity(id, UUID(0, 0)), 0) {}.use { it.exchange(1) }
            } catch (_: Exception) { null }
        }
    }
}
