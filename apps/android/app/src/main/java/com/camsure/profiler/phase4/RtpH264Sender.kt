package com.camsure.profiler.phase4

import android.media.MediaCodec
import com.camsure.profiler.phase3.VideoCodecId
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToLong

data class FixedReceiverEndpoint(
    val address: InetAddress,
    val port: Int = DEFAULT_PORT,
    val network: android.net.Network? = null
) {
    val display: String
        get() = (address.hostAddress ?: "unknown") + ":" + port

    companion object {
        const val DEFAULT_PORT = 5004

        /** Fixed LAN trials deliberately accept numeric IPv4 addresses only. */
        fun parseIPv4(value: String): FixedReceiverEndpoint? {
            val parts = value.trim().split('.')
            if (parts.size != 4) return null
            val bytes = ByteArray(4)
            parts.forEachIndexed { index, part ->
                if (part.isEmpty() || part.length > 3 || part.any { !it.isDigit() }) return null
                val octet = part.toIntOrNull() ?: return null
                if (octet !in 0..255) return null
                bytes[index] = octet.toByte()
            }
            if (bytes.all { it.toInt() == 0 }) return null
            val first = bytes[0].toInt() and 0xff
            if (first in 224..239) return null
            return try {
                FixedReceiverEndpoint(InetAddress.getByAddress(bytes))
            } catch (_: Exception) {
                null
            }
        }
    }
}

data class RtpH264TransportSnapshot(
    val state: String,
    val destination: String,
    val payloadType: Int,
    val packetizationMode: Int,
    val ssrc: Long,
    val timestampClockHz: Int,
    val rtpDatagramLimitBytes: Int,
    val accessUnitsSent: Long,
    val packetsSent: Long,
    val sendFailures: Long,
    val malformedAccessUnitsDropped: Long,
    val missingCodecConfigurationDrops: Long,
    val lastSentPresentationTimeUs: Long?,
    val timestampOriginPresentationTimeUs: Long?,
    val sink: AccessUnitSinkSnapshot,
    val queue: AccessUnitQueueSnapshot,
    val transportMode: String,
    val localAddress: String?,
    val localInterface: String?,
    val effectiveSendBufferBytes: Int,
    val linkState: String,
    val inFlightStaleDrops: Long,
    val currentSenderFps: Double,
    val currentRtpBitrateBps: Double,
    val senderTiming: String = "",
    val keyframeRequestsReceived: Long = 0L,
    val keyframeRequestsApplied: Long = 0L,
    val nackRequestsReceived: Long = 0L,
    val packetsRetransmitted: Long = 0L,
    val receiverLossPermille: Int = 0,
    val receiverJitterUs: Long = 0L,
    val peerSupportsModernFeedback: Boolean = false,
    val slowSocketSends: Long = 0L
)

