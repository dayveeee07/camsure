package com.camsure.profiler.audio

import android.annotation.TargetApi
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class EncodedOpusFrame(val ptsUs: Long, val payload: ByteArray)

/** Synchronous MediaCodec Opus encoder wrapper (API 29+, 48 kHz mono/stereo, 20 ms frames). */
@TargetApi(Build.VERSION_CODES.Q)
internal class OpusAudioEncoder(val channels: Int) : AutoCloseable {
    private val codec: MediaCodec
    private var closed = false

    init {
        require(channels == 1 || channels == 2) { "Opus channels must be 1 or 2" }
        val bitrate = if (channels == 2) 96_000 else 64_000
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, 48_000, channels).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }
        val created = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        try {
            created.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            created.start()
        } catch (error: Exception) {
            try { created.release() } catch (_: Exception) {}
            throw error
        }
        codec = created
    }

    fun encodeFrame(pcmSamples: ShortArray, sampleCount: Int, ptsUs: Long): List<EncodedOpusFrame> {
        if (closed) return emptyList()
        val inputIndex = codec.dequeueInputBuffer(10_000)
        if (inputIndex >= 0) {
            val input = codec.getInputBuffer(inputIndex)
            if (input != null) {
                input.clear()
                input.order(ByteOrder.LITTLE_ENDIAN)
                val limit = minOf(sampleCount, pcmSamples.size)
                for (i in 0 until limit) input.putShort(pcmSamples[i])
                codec.queueInputBuffer(inputIndex, 0, limit * 2, ptsUs, 0)
            } else {
                codec.queueInputBuffer(inputIndex, 0, 0, ptsUs, 0)
            }
        }
        val frames = ArrayList<EncodedOpusFrame>(2)
        val info = MediaCodec.BufferInfo()
        var timeoutUs = 2_000L
        while (true) {
            val outIndex = codec.dequeueOutputBuffer(info, timeoutUs)
            timeoutUs = 0L
            if (outIndex >= 0) {
                try {
                    val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    val outBuf: ByteBuffer? = codec.getOutputBuffer(outIndex)
                    if (!isConfig && outBuf != null && info.size in 1..CsaoPacketProtocol.MAX_OPUS_PAYLOAD_BYTES) {
                        val copy = ByteArray(info.size)
                        outBuf.position(info.offset)
                        outBuf.limit(info.offset + info.size)
                        outBuf.get(copy)
                        frames += EncodedOpusFrame(info.presentationTimeUs, copy)
                    }
                } finally {
                    codec.releaseOutputBuffer(outIndex, false)
                }
            } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                continue
            } else {
                break
            }
        }
        return frames
    }

    override fun close() {
        if (closed) return
        closed = true
        try { codec.stop() } catch (_: Exception) {}
        try { codec.release() } catch (_: Exception) {}
    }
}
