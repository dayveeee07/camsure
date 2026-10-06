package com.camsure.profiler.audio

import android.content.Context
import android.media.*
import android.os.SystemClock
import com.camsure.profiler.phase4.FixedReceiverEndpoint
import com.camsure.profiler.phase4.UsbNetworkLink
import java.net.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

data class MicrophoneInput(val id: Int, val key: String, val label: String) { override fun toString() = label }

/** Session-owned capture plus bounded sender, independent of the camera worker. */
class MicrophoneStream(context: Context, private val inputId: Int,
    private val endpoint: FixedReceiverEndpoint, private val link: UsbNetworkLink?,
    private val videoSsrc: Long, initiallyMuted: Boolean, musicMode: Boolean = false) : AutoCloseable {
    companion object {
        const val AUTO_INPUT = -1
        const val PHONE_INPUT = -2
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
                    val address = if (android.os.Build.VERSION.SDK_INT >= 28) it.address else ""
                    MicrophoneInput(it.id, "${it.type}|${it.productName}|$address", "${kind(it.type)} · ${it.productName} (${it.id})")
                }.distinctBy { it.id }
    }
    private val manager = context.applicationContext.getSystemService(AudioManager::class.java)
    private val rawSupported = manager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
    private val captureSource = if (!musicMode) MediaRecorder.AudioSource.MIC else if (rawSupported)
        MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION
    private val processing = if (!musicMode) "standard MIC" else if (rawSupported) "music UNPROCESSED" else "music VOICE_RECOGNITION fallback (raw unsupported)"
    private val peakSample = AtomicLong()
    private val nearFullScaleSamples = AtomicLong()
    private data class Block(val packet: ByteArray, val queuedNs: Long)
    private val queue = ArrayBlockingQueue<Block>(10)
    @Volatile private var stopped = false
    @Volatile var muted = initiallyMuted
    @Volatile var status = "Preparing microphone"
        private set
    private val sent = AtomicLong()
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
    fun report() = "$status; processing=$processing; peakSample=${peakSample.get()}/32768 nearFullScaleSamples=${nearFullScaleSamples.get()}; sent=${sent.get()} dropped=${dropped.get()} overflowDrops=${overflowDrops.get()} expiredDrops=${expiredDrops.get()} invalidClockBlocks=${invalidClockBlocks.get()} queue=${queue.size}/10; muted=$muted; captureHz=$measuredSampleRate; lastPtsUs=$latestPtsUs"

    @android.annotation.SuppressLint("MissingPermission")
    private fun captureLoop() {
        var record: AudioRecord? = null
        try {
            val devices = manager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            val input = when (inputId) {
                AUTO_INPUT -> null
                PHONE_INPUT -> devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
                    ?: error("Phone microphone is absent")
                else -> devices.firstOrNull { it.id == inputId && kind(it.type) != null }
                    ?: error("Selected microphone is absent; select an input and restart")
            }
            val min = AudioRecord.getMinBufferSize(48000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            check(min > 0) { "48 kHz mono capture is unavailable" }
            record = AudioRecord.Builder().setAudioSource(captureSource)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(min, 3840)).build()
            recorder = record
            check(record.state == AudioRecord.STATE_INITIALIZED && record.setPreferredDevice(input)) { "Microphone configuration rejected" }
            record.startRecording()
            val samples = ShortArray(480)
            val stamp = AudioTimestamp()
            var frames = 0L; var sequence = 0; var lastPts = -1L
            var firstStampNs = 0L; var firstStampFrames = 0L
            var invalidSinceNs = 0L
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
                frames += count
                val route = record.routedDevice ?: error("Microphone route unavailable")
                check(when (inputId) {
                    AUTO_INPUT -> route.isSource && kind(route.type) != null
                    PHONE_INPUT -> route.type == AudioDeviceInfo.TYPE_BUILTIN_MIC
                    else -> route.id == inputId
                }) { "Selected microphone route changed or is unsupported; audio stopped" }
                if (record.getTimestamp(stamp, AudioTimestamp.TIMEBASE_BOOTTIME) != AudioRecord.SUCCESS) {
                    check(SystemClock.elapsedRealtimeNanos() - began < 2_000_000_000L) { "Capture timestamps unavailable; audio stopped" }
                    continue
                }
                val pts = (stamp.nanoTime + (frames - count - stamp.framePosition) * 1_000_000_000L / 48000) / 1000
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
                val packet = ByteBuffer.allocate(992).order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(0x50415343).putInt(1).putInt(videoSsrc.toInt()).putInt(sequence++)
                    .putLong(pts).putInt(480).putInt(if (silence) 1 else 0)
                samples.forEach { packet.putShort(if (silence) 0 else it) }
                if (!queue.offer(Block(packet.array(), SystemClock.elapsedRealtimeNanos()))) { overflowDrops.incrementAndGet(); dropped.incrementAndGet() }
                status = "${if (silence) "Microphone muted" else "Microphone streaming"} · ${kind(route.type)} · input ${route.id}"
            }
        } catch (error: Exception) {
            if (!stopped) status = "Audio stopped: ${error.message}"
            stopped = true; socket?.close(); sender.interrupt()
        } finally {
            try { record?.stop() } catch (_: Exception) {}
            try { record?.release() } catch (_: Exception) {}; recorder = null
        }
    }
    private fun sendLoop() {
        try {
            val opened = DatagramSocket(null); socket = opened
            opened.sendBufferSize = 16 * 1024
            check(link == null || link.hasExclusivePeerRoute(endpoint.address)) { "Selected USB link lost" }
            opened.bind(InetSocketAddress(link?.address, 0)); opened.connect(endpoint.address, endpoint.port)
            var nextLinkCheckNs = 0L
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
                if (SystemClock.elapsedRealtimeNanos() - block.queuedNs > 100_000_000) { expiredDrops.incrementAndGet(); dropped.incrementAndGet(); continue }
                if (muted) { block.packet.fill(0, 32); ByteBuffer.wrap(block.packet).order(ByteOrder.LITTLE_ENDIAN).putInt(28, 1) }
                opened.send(DatagramPacket(block.packet, block.packet.size)); sent.incrementAndGet()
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
