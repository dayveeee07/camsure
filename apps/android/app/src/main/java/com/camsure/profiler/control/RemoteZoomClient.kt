package com.camsure.profiler.control

import com.camsure.profiler.phase4.FixedReceiverEndpoint
import com.camsure.profiler.phase4.UsbNetworkLink
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** One outbound connection per stream; no network I/O on the camera handler. */
class RemoteZoomClient(
    private val endpoint: FixedReceiverEndpoint,
    private val link: UsbNetworkLink?,
    private val ssrc: Long,
    private val state: (Int, Long, Long) -> ZoomMessage,
    private val apply: (Float, () -> Boolean, (Boolean) -> Unit) -> Unit
) : AutoCloseable {
    @Volatile private var stopped = false
    @Volatile private var socket: Socket? = null
    @Volatile var status = "Remote zoom connecting"
        private set
    private val worker = Thread(::run, "camsure-remote-zoom").apply { isDaemon = true; start() }
    private fun run() {
        while (!stopped) {
            try {
                val connection = Socket(); socket = connection
                connection.use {
                    if (stopped) return
                    if (link != null) {
                        check(link.hasExclusivePeerRoute(endpoint.address))
                        connection.bind(InetSocketAddress(link.address, 0))
                    }
                    connection.tcpNoDelay = true; connection.soTimeout = 2000
                    connection.connect(InetSocketAddress(endpoint.address, endpoint.port), 1000)
                    val nonce = SecureRandom().nextLong().let { if (it == 0L) 1L else it }
                    val output = connection.getOutputStream()
                    val input = DataInputStream(connection.getInputStream())
                    output.write(state(1, 0, nonce).encode())
                    var lastRequest = 0L
                    while (!stopped) {
                        val bytes = ByteArray(64); input.readFully(bytes)
                        val command = ZoomMessage.decode(bytes)
                        check(command.ssrc == ssrc && command.nonce == nonce && command.type in listOf(3, 5))
                        if (link != null) check(link.hasExclusivePeerRoute(endpoint.address))
                        var accepted = true
                        if (command.type == 3) {
                            check(command.request > lastRequest && command.request != 0L)
                            lastRequest = command.request
                            val done = CountDownLatch(1)
                            accepted = false
                            val deadline = System.nanoTime() + 1_000_000_000L
                            apply(command.requested, { !stopped && socket === connection && System.nanoTime() < deadline }) {
                                ok -> accepted = ok; done.countDown()
                            }
                            check(done.await(1000, TimeUnit.MILLISECONDS))
                        }
                        val reply = state(if (command.type == 3) 4 else 2, command.request, nonce)
                        output.write(reply.copy(status = if (accepted) reply.status else 2).encode())
                        status = if (reply.status == 1) "Remote zoom unavailable for this route" else "Remote zoom connected"
                    }
                }
            } catch (_: Exception) {
                if (!stopped) status = "Remote zoom unavailable; video remains active"
            } finally { socket?.close(); socket = null }
            if (!stopped) try { Thread.sleep(1000) } catch (_: InterruptedException) { return }
        }
    }
    override fun close() {
        stopped = true; socket?.close(); worker.interrupt()
        // Never join from the handler that may have a pending acknowledgement.
    }
}