/** RTP/UDP experiment sender, owned by exactly one camera/encoder run. */
class RtpH264Sender(
    private val endpoint: FixedReceiverEndpoint,
    private val usbLink: UsbNetworkLink? = null,
    width: Int = 1280,
    height: Int = 720,
    private val wirelessSlot: WirelessSlotIdentity? = null,
    private val onKeyframeRequested: () -> Unit = {},
    private val codec: VideoCodecId = VideoCodecId.H264,
    private val onLinkLost: (String) -> Unit = {}
) : AutoCloseable {
    private val policy = SenderPolicy.forSize(width, height)
    internal val queue = BoundedAccessUnitQueue(
        maxQueuedBytes = policy.queuedBytes,
        maxAccessUnitBytes = policy.accessUnitBytes,
        maxQueuedUnits = if (usbLink == null) 24 else 4,
        maxQueueAgeMs = if (usbLink == null) 500 else 100
    )
    @Volatile private var effectiveSendBufferBytes = 0
    private var nextLinkCheckNs = 0L
    @Volatile private var linkState = if (wirelessSlot != null || usbLink != null) "checking" else "not_applicable"
    private val secureRandom = SecureRandom()
    private val ssrc = secureRandom.nextInt().toLong() and UINT32_MASK
    val streamIdentity: Long get() = ssrc
    private val sequence = AtomicLong(secureRandom.nextInt(0x10000).toLong())
    private val packetCount = AtomicLong()
    private val sentByteCount = AtomicLong()
    private val usbPacketPacer = if (usbLink == null) null else UsbPacketPacer(burstPackets = policy.burstPackets)
    private val wifiPacketPacer = if (usbLink == null) UsbPacketPacer(burstPackets = policy.wifiBurstPackets) else null
    private val retransmissionBuffer = if (usbLink == null) RtpRetransmissionBuffer() else null
    private val pendingNackLock = Any()
    private val pendingNacks = ArrayDeque<Int>(64)
    private val nackRequestsReceivedCount = AtomicLong()
    private val packetsRetransmittedCount = AtomicLong()
    private val receiverLossPermilleValue = AtomicInteger()
    private val receiverJitterUsValue = AtomicLong()
    @Volatile private var peerSupportsModernFeedbackFlag = false
    val peerSupportsModernFeedback: Boolean get() = peerSupportsModernFeedbackFlag
    private var rateSampleAtNs = android.os.SystemClock.elapsedRealtimeNanos()
    private var rateSampleUnits = 0L
    private var rateSampleBytes = 0L
    private var senderFps = 0.0
    private var rtpBitrateBps = 0.0
    private val accessUnitCount = AtomicLong()
    private val sendFailureCount = AtomicLong()
    private val inFlightStaleCount = AtomicLong()
    private val maxSocketSendNs = AtomicLong()
    private val slowSocketSends = AtomicLong()
    private val maxAuWorkNs = AtomicLong()
    private val maxDequeuedAgeNs = AtomicLong()
    private val maxInterPacketGapNs = AtomicLong()
    private var previousSendEndNs = 0L
    private val keyframeLimiter = KeyframeRequestLimiter()
    private val keyframeRequestsReceivedCount = AtomicLong()
    private val keyframeRequestsAppliedCount = AtomicLong()
    @Volatile private var feedbackWorker: Thread? = null
    private class StaleUsbAccessUnit : Exception()
    private var sendingQueuedAtNs = 0L
    private val malformedUnitCount = AtomicLong()
    private val missingConfigCount = AtomicLong()
    private val lock = Any()
    private var codecConfiguration: CodecConfiguration? = null
    @Volatile private var socket: DatagramSocket? = null
    @Volatile private var slotLease: WirelessSlotLease? = null
    private var timestampOriginPtsUs: Long? = null
    private val timestampBase = secureRandom.nextInt().toLong() and UINT32_MASK
    @Volatile private var state = "starting"
    @Volatile private var lastSentPtsUs: Long? = null
    @Volatile private var disposed = false
    private val worker = Thread(::sendLoop, "camsure-phase4-rtp-sender").apply {
        isDaemon = true
    }
    private val linkMonitor = if (usbLink == null) null else Thread({
        while (!disposed && worker.isAlive) {
            if (!usbLink.hasExclusivePeerRoute(endpoint.address)) {
                linkState = "lost_or_failed"
                queue.abort()
                socket?.close() // releases a worker blocked in send, independently of that worker
                worker.interrupt()
                onLinkLost("USB connection lost; select the link and start a fresh stream.")
                break
            }
            try { Thread.sleep(100) } catch (_: InterruptedException) { break }
        }
    }, "camsure-usb-link-monitor").apply { isDaemon = true }
    init { worker.start(); linkMonitor?.start() }

    internal fun setCodecConfiguration(configuration: CodecConfiguration) {
        synchronized(lock) { codecConfiguration = configuration }
    }

    fun snapshot(sink: AccessUnitSinkSnapshot): RtpH264TransportSnapshot {
        val origin = synchronized(lock) { timestampOriginPtsUs }
        val rates = synchronized(lock) {
            val now = android.os.SystemClock.elapsedRealtimeNanos()
            val seconds = (now - rateSampleAtNs) / 1_000_000_000.0
            if (seconds >= 0.5) {
                val units = accessUnitCount.get(); val bytes = sentByteCount.get()
                senderFps = (units - rateSampleUnits) / seconds
                rtpBitrateBps = (bytes - rateSampleBytes) * 8.0 / seconds
                rateSampleUnits = units; rateSampleBytes = bytes; rateSampleAtNs = now
            }
            Pair(senderFps, rtpBitrateBps)
        }
        return RtpH264TransportSnapshot(
            state = state,
            destination = endpoint.display,
            payloadType = codec.rtpPayloadType,
            packetizationMode = PACKETIZATION_MODE,
            ssrc = ssrc,
            timestampClockHz = RTP_CLOCK_HZ,
            rtpDatagramLimitBytes = MAX_RTP_PACKET_BYTES,
            accessUnitsSent = accessUnitCount.get(),
            packetsSent = packetCount.get(),
            sendFailures = sendFailureCount.get(),
            malformedAccessUnitsDropped = malformedUnitCount.get(),
            missingCodecConfigurationDrops = missingConfigCount.get(),
            lastSentPresentationTimeUs = lastSentPtsUs,
            timestampOriginPresentationTimeUs = origin,
            sink = sink,
            queue = queue.snapshot(),
            transportMode = (if (usbLink == null) TransportMode.LAN else TransportMode.USB_NETWORK).name,
            localAddress = usbLink?.address?.hostAddress,
            localInterface = usbLink?.interfaceName,
            effectiveSendBufferBytes = effectiveSendBufferBytes,
            linkState = linkState,
            inFlightStaleDrops = inFlightStaleCount.get(),
            currentSenderFps = rates.first,
            currentRtpBitrateBps = rates.second,
            senderTiming = "maxSocketSendUs=${maxSocketSendNs.get() / 1000}; socketSendsOver10ms=${slowSocketSends.get()}; maxAuWorkUs=${maxAuWorkNs.get() / 1000}; maxDequeuedAgeUs=${maxDequeuedAgeNs.get() / 1000}; maxInterPacketGapUs=${maxInterPacketGapNs.get() / 1000}",
            keyframeRequestsReceived = keyframeRequestsReceivedCount.get(),
            keyframeRequestsApplied = keyframeRequestsAppliedCount.get(),
            nackRequestsReceived = nackRequestsReceivedCount.get(),
            packetsRetransmitted = packetsRetransmittedCount.get(),
            receiverLossPermille = receiverLossPermilleValue.get(),
            receiverJitterUs = receiverJitterUsValue.get(),
            peerSupportsModernFeedback = peerSupportsModernFeedbackFlag,
            slowSocketSends = slowSocketSends.get()
        )
    }

    fun finishAndDrain(timeoutMs: Long = 2_000) {
        queue.closeForDrain()
        joinWorker(timeoutMs)
    }

    override fun close() {
        if (disposed) return
        disposed = true
        queue.abort()
        slotLease?.close()
        try { socket?.close() } catch (_: Exception) {}
        worker.interrupt()
        feedbackWorker?.interrupt()
        linkMonitor?.interrupt()
        joinWorker(500)
        feedbackWorker?.let { fb ->
            if (Thread.currentThread() !== fb) {
                try { fb.join(500) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
            }
        }
        if (Thread.currentThread() !== linkMonitor) {
            try { linkMonitor?.join(500) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        }
        state = "stopped"
    }

    private fun joinWorker(timeoutMs: Long) {
        if (Thread.currentThread() === worker) return
        try { worker.join(timeoutMs) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
        if (worker.isAlive) close()
    }

    private fun checkUsbLink() {
        if (usbLink == null) return
        val now = android.os.SystemClock.elapsedRealtimeNanos()
        if (now >= nextLinkCheckNs) {
            check(usbLink.hasExclusivePeerRoute(endpoint.address)) { "USB link lost" }
            nextLinkCheckNs = now + 100_000_000L
        }
    }

    private fun sendLoop() {
        val packetBytes = ByteArray(MAX_RTP_PACKET_BYTES)
        val retransmitBytes = ByteArray(MAX_RTP_PACKET_BYTES)
        try {
            if (wirelessSlot != null) {
                var hadVideo = false
                val lease = WirelessSlotLease(endpoint, wirelessSlot, ssrc, onVideoStatus = { fresh ->
                    if (!disposed) {
                        if (fresh == true) hadVideo = true
                        linkState = when (fresh) {
                            true -> "live"
                            false -> if (hadVideo) "reconnecting" else "sending"
                            null -> "legacy_sending"
                        }
                    }
                }) {
                    if (!disposed) {
                        linkState = "slot_lost"
                        queue.abort(); socket?.close()
                        onLinkLost("Wireless connection lost. Waiting for the saved OBS slot.")
                    }
                }
                slotLease = lease
                lease.acquire()
                linkState = "sending"
            }
            if (disposed) return
            socket = if (usbLink == null) DatagramSocket() else DatagramSocket(null)
            if (usbLink == null) {
                endpoint.network?.bindSocket(socket!!)
                socket!!.sendBufferSize = policy.wifiSendBufferBytes
                try { socket!!.trafficClass = 0x80 } catch (_: Exception) {}
            }
            if (usbLink != null) {
                check(usbLink.hasExclusivePeerRoute(endpoint.address)) { "Selected USB link/peer is unavailable" }
                socket!!.sendBufferSize = 64 * 1024
                socket!!.bind(InetSocketAddress(usbLink.address, 0))
                socket!!.connect(endpoint.address, endpoint.port)
            }
            socket!!.soTimeout = 250
            effectiveSendBufferBytes = socket!!.sendBufferSize
            feedbackWorker = Thread({ feedbackLoop(socket!!) }, "camsure-rtp-kf-feedback").apply {
                isDaemon = true
                start()
            }
            if (usbLink != null) linkState = "up"
            state = "streaming"
            while (!disposed) {
                checkUsbLink()
                processPendingNacks(retransmitBytes)
                val unit = queue.poll(25)
                processPendingNacks(retransmitBytes)
                if (unit == null) {
                    if (queue.isClosedAndEmpty()) break
                    continue
                }
                unit.use {
                    val workBeganNs = android.os.SystemClock.elapsedRealtimeNanos()
                    maxDequeuedAgeNs.updateAndGet { old -> maxOf(old, workBeganNs - it.queuedAtNs) }
                    try {
                        sendingQueuedAtNs = it.queuedAtNs
                        sendAccessUnit(it, packetBytes, retransmitBytes)
                        state = "streaming"
                    } catch (_: StaleUsbAccessUnit) {
                        inFlightStaleCount.incrementAndGet()
                        queue.requestKeyFrameRecovery()
                    } catch (sendError: Exception) {
                        if (usbLink != null) throw sendError
                        sendFailureCount.incrementAndGet()
                        state = "send_error"
                        queue.requestKeyFrameRecovery()
                    } finally {
                        val elapsed = android.os.SystemClock.elapsedRealtimeNanos() - workBeganNs
                        maxAuWorkNs.updateAndGet { old -> maxOf(old, elapsed) }
                    }
                }
            }
            if (!disposed) state = "drained"
        } catch (error: Exception) {
            if (!disposed) {
                state = "failed"
                sendFailureCount.incrementAndGet()
                queue.abort()
                linkState = "lost_or_failed"
                onLinkLost(error.message ?: "Connection lost or send failed; start a fresh stream.")
            }
        } finally {
            slotLease?.close(); slotLease = null
            try { socket?.close() } catch (_: Exception) {}
            feedbackWorker?.interrupt()
            feedbackWorker?.let { fb ->
                if (Thread.currentThread() !== fb) {
                    try { fb.join(500) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
                }
            }
            feedbackWorker = null
            socket = null
            if (disposed) state = "stopped"
        }
    }

    private fun feedbackLoop(activeSocket: DatagramSocket) {
        val buffer = ByteArray(64)
        val packet = DatagramPacket(buffer, buffer.size)
        while (!disposed && !activeSocket.isClosed) {
            try {
                packet.length = buffer.size
                activeSocket.receive(packet)
                if (packet.address != endpoint.address || packet.port != endpoint.port) continue
                val kfRequest = KeyframeFeedbackProtocol.decode(buffer, packet.length)
                if (kfRequest != null) {
                    if (kfRequest.ssrc != ssrc) continue
                    keyframeRequestsReceivedCount.incrementAndGet()
                    if (keyframeLimiter.allow(android.os.SystemClock.elapsedRealtimeNanos())) {
                        keyframeRequestsAppliedCount.incrementAndGet()
                        onKeyframeRequested()
                    }
                    continue
                }
                val nack = NackFeedbackProtocol.decode(buffer, packet.length) ?: continue
                if (nack.ssrc != ssrc) continue
                peerSupportsModernFeedbackFlag = true
                receiverLossPermilleValue.set(nack.lossPermille)
                receiverJitterUsValue.set(nack.jitterUs)
                if (nack.missingSequences.isNotEmpty()) {
                    nackRequestsReceivedCount.incrementAndGet()
                    enqueueNacks(nack.missingSequences)
                    queue.wakeup()
                }
            } catch (_: SocketTimeoutException) {
                // Periodic wakeup to check disposed state.
            } catch (_: Exception) {
                if (disposed || activeSocket.isClosed) break
            }
        }
    }

    private fun enqueueNacks(sequences: IntArray) {
        synchronized(pendingNackLock) {
            for (seq in sequences) {
                val masked = seq and 0xffff
                if (!pendingNacks.contains(masked)) {
                    if (pendingNacks.size >= 64) pendingNacks.removeFirst()
                    pendingNacks.addLast(masked)
                }
            }
        }
    }

    private fun processPendingNacks(retransmitBytes: ByteArray) {
        val activeSocket = socket ?: return
        val buffer = retransmissionBuffer ?: return
        while (!disposed) {
            val seq = synchronized(pendingNackLock) {
                if (pendingNacks.isEmpty()) null else pendingNacks.removeFirst()
            } ?: break
            val nowNs = android.os.SystemClock.elapsedRealtimeNanos()
            val length = buffer.copyForRetransmit(seq, nowNs, retransmitBytes)
            if (length <= 0) continue
            wifiPacketPacer?.beforePacket()
            try {
                activeSocket.send(DatagramPacket(retransmitBytes, length, endpoint.address, endpoint.port))
                packetsRetransmittedCount.incrementAndGet()
                packetCount.incrementAndGet()
                sentByteCount.addAndGet(length.toLong())
            } catch (_: Exception) {
                sendFailureCount.incrementAndGet()
                break
            }
        }
    }

    private fun sendAccessUnit(unit: EncodedAccessUnit, packetBytes: ByteArray, retransmitBytes: ByteArray) {
        if (codec == VideoCodecId.HEVC) {
            sendHevcAccessUnit(unit, packetBytes, retransmitBytes)
            return
        }
        val nals = H264NalUnits.ranges(unit.bytes, unit.size)
        if (nals.isEmpty()) {
            malformedUnitCount.incrementAndGet()
            queue.requestKeyFrameRecovery()
            return
        }
        val containsIdr = H264NalUnits.containsType(nals, NAL_IDR)
        val isKeyFrame = unit.isKeyFrame || containsIdr
        val configuration = synchronized(lock) { codecConfiguration }
        val containsSps = H264NalUnits.containsType(nals, NAL_SPS)
        val containsPps = H264NalUnits.containsType(nals, NAL_PPS)
        val sendConfiguration = isKeyFrame && configuration?.isComplete == true
        if (isKeyFrame && !sendConfiguration && !(containsSps && containsPps)) {
            missingConfigCount.incrementAndGet()
            queue.requestKeyFrameRecovery()
            return
        }

        val sources = ArrayList<NalSource>()
        var configurationIncluded = containsSps && containsPps
        if (sendConfiguration) {
            configuration!!.parameterSets
                .filter { it.isNotEmpty() && ((it[0].toInt() and 0x1f) == NAL_SPS || (it[0].toInt() and 0x1f) == NAL_PPS) }
                .forEach { configNal ->
                    val type = configNal[0].toInt() and 0x1f
                    if ((type == NAL_SPS && !containsSps) || (type == NAL_PPS && !containsPps)) {
                        sources += NalSource(configNal, 0, configNal.size)
                    }
                }
            configurationIncluded = configurationIncluded || sources.isNotEmpty()
        }
        nals.forEach { sources += NalSource(unit.bytes, it.offset, it.length) }
        if (sources.isEmpty()) {
            malformedUnitCount.incrementAndGet()
            queue.requestKeyFrameRecovery()
            return
        }

        val timestamp = rtpTimestamp(unit.presentationTimeUs)
        val extensionFlags = (if (isKeyFrame) FLAG_KEY_FRAME else 0) or
            (if (configurationIncluded) FLAG_CODEC_CONFIGURATION_INCLUDED else 0)
        for (nalIndex in sources.indices) {
            val nal = sources[nalIndex]
            packetizeNal(
                source = nal,
                packetBytes = packetBytes,
                retransmitBytes = retransmitBytes,
                ptsUs = unit.presentationTimeUs,
                rtpTimestamp = timestamp,
                codecFlags = unit.mediaCodecFlags,
                extensionFlags = extensionFlags,
                finalNal = nalIndex == sources.lastIndex
            )
        }
        accessUnitCount.incrementAndGet()
        lastSentPtsUs = unit.presentationTimeUs
    }

    private fun sendHevcAccessUnit(unit: EncodedAccessUnit, packetBytes: ByteArray, retransmitBytes: ByteArray) {
        val nals = HevcNalUnits.ranges(unit.bytes, unit.size)
        if (nals.isEmpty()) {
            malformedUnitCount.incrementAndGet()
            queue.requestKeyFrameRecovery()
            return
        }
        val containsIrap = HevcNalUnits.containsIrap(nals)
        val isKeyFrame = unit.isKeyFrame || containsIrap
        val configuration = synchronized(lock) { codecConfiguration }
        val containsVps = HevcNalUnits.containsType(nals, HevcNalUnits.NAL_VPS)
        val containsSps = HevcNalUnits.containsType(nals, HevcNalUnits.NAL_SPS)
        val containsPps = HevcNalUnits.containsType(nals, HevcNalUnits.NAL_PPS)
        val inlineComplete = containsVps && containsSps && containsPps
        val sendConfiguration = isKeyFrame && configuration?.isComplete == true
        if (isKeyFrame && !sendConfiguration && !inlineComplete) {
            missingConfigCount.incrementAndGet()
            queue.requestKeyFrameRecovery()
            return
        }

        val sources = ArrayList<NalSource>()
        var configurationIncluded = inlineComplete
        if (sendConfiguration) {
            configuration!!.parameterSets.forEach { configNal ->
                val type = HevcNalUnits.nalType(configNal)
                val missing = (type == HevcNalUnits.NAL_VPS && !containsVps) ||
                    (type == HevcNalUnits.NAL_SPS && !containsSps) ||
                    (type == HevcNalUnits.NAL_PPS && !containsPps)
                if (missing) sources += NalSource(configNal, 0, configNal.size)
            }
            configurationIncluded = configurationIncluded || sources.isNotEmpty()
        }
        nals.forEach { sources += NalSource(unit.bytes, it.offset, it.length) }
        if (sources.isEmpty()) {
            malformedUnitCount.incrementAndGet()
            queue.requestKeyFrameRecovery()
            return
        }

        val timestamp = rtpTimestamp(unit.presentationTimeUs)
        val extensionFlags = (if (isKeyFrame) FLAG_KEY_FRAME else 0) or
            (if (configurationIncluded) FLAG_CODEC_CONFIGURATION_INCLUDED else 0)
        for (nalIndex in sources.indices) {
            val nal = sources[nalIndex]
            packetizeHevcNal(
                source = nal,
                packetBytes = packetBytes,
                retransmitBytes = retransmitBytes,
                ptsUs = unit.presentationTimeUs,
                rtpTimestamp = timestamp,
                codecFlags = unit.mediaCodecFlags,
                extensionFlags = extensionFlags,
                finalNal = nalIndex == sources.lastIndex
            )
        }
        accessUnitCount.incrementAndGet()
        lastSentPtsUs = unit.presentationTimeUs
    }

    private fun packetizeHevcNal(
        source: NalSource,
        packetBytes: ByteArray,
        retransmitBytes: ByteArray,
        ptsUs: Long,
        rtpTimestamp: Long,
        codecFlags: Int,
        extensionFlags: Int,
        finalNal: Boolean
    ) {
        val payloadCapacity = MAX_RTP_PACKET_BYTES - RTP_HEADER_BYTES
        HevcRtpPacketizer.packetizeNal(
            nal = source.bytes,
            nalOffset = source.offset,
            nalLength = source.length,
            payloadCapacity = payloadCapacity,
            finalNal = finalNal
        ) { chunkBytes, chunkOffset, chunkLength, marker, fragmentIndex ->
            if (fragmentIndex > 0 && fragmentIndex % 8 == 0) processPendingNacks(retransmitBytes)
            sendPacket(
                packetBytes = packetBytes,
                payloadBytes = chunkBytes,
                payloadOffset = chunkOffset,
                payloadLength = chunkLength,
                ptsUs = ptsUs,
                rtpTimestamp = rtpTimestamp,
                codecFlags = codecFlags,
                extensionFlags = extensionFlags,
                marker = marker
            )
        }
    }

    private fun packetizeNal(
        source: NalSource,
        packetBytes: ByteArray,
        retransmitBytes: ByteArray,
        ptsUs: Long,
        rtpTimestamp: Long,
        codecFlags: Int,
        extensionFlags: Int,
        finalNal: Boolean
    ) {
        val payloadCapacity = MAX_RTP_PACKET_BYTES - RTP_HEADER_BYTES
        if (source.length <= payloadCapacity) {
            sendPacket(
                packetBytes, source.bytes, source.offset, source.length, ptsUs,
                rtpTimestamp, codecFlags, extensionFlags, finalNal
            )
            return
        }
        if (source.length < 2) throw IllegalArgumentException("H.264 NAL unit is too short to fragment.")
        val nalHeader = source.bytes[source.offset].toInt() and 0xff
        val fuIndicator = (nalHeader and 0xe0) or NAL_FU_A
        val nalType = nalHeader and 0x1f
        val fragmentCapacity = payloadCapacity - 2
        var consumed = 1
        var first = true
        var fragmentsSent = 0
        while (consumed < source.length) {
            if (fragmentsSent > 0 && fragmentsSent % 8 == 0) processPendingNacks(retransmitBytes)
            val fragmentLength = minOf(fragmentCapacity, source.length - consumed)
            val last = consumed + fragmentLength == source.length
            packetBytes[RTP_HEADER_BYTES] = fuIndicator.toByte()
            packetBytes[RTP_HEADER_BYTES + 1] = (
                (if (first) FU_START else 0) or (if (last) FU_END else 0) or nalType
            ).toByte()
            source.bytes.copyInto(
                destination = packetBytes,
                destinationOffset = RTP_HEADER_BYTES + 2,
                startIndex = source.offset + consumed,
                endIndex = source.offset + consumed + fragmentLength
            )
            sendPacket(
                packetBytes = packetBytes,
                payloadBytes = packetBytes,
                payloadOffset = RTP_HEADER_BYTES,
                payloadLength = fragmentLength + 2,
                ptsUs = ptsUs,
                rtpTimestamp = rtpTimestamp,
                codecFlags = codecFlags,
                extensionFlags = extensionFlags,
                marker = finalNal && last
            )
            consumed += fragmentLength
            first = false
            fragmentsSent++
        }
    }

    private fun sendPacket(
        packetBytes: ByteArray,
        payloadBytes: ByteArray,
        payloadOffset: Int,
        payloadLength: Int,
        ptsUs: Long,
        rtpTimestamp: Long,
        codecFlags: Int,
        extensionFlags: Int,
        marker: Boolean
    ) {
        (usbPacketPacer ?: wifiPacketPacer)?.beforePacket()
        checkUsbLink()
        if (usbLink != null && android.os.SystemClock.elapsedRealtimeNanos() - sendingQueuedAtNs > 100_000_000L) throw StaleUsbAccessUnit()
        packetBytes[0] = RTP_VERSION_AND_EXTENSION.toByte()
        packetBytes[1] = (codec.rtpPayloadType or if (marker) 0x80 else 0).toByte()
        val seq = sequence.getAndIncrement() and 0xffffL
        put16(packetBytes, 2, seq.toInt())
        put32(packetBytes, 4, rtpTimestamp)
        put32(packetBytes, 8, ssrc)
        put16(packetBytes, 12, RFC8285_ONE_BYTE_PROFILE)
        put16(packetBytes, 14, RTP_EXTENSION_WORDS)
        var ext = RTP_FIXED_HEADER_BYTES + RTP_EXTENSION_HEADER_BYTES
        packetBytes[ext++] = EXT_PTS_HEADER.toByte()
        put64(packetBytes, ext, ptsUs)
        ext += 8
        packetBytes[ext++] = EXT_CODEC_FLAGS_HEADER.toByte()
        put32(packetBytes, ext, codecFlags.toLong() and UINT32_MASK)
        ext += 4
        packetBytes[ext++] = EXT_UNIT_FLAGS_HEADER.toByte()
        packetBytes[ext] = extensionFlags.toByte()

        if (payloadBytes !== packetBytes || payloadOffset != RTP_HEADER_BYTES) {
            payloadBytes.copyInto(
                destination = packetBytes,
                destinationOffset = RTP_HEADER_BYTES,
                startIndex = payloadOffset,
                endIndex = payloadOffset + payloadLength
            )
        }
        try {
            val totalLength = RTP_HEADER_BYTES + payloadLength
            val datagram = DatagramPacket(packetBytes, totalLength, endpoint.address, endpoint.port)
            checkUsbLink()
            if (usbLink != null && android.os.SystemClock.elapsedRealtimeNanos() - sendingQueuedAtNs > 100_000_000L) throw StaleUsbAccessUnit()
            val sendBeganNs = android.os.SystemClock.elapsedRealtimeNanos()
            retransmissionBuffer?.recordSent(packetBytes, totalLength, seq.toInt(), sendBeganNs)
            if (previousSendEndNs != 0L) maxInterPacketGapNs.updateAndGet { old -> maxOf(old, sendBeganNs - previousSendEndNs) }
            try {
                socket?.send(datagram) ?: throw IllegalStateException("RTP socket is not available.")
            } finally {
                val end = android.os.SystemClock.elapsedRealtimeNanos()
                val elapsed = end - sendBeganNs
                maxSocketSendNs.updateAndGet { old -> maxOf(old, elapsed) }
                if (elapsed > 10_000_000L) slowSocketSends.incrementAndGet()
                previousSendEndNs = end
            }
            packetCount.incrementAndGet()
            sentByteCount.addAndGet(datagram.length.toLong())
        } catch (error: Exception) {
            throw error
        }
    }

    private fun rtpTimestamp(ptsUs: Long): Long = synchronized(lock) {
        val origin = timestampOriginPtsUs ?: ptsUs.also { timestampOriginPtsUs = it }
        val ticks = ((ptsUs - origin).toDouble() * RTP_CLOCK_HZ.toDouble() / 1_000_000.0).roundToLong()
        (timestampBase + ticks) and UINT32_MASK
    }

    private data class NalSource(val bytes: ByteArray, val offset: Int, val length: Int)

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

    private fun put64(bytes: ByteArray, offset: Int, value: Long) {
        for (index in 0..7) bytes[offset + index] = (value ushr (56 - index * 8)).toByte()
    }

    companion object {
        const val RTP_CLOCK_HZ = 90_000
        const val MAX_RTP_PACKET_BYTES = 1_200
        const val PAYLOAD_TYPE = 96
        const val PACKETIZATION_MODE = 1
        private const val NAL_SPS = 7
        private const val NAL_PPS = 8
        private const val NAL_IDR = 5
        private const val NAL_FU_A = 28
        private const val FU_START = 0x80
        private const val FU_END = 0x40
        private const val FLAG_KEY_FRAME = 0x01
        private const val FLAG_CODEC_CONFIGURATION_INCLUDED = 0x02
        private const val RTP_VERSION_AND_EXTENSION = 0x90
        private const val RTP_FIXED_HEADER_BYTES = 12
        private const val RTP_EXTENSION_HEADER_BYTES = 4
        private const val RTP_HEADER_BYTES = 32
        private const val RFC8285_ONE_BYTE_PROFILE = 0xbede
        private const val RTP_EXTENSION_WORDS = 4
        // RFC 8285 one-byte elements: ID 1 = 64-bit source PTS; ID 2 = original
        // MediaCodec BufferInfo flags; ID 3 = prototype keyframe/configuration flags.
        private const val EXT_PTS_HEADER = 0x17
        private const val EXT_CODEC_FLAGS_HEADER = 0x23
        private const val EXT_UNIT_FLAGS_HEADER = 0x30
        private const val UINT32_MASK = 0xffff_ffffL
    }
}

internal object HevcRtpPacketizer {
    private const val NAL_FU = 49
    private const val FU_START = 0x80
    private const val FU_END = 0x40

    fun packetizeNal(
        nal: ByteArray,
        nalOffset: Int = 0,
        nalLength: Int = nal.size - nalOffset,
        payloadCapacity: Int = RtpH264Sender.MAX_RTP_PACKET_BYTES - 32,
        finalNal: Boolean = true,
        emit: (bytes: ByteArray, offset: Int, length: Int, marker: Boolean, fragmentIndex: Int) -> Unit
    ) {
        if (nalLength <= payloadCapacity) {
            emit(nal, nalOffset, nalLength, finalNal, 0)
            return
        }
        if (nalLength < 3) throw IllegalArgumentException("HEVC NAL unit is too short to fragment.")
        val b0 = nal[nalOffset].toInt() and 0xff
        val b1 = nal[nalOffset + 1].toInt() and 0xff
        val nalType = (b0 ushr 1) and 0x3f
        val fuHdr0 = ((b0 and 0x81) or (NAL_FU shl 1)).toByte()
        val fuHdr1 = b1.toByte()
        val fragmentCapacity = payloadCapacity - 3
        require(fragmentCapacity > 0) { "Payload capacity too small for HEVC FU." }
        val scratch = ByteArray(payloadCapacity)
        var consumed = 2
        var first = true
        var fragmentIndex = 0
        while (consumed < nalLength) {
            val fragmentLength = minOf(fragmentCapacity, nalLength - consumed)
            val last = consumed + fragmentLength == nalLength
            scratch[0] = fuHdr0
            scratch[1] = fuHdr1
            scratch[2] = ((if (first) FU_START else 0) or (if (last) FU_END else 0) or nalType).toByte()
            nal.copyInto(
                destination = scratch,
                destinationOffset = 3,
                startIndex = nalOffset + consumed,
                endIndex = nalOffset + consumed + fragmentLength
            )
            emit(scratch, 0, fragmentLength + 3, finalNal && last, fragmentIndex)
            consumed += fragmentLength
            first = false
            fragmentIndex++
        }
    }
}
