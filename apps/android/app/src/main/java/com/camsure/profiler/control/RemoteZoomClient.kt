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
    private val apply: (Float, () -> Boolean, (Boolean) -> Unit) -> Unit,
    private val health: () -> PhoneHealthTelemetry = { PhoneHealthTelemetry() },
    private val onTallyChanged: (Int) -> Unit = {},
    private val onIdentify: (String) -> Unit = {},
    onCrewChanged: (CrewSnapshot) -> Unit = {},
    private val extraState: () -> Map<String, String> = { emptyMap() },
    private val applyCommand: (String, String, () -> Boolean, (Boolean) -> Unit) -> Unit = { _, _, _, done -> done(false) }
) : AutoCloseable {
    @Volatile private var stopped = false
    @Volatile private var socket: Socket? = null
    @Volatile var status = "Remote zoom connecting"
        private set
    private val crew = CrewMessages(onCrewChanged)
    private val worker = Thread(::run, "camsure-remote-zoom").apply { isDaemon = true; start() }

    fun sendCrewReply(expected: CrewSnapshot, reply: CameraReply): Boolean =
        !stopped && crew.reply(expected, reply)

    private fun run() {
        var preferV2 = true
        var confirmedLegacyV1 = false
        var lastTally = ControlProtocolV2.TALLY_UNKNOWN
        var lastIdentifySeq = 0L

        fun notifyTally(value: Int) {
            val clamped = value.takeIf { it in ControlProtocolV2.TALLY_IDLE..ControlProtocolV2.TALLY_PROGRAM }
                ?: ControlProtocolV2.TALLY_UNKNOWN
            if (clamped != lastTally) {
                lastTally = clamped
                onTallyChanged(clamped)
            }
        }

        while (!stopped) {
            var receivedAnyV2 = false
            var receivedAnyV1 = false
            var immediateRetry = false
            try {
                val connection = Socket(); socket = connection
                if (link == null) endpoint.network?.bindSocket(connection)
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
                    if (preferV2) {
                        val helloFields = LinkedHashMap<String, String>(ControlProtocolV2.statusFields(state(1, 0, nonce), health())).apply {
                            putAll(extraState())
                            putAll(crew.statusFields())
                        }
                        output.write(ControlProtocolV2.encodeFrame(ControlProtocolV2.TYPE_HELLO, ssrc, helloFields))
                        var lastRequest = 0L
                        while (!stopped) {
                            val frame = ControlProtocolV2.readFrame(input)
                            receivedAnyV2 = true
                            check(frame.ssrc == ssrc && frame.type in listOf(ControlProtocolV2.TYPE_COMMAND, ControlProtocolV2.TYPE_POLL))
                            val frameNonce = frame.fields["nonce"]?.toULongOrNull()?.toLong() ?: 0L
                            check(frameNonce == nonce)
                            if (link != null) check(link.hasExclusivePeerRoute(endpoint.address))

                            val tally = frame.fields["tally"]?.toIntOrNull() ?: ControlProtocolV2.TALLY_UNKNOWN
                            notifyTally(tally)
                            if (tally in ControlProtocolV2.TALLY_IDLE..ControlProtocolV2.TALLY_PROGRAM &&
                                frame.fields["crew_ui"] == "1") {
                                crew.update(nonce, ShotCue.decode(frame.fields["cue"]))
                            } else {
                                crew.update(0L, null)
                            }
                            val idSeq = frame.fields["idseq"]?.toLongOrNull() ?: 0L
                            if (idSeq > lastIdentifySeq) {
                                lastIdentifySeq = idSeq
                                onIdentify(frame.fields["idname"].orEmpty())
                            }

                            val reqId = frame.fields["req"]?.toLongOrNull() ?: 0L
                            var accepted = true
                            val requestedZoom = frame.fields["zreq"]?.toFloatOrNull()
                            val cmd = frame.fields["cmd"]?.takeIf { it.isNotEmpty() }
                            if (frame.type == ControlProtocolV2.TYPE_COMMAND && requestedZoom != null) {
                                check(reqId > lastRequest && reqId != 0L && requestedZoom.isFinite())
                                lastRequest = reqId
                                val done = CountDownLatch(1)
                                accepted = false
                                val deadline = System.nanoTime() + 1_000_000_000L
                                apply(requestedZoom, { !stopped && socket === connection && System.nanoTime() < deadline }) {
                                    ok -> accepted = ok; done.countDown()
                                }
                                check(done.await(1000, TimeUnit.MILLISECONDS))
                            } else if (frame.type == ControlProtocolV2.TYPE_COMMAND && cmd != null) {
                                check(reqId > lastRequest && reqId != 0L)
                                lastRequest = reqId
                                val cmdValue = frame.fields["val"].orEmpty()
                                val done = CountDownLatch(1)
                                accepted = false
                                val deadline = System.nanoTime() + 1_000_000_000L
                                applyCommand(cmd, cmdValue, { !stopped && socket === connection && System.nanoTime() < deadline }) {
                                    ok -> accepted = ok; done.countDown()
                                }
                                check(done.await(1000, TimeUnit.MILLISECONDS))
                            }
                            val replyType = if (frame.type == ControlProtocolV2.TYPE_COMMAND) ControlProtocolV2.TYPE_ACK else ControlProtocolV2.TYPE_STATUS
                            val zoomReply = state(if (frame.type == ControlProtocolV2.TYPE_COMMAND) 4 else 2, reqId, nonce)
                            val replyFields = LinkedHashMap<String, String>(
                                ControlProtocolV2.statusFields(zoomReply, health(), if (accepted) zoomReply.status else 2)
                            ).apply {
                                putAll(extraState())
                                putAll(crew.statusFields())
                            }
                            output.write(ControlProtocolV2.encodeFrame(replyType, ssrc, replyFields))
                            status = if (zoomReply.status == 1) "Remote zoom unavailable for this route; control active" else "Remote control connected"
                        }
                    } else {
                        output.write(state(1, 0, nonce).encode())
                        var lastRequest = 0L
                        while (!stopped) {
                            val bytes = ByteArray(64); input.readFully(bytes)
                            val command = ZoomMessage.decode(bytes)
                            check(command.ssrc == ssrc && command.nonce == nonce && command.type in listOf(3, 5))
                            receivedAnyV1 = true
                            confirmedLegacyV1 = true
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
                }
            } catch (_: Exception) {
                if (!stopped) {
                    if (preferV2 && !receivedAnyV2 && !confirmedLegacyV1) {
                        preferV2 = false
                        immediateRetry = true
                    } else if (!preferV2 && !receivedAnyV1 && !confirmedLegacyV1) {
                        preferV2 = true
                        status = "Remote control unavailable; video remains active"
                    } else {
                        status = "Remote control unavailable; video remains active"
                    }
                }
            } finally {
                socket?.close(); socket = null
                notifyTally(ControlProtocolV2.TALLY_UNKNOWN)
                crew.update(0L, null)
            }
            if (!stopped && !immediateRetry) try { Thread.sleep(1000) } catch (_: InterruptedException) { return }
        }
    }

    override fun close() {
        stopped = true; socket?.close(); worker.interrupt()
        // Never join from the handler that may have a pending acknowledgement.
    }
}
