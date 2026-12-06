package com.camsure.profiler.audio

import android.content.Context
import android.media.*
import android.os.Build
import android.os.Process
import android.os.SystemClock
import com.camsure.profiler.phase4.FixedReceiverEndpoint
import com.camsure.profiler.phase4.UsbNetworkLink
import java.io.IOException
import java.net.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

data class MicrophoneInput(val id: Int, val key: String, val label: String) { override fun toString() = label }

/** Session-owned capture plus bounded sender, independent of the camera worker. */
class MicrophoneStream(
    context: Context,
    private val inputId: Int,
    private val endpoint: FixedReceiverEndpoint,
    private val link: UsbNetworkLink?,
    private val videoSsrc: Long,
    initiallyMuted: Boolean,
    musicMode: Boolean = false,
    private val codecPreference: AudioCodecPreference = AudioCodecPreference.AUTO,
    private val stereoRequested: Boolean = false,
    private val endpointSupportsOpus: Boolean = false,
    private val peerSupportsModern: () -> Boolean = { false }
) : AutoCloseable {
    companion object {
        const val AUTO_INPUT = -1
        const val PHONE_INPUT = -2
        const val UNAVAILABLE_INPUT = -3
        private fun kind(type: Int): String? = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Phone microphone"
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headset microphone"
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB microphone"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> "Bluetooth microphone"
            AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL -> "External audio input"
            else -> null
        }
        fun inputs(context: Context): List<MicrophoneInput> =
            listOf(MicrophoneInput(AUTO_INPUT, "auto", "Auto · Android default")) +
            context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_INPUTS)
                .filter { it.isSource && kind(it.type) != null }.take(64).map {
                    if (it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC) return@map MicrophoneInput(PHONE_INPUT, "phone", "Phone microphone")
                    val address = if (Build.VERSION.SDK_INT >= 28) it.address else ""
                    MicrophoneInput(it.id, "${it.type}|${it.productName}|$address", "${kind(it.type)} · ${it.productName} (${it.id})")
                }.distinctBy { it.id }
    }
    private val manager = context.applicationContext.getSystemService(AudioManager::class.java)
    private val rawSupported = manager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
    private val captureSource = if (!musicMode) MediaRecorder.AudioSource.MIC else if (rawSupported)
        MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION
    private var processing = if (!musicMode) "standard MIC" else if (rawSupported) "music UNPROCESSED" else "music VOICE_RECOGNITION fallback (raw unsupported)"
    @Volatile private var activeCodecLabel = "pcm/1ch"
    private val peakSample = AtomicLong()
    private val nearFullScaleSamples = AtomicLong()
    @Volatile private var recentPeakNormalized = 0f
    @Volatile private var lastClipNs = 0L
    private val policy = AudioTransportPolicy.forTransport(link != null)
    private data class Block(
        val packet: ByteArray,
        val queuedNs: Long,
        val routeLabel: String?,
        val isOpus: Boolean = false
    )
    private val queue = ArrayBlockingQueue<Block>(policy.queueCapacity)
    @Volatile private var stopped = false
    @Volatile var muted = initiallyMuted
    @Volatile var status = "Preparing microphone"
        private set
    @Volatile private var routedLabel: String? = null
    @Volatile private var lastSentNs = 0L
    private val sent = AtomicLong()
    private val redundantSent = AtomicLong()
    private val sendErrors = AtomicLong()
    private val dropped = AtomicLong()
    private val overflowDrops = AtomicLong()
    private val expiredDrops = AtomicLong()
    @Volatile private var measuredSampleRate = 0.0
    @Volatile private var latestPtsUs = 0L
    private val invalidClockBlocks = AtomicLong()
    @Volatile private var recorder: AudioRecord? = null
    @Volatile private var socket: DatagramSocket? = null
    private val capture = Thread(::captureLoop, "camsure-microphone-capture").apply { isDaemon = true }
    private val sender = Thread(::sendLoop, "camsure-microphone-send").apply { isDaemon = true }
    init { sender.start(); capture.start() }
    fun report() = "$status; codec=$activeCodecLabel; processing=$processing; peakSample=${peakSample.get()}/32768 nearFullScaleSamples=${nearFullScaleSamples.get()}; sent=${sent.get()} redundantSent=${redundantSent.get()} sendErrors=${sendErrors.get()} dropped=${dropped.get()} overflowDrops=${overflowDrops.get()} expiredDrops=${expiredDrops.get()} invalidClockBlocks=${invalidClockBlocks.get()} queue=${queue.size}/${policy.queueCapacity}; muted=$muted; captureHz=$measuredSampleRate; lastPtsUs=$latestPtsUs"

    fun operatorStatus(): String {
        val input = routedLabel
        val last = lastSentNs
        return when {
            stopped -> "Microphone stopped · see Diagnostics"
            muted -> "Muted"
            input != null && last != 0L && SystemClock.elapsedRealtimeNanos() - last < 2_000_000_000L -> "Sending $activeCodecLabel from $input"
            else -> "Waiting for microphone audio…"
        }
    }

    fun meterReading(): Pair<Float, Boolean> {
        if (stopped || muted) return 0f to false
        val clipped = lastClipNs != 0L && SystemClock.elapsedRealtimeNanos() - lastClipNs < 1_000_000_000L
        return recentPeakNormalized to clipped
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun openAudioRecord(input: AudioDeviceInfo?, channels: Int): AudioRecord {
        val channelMask = if (channels == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val min = AudioRecord.getMinBufferSize(48000, channelMask, AudioFormat.ENCODING_PCM_16BIT)
        check(min > 0) { "48 kHz ${if (channels == 2) "stereo" else "mono"} capture is unavailable" }
        val rec = AudioRecord.Builder().setAudioSource(captureSource)
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(48000).setChannelMask(channelMask)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            )
            .setBufferSizeInBytes(maxOf(min, 15360 * channels)).build()
        if (rec.state != AudioRecord.STATE_INITIALIZED || !rec.setPreferredDevice(input)) {
            try { rec.release() } catch (_: Exception) {}
            error("Microphone configuration rejected (${channels}ch)")
        }
        return rec
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun captureLoop() {
        try { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) } catch (_: Exception) {}
        var record: AudioRecord? = null
        var opusEncoder: OpusAudioEncoder? = null
        try {
            val devices = manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            val input = when (inputId) {
                AUTO_INPUT -> null
                PHONE_INPUT -> devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
                    ?: error("Phone microphone is absent")
                else -> devices.firstOrNull { it.id == inputId && kind(it.type) != null }
                    ?: error("Selected microphone is absent; select an input and restart")
            }

            val wantOpus = shouldUseOpus(
                apiLevel = Build.VERSION.SDK_INT,
                isUsb = link != null,
                preference = codecPreference,
                slotSupportsOpus = endpointSupportsOpus,
                peerConfirmedModern = peerSupportsModern()
            )
            var channels = 1
            var useOpus = false
            if (wantOpus && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val targetChannels = if (stereoRequested) 2 else 1
                var openedRecord: AudioRecord? = null
                try {
                    openedRecord = try {
                        openAudioRecord(input, targetChannels).also { channels = targetChannels }
                    } catch (stereoError: Exception) {
                        if (targetChannels == 2) {
                            processing += "; stereo unavailable -> mono"
                            openAudioRecord(input, 1).also { channels = 1 }
                        } else throw stereoError
                    }
                    opusEncoder = OpusAudioEncoder(channels)
                    record = openedRecord
                    useOpus = true
                    activeCodecLabel = if (channels == 2) "opus/2ch" else "opus/1ch"
                } catch (opusError: Exception) {
                    try { opusEncoder?.close() } catch (_: Exception) {}
                    opusEncoder = null
                    try { openedRecord?.release() } catch (_: Exception) {}
                    processing += "; Opus fallback -> PCM (${opusError.javaClass.simpleName})"
                    channels = 1
                    useOpus = false
                }
            }
            if (record == null) {
                record = openAudioRecord(input, 1)
                channels = 1
                useOpus = false
                activeCodecLabel = "pcm/1ch"
            }

            recorder = record
            record.startRecording()
            val frameSamples = if (useOpus) CsaoPacketProtocol.FRAME_SAMPLES_20MS else 480
            val samples = ShortArray(frameSamples * channels)
            val stamp = AudioTimestamp()
            var frames = 0L; var sequence = 0; var lastPts = -1L; var lastEmittedOpusPts = -1L
            var firstStampNs = 0L; var firstStampFrames = 0L
            var invalidSinceNs = 0L
            val opusRedundancy = OpusRedundancyState()
            val began = SystemClock.elapsedRealtimeNanos()
            while (!stopped) {
                var count = 0
                while (count < samples.size && !stopped) {
                    val n = record.read(samples, count, samples.size - count, AudioRecord.READ_BLOCKING)
                    check(n > 0) { "Microphone read failed ($n)" }; count += n
                }
                if (stopped) break
                var blockPeak = 0L; var near = 0L
                for (sample in samples) {
                    val amplitude = kotlin.math.abs(sample.toInt()).toLong()
                    if (amplitude > blockPeak) blockPeak = amplitude
                    if (amplitude >= 32700) near++
                }
                peakSample.updateAndGet { old -> maxOf(old, blockPeak) }
                nearFullScaleSamples.addAndGet(near)
                recentPeakNormalized = if (muted) 0f else (blockPeak / 32768f).coerceIn(0f, 1f)
                if (!muted && near > 0) lastClipNs = SystemClock.elapsedRealtimeNanos()
                val readFrames = count / channels
                frames += readFrames
                val route = record.routedDevice ?: error("Microphone route unavailable")
                val routeLabel = kind(route.type)
                check(when (inputId) {
                    AUTO_INPUT -> route.isSource && routeLabel != null
                    PHONE_INPUT -> route.type == AudioDeviceInfo.TYPE_BUILTIN_MIC
                    else -> route.id == inputId
                }) { "Selected microphone route changed or is unsupported; audio stopped" }
                if (record.getTimestamp(stamp, AudioTimestamp.TIMEBASE_BOOTTIME) != AudioRecord.SUCCESS) {
                    check(SystemClock.elapsedRealtimeNanos() - began < 2_000_000_000L) { "Capture timestamps unavailable; audio stopped" }
                    continue
                }
                val pts = (stamp.nanoTime + (frames - readFrames - stamp.framePosition) * 1_000_000_000L / 48000) / 1000
                val nowNs = SystemClock.elapsedRealtimeNanos()
                val clockAgeUs = nowNs / 1000 - pts
                if (pts <= lastPts || kotlin.math.abs(clockAgeUs) >= 500_000) {
                    invalidClockBlocks.incrementAndGet(); dropped.incrementAndGet()
                    if (invalidSinceNs == 0L) invalidSinceNs = nowNs
                    val reason = "PTS delta=${pts - lastPts} us, age=$clockAgeUs us, framePosition=${stamp.framePosition}, readFrames=$frames"
                    status = "Discarding invalid microphone timestamp: $reason"
                    check(nowNs - invalidSinceNs < 2_000_000_000L) { "Microphone clock invalid for 2 seconds: $reason" }
                    continue // Never manufacture PTS or deliver stale samples.
                }
                invalidSinceNs = 0L
                lastPts = pts
                latestPtsUs = pts
                if (firstStampNs == 0L) { firstStampNs = stamp.nanoTime; firstStampFrames = stamp.framePosition }
                if (stamp.nanoTime - firstStampNs > 1_000_000_000L)
                    measuredSampleRate = (stamp.framePosition - firstStampFrames) * 1_000_000_000.0 / (stamp.nanoTime - firstStampNs)
                val silence = muted
                if (useOpus && opusEncoder != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    if (silence) {
                        opusRedundancy.clear()
                        if (pts > lastEmittedOpusPts) {
                            lastEmittedOpusPts = pts
                            val packet = CsaoPacketProtocol.encode(
                                videoSsrc = videoSsrc,
                                sequence = sequence++,
                                ptsUs = pts,
                                channels = channels,
                                muted = true,
                                primaryPayload = ByteArray(0)
                            )
                            if (!queue.offer(Block(packet, nowNs, routeLabel, isOpus = true))) {
                                overflowDrops.incrementAndGet(); dropped.incrementAndGet()
                            }
                        }
                    } else {
                        val encodedFrames = opusEncoder.encodeFrame(samples, count, pts)
                        for (encoded in encodedFrames) {
                            val outPts = encoded.ptsUs.takeIf { it > lastEmittedOpusPts && kotlin.math.abs(nowNs / 1000 - it) < 500_000 }
                                ?: maxOf(pts, lastEmittedOpusPts + 1)
                            lastEmittedOpusPts = outPts
                            val (redPayload, redPts) = opusRedundancy.next(encoded.payload, outPts, muted = false)
                            val validRed = if (redPayload != null && redPts in 0L until outPts) redPayload else null
                            val packet = CsaoPacketProtocol.encode(
                                videoSsrc = videoSsrc,
                                sequence = sequence++,
                                ptsUs = outPts,
                                channels = channels,
                                muted = false,
                                primaryPayload = encoded.payload,
                                redundantPayload = validRed,
                                redundantPtsUs = if (validRed != null) redPts else 0L
                            )
                            if (!queue.offer(Block(packet, nowNs, routeLabel, isOpus = true))) {
                                overflowDrops.incrementAndGet(); dropped.incrementAndGet()
                                opusRedundancy.clear()
                            }
                        }
                    }
                } else {
                    val packet = ByteBuffer.allocate(992).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(0x50415343).putInt(1).putInt(videoSsrc.toInt()).putInt(sequence++)
                        .putLong(pts).putInt(480).putInt(if (silence) 1 else 0)
                    samples.forEach { packet.putShort(if (silence) 0 else it) }
                    if (!queue.offer(Block(packet.array(), nowNs, routeLabel, isOpus = false))) {
                        overflowDrops.incrementAndGet(); dropped.incrementAndGet()
                    }
                }
                status = "${if (silence) "Microphone muted" else "Microphone streaming"} · $routeLabel · input ${route.id}"
            }
        } catch (error: Exception) {
            if (!stopped) status = "Audio stopped: ${error.message}"
            stopped = true; socket?.close(); sender.interrupt()
        } finally {
            recentPeakNormalized = 0f
            try { opusEncoder?.close() } catch (_: Exception) {}
            try { record?.stop() } catch (_: Exception) {}
            try { record?.release() } catch (_: Exception) {}; recorder = null
        }
    }

    private fun sendLoop() {
        try {
            try { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) } catch (_: Exception) {}
            val opened = DatagramSocket(null); socket = opened
            if (link == null) endpoint.network?.bindSocket(opened)
            opened.sendBufferSize = policy.sendBufferBytes
            if (policy.trafficClass != null) {
                try { opened.trafficClass = policy.trafficClass } catch (_: Exception) {}
            }
            check(link == null || link.hasExclusivePeerRoute(endpoint.address)) { "Selected USB link lost" }
            opened.bind(InetSocketAddress(link?.address, 0)); opened.connect(endpoint.address, endpoint.port)
            var nextLinkCheckNs = 0L
            val redundancy = StaggeredAudioRedundancy()
            val errorBudget = TransientSendErrorBudget(policy.maxConsecutiveSendErrorNs)
            while (!stopped) {
                val block = queue.poll(25, TimeUnit.MILLISECONDS)
                val nowNs = SystemClock.elapsedRealtimeNanos()
                // Full interface enumeration is control work, not per-block work.
                // Match the video sender's cadence, including when audio is idle.
                if (link != null && nowNs >= nextLinkCheckNs) {
                    check(link.hasExclusivePeerRoute(endpoint.address)) { "Selected USB link lost" }
                    nextLinkCheckNs = SystemClock.elapsedRealtimeNanos() + 100_000_000L
                }
                if (block == null) continue
                if (nowNs - block.queuedNs > policy.maxQueuedAgeNs) {
                    expiredDrops.incrementAndGet(); dropped.incrementAndGet()
                    redundancy.clear()
                    continue
                }
                val isMuted = muted
                var payloadToSend = block.packet
                if (block.isOpus) {
                    if (isMuted && payloadToSend.size > CsaoPacketProtocol.HEADER_BYTES) {
                        val header = payloadToSend.copyOf(CsaoPacketProtocol.HEADER_BYTES)
                        header[27] = CsaoPacketProtocol.FLAG_MUTED.toByte()
                        ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).apply {
                            putShort(28, 0)
                            putShort(30, 0)
                            putLong(32, 0L)
                        }
                        payloadToSend = header
                    }
                    redundancy.clear()
                } else if (isMuted) {
                    block.packet.fill(0, 32)
                    ByteBuffer.wrap(block.packet).order(ByteOrder.LITTLE_ENDIAN).putInt(28, 1)
                }
                try {
                    opened.send(DatagramPacket(payloadToSend, payloadToSend.size))
                    sent.incrementAndGet()
                    if (block.isOpus && !isMuted && payloadToSend.size > CsaoPacketProtocol.HEADER_BYTES &&
                        (payloadToSend[27].toInt() and CsaoPacketProtocol.FLAG_HAS_REDUNDANT) != 0) {
                        redundantSent.incrementAndGet()
                    }
                    errorBudget.onSuccess()
                    routedLabel = block.routeLabel
                    lastSentNs = nowNs
                    if (!block.isOpus) {
                        val repeatPacket = redundancy.onSend(block.packet, isMuted, policy.staggeredRedundancy)
                        if (repeatPacket != null) {
                            try {
                                opened.send(DatagramPacket(repeatPacket, repeatPacket.size))
                                redundantSent.incrementAndGet()
                            } catch (_: IOException) {
                                sendErrors.incrementAndGet()
                                redundancy.clear()
                            }
                        }
                    }
                } catch (sendError: IOException) {
                    sendErrors.incrementAndGet()
                    redundancy.clear()
                    if (errorBudget.onFailure(nowNs)) throw sendError
                }
            }
        } catch (error: Exception) {
            if (!stopped) { status = "Audio stopped: ${error.message}"; stopped = true; try { recorder?.stop() } catch (_: Exception) {} }
        } finally { socket?.close(); socket = null }
    }
    override fun close() {
        stopped = true; socket?.close(); sender.interrupt()
        try { recorder?.stop() } catch (_: Exception) {}
        capture.join(1000); sender.join(1000)
        if (capture.isAlive) {
            try { recorder?.release() } catch (_: Exception) {}
            capture.interrupt(); capture.join(1000)
        }
        queue.clear()
        status = if (capture.isAlive || sender.isAlive) "Audio cleanup failed; restart the app" else if (status.startsWith("Audio stopped:")) status else "Microphone stopped · input $inputId"
    }
}
