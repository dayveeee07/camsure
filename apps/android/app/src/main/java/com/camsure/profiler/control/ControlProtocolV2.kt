package com.camsure.profiler.control

import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

data class PhoneHealthTelemetry(
    val batteryPercent: Int = -1,
    val charging: Boolean = false,
    val batteryTempC: Float = -1f,
    val thermalLevel: Int = -1,
    val fps: Float = 0f,
    val bitrateKbps: Int = 0,
    val lens: String = ""
)

data class RemoteLensOption(val key: String, val label: String)

data class ControlFrameV2(
    val type: Int,
    val ssrc: Long,
    val fields: Map<String, String>
)

/**
 * Bounded framed v1 control/tally/telemetry protocol ("CSC2") multiplexed on the existing
 * TCP media port alongside legacy 64-byte "CSZ1" zoom frames.
 */
object ControlProtocolV2 {
    const val MAGIC = 0x43534332 // "CSC2"
    const val VERSION = 1
    const val HEADER_SIZE = 16
    const val MAX_PAYLOAD = 1024

    const val TYPE_HELLO = 1
    const val TYPE_STATUS = 2
    const val TYPE_COMMAND = 3
    const val TYPE_ACK = 4
    const val TYPE_POLL = 5

    const val TALLY_UNKNOWN = -1
    const val TALLY_IDLE = 0
    const val TALLY_PREVIEW = 1
    const val TALLY_PROGRAM = 2

    fun sanitizeValue(raw: String, maxBytes: Int): String {
        if (maxBytes <= 0 || raw.isEmpty()) return ""
        val clean = buildString(raw.length) {
            for (ch in raw) {
                if (ch == '\r' || ch == '\n' || ch == '=' || ch.code < 0x20 || ch.code == 0x7f) continue
                append(ch)
            }
        }.trim()
        val utf8 = clean.toByteArray(Charsets.UTF_8)
        if (utf8.size <= maxBytes) return clean
        var end = clean.length
        while (end > 0 && clean.substring(0, end).toByteArray(Charsets.UTF_8).size > maxBytes) {
            end--
        }
        return clean.substring(0, end)
    }

    private fun sanitizeToken(raw: String, maxBytes: Int): String =
        sanitizeValue(raw.replace('|', ' ').replace(';', ' '), maxBytes)

    fun encodePayload(fields: Map<String, String>): ByteArray {
        val sb = StringBuilder()
        for ((key, value) in fields) {
            require(key.isNotEmpty() && key.all { it in 'a'..'z' || it in '0'..'9' || it == '_' }) {
                "Invalid CSC2 key: $key"
            }
            val clean = sanitizeValue(value, MAX_PAYLOAD)
            sb.append(key).append('=').append(clean).append('\n')
        }
        val bytes = sb.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_PAYLOAD) { "CSC2 payload exceeds $MAX_PAYLOAD bytes (${bytes.size})" }
        return bytes
    }

    fun decodePayload(bytes: ByteArray): Map<String, String> {
        require(bytes.size <= MAX_PAYLOAD) { "CSC2 payload too large" }
        val result = LinkedHashMap<String, String>()
        val text = String(bytes, Charsets.UTF_8)
        for (line in text.split('\n')) {
            if (line.isEmpty()) continue
            val eq = line.indexOf('=')
            require(eq > 0) { "Malformed CSC2 line" }
            val key = line.substring(0, eq)
            require(key.all { it in 'a'..'z' || it in '0'..'9' || it == '_' }) { "Invalid CSC2 key" }
            result[key] = line.substring(eq + 1)
        }
        return result
    }

    fun encodeFrame(type: Int, ssrc: Long, fields: Map<String, String>): ByteArray {
        require(type in TYPE_HELLO..TYPE_POLL) { "Invalid CSC2 message type: $type" }
        val payload = encodePayload(fields)
        return ByteBuffer.allocate(HEADER_SIZE + payload.size).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(MAGIC)
            putShort(VERSION.toShort())
            putShort(type.toShort())
            putInt(ssrc.toInt())
            putInt(payload.size)
            put(payload)
        }.array()
    }

    fun decodeFrame(bytes: ByteArray): ControlFrameV2 {
        require(bytes.size >= HEADER_SIZE) { "Truncated CSC2 header" }
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        require(b.int == MAGIC) { "Invalid CSC2 magic" }
        val version = b.short.toInt() and 0xffff
        val type = b.short.toInt() and 0xffff
        val ssrc = b.int.toLong() and 0xffffffffL
        val length = b.int
        require(version == VERSION && type in TYPE_HELLO..TYPE_POLL && length in 0..MAX_PAYLOAD) {
            "Invalid CSC2 header fields"
        }
        require(bytes.size == HEADER_SIZE + length) { "CSC2 frame length mismatch" }
        val payload = ByteArray(length)
        b.get(payload)
        return ControlFrameV2(type, ssrc, decodePayload(payload))
    }

    fun readFrame(input: DataInputStream): ControlFrameV2 {
        val header = ByteArray(HEADER_SIZE)
        input.readFully(header)
        val b = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)
        require(b.int == MAGIC) { "Invalid CSC2 magic" }
        val version = b.short.toInt() and 0xffff
        val type = b.short.toInt() and 0xffff
        val ssrc = b.int.toLong() and 0xffffffffL
        val length = b.int
        require(version == VERSION && type in TYPE_HELLO..TYPE_POLL && length in 0..MAX_PAYLOAD) {
            "Invalid CSC2 header fields"
        }
        val payload = ByteArray(length)
        input.readFully(payload)
        return ControlFrameV2(type, ssrc, decodePayload(payload))
    }

    fun statusFields(zoom: ZoomMessage, health: PhoneHealthTelemetry, statusOverride: Int? = null): Map<String, String> {
        val map = LinkedHashMap<String, String>(20)
        map["nonce"] = zoom.nonce.toULong().toString()
        map["req"] = zoom.request.toString()
        map["zmin"] = String.format(Locale.US, "%.4f", zoom.minimum)
        map["zmax"] = String.format(Locale.US, "%.4f", zoom.maximum)
        map["zreq"] = String.format(Locale.US, "%.4f", zoom.requested)
        map["zsub"] = String.format(Locale.US, "%.4f", zoom.submitted)
        map["zrep"] = if (zoom.reported.isNaN()) "nan" else String.format(Locale.US, "%.4f", zoom.reported)
        map["zst"] = (statusOverride ?: zoom.status).toString()
        map["bat"] = health.batteryPercent.coerceIn(-1, 100).toString()
        map["chg"] = if (health.charging) "1" else "0"
        map["temp"] = if (health.batteryTempC.isFinite() && health.batteryTempC >= 0f)
            String.format(Locale.US, "%.1f", health.batteryTempC) else "-1"
        map["therm"] = health.thermalLevel.coerceIn(-1, 4).toString()
        map["fps"] = if (health.fps.isFinite() && health.fps >= 0f)
            String.format(Locale.US, "%.1f", health.fps) else "0.0"
        map["kbps"] = health.bitrateKbps.coerceAtLeast(0).toString()
        val cleanLens = sanitizeValue(health.lens, 32)
        if (cleanLens.isNotEmpty()) map["lens"] = cleanLens
        return map
    }

    fun controlFields(
        controls: CameraControls,
        screenSaverLevel: Int,
        currentRouteKey: String,
        lensOptions: List<RemoteLensOption>
    ): Map<String, String> {
        val map = LinkedHashMap<String, String>(40)
        val value = controls.requested
        map["caf"] = if (controls.autofocus) "1" else "0"
        map["cflock"] = if (controls.focusLock) "1" else "0"
        map["cfmax"] = controls.maximumFocus?.let { String.format(Locale.US, "%.2f", it) } ?: "0"
        controls.exposureRange?.let { evRange ->
            map["cevmin"] = evRange.lower.toString()
            map["cevmax"] = evRange.upper.toString()
            map["cevstep"] = String.format(Locale.US, "%.4f", controls.exposureStep)
        }
        map["caelock"] = if (controls.aeLock) "1" else "0"
        controls.manualExposure?.let { me ->
            map["cme"] = "1"
            map["cisomin"] = me.isoMin.toString()
            map["cisomax"] = me.isoMax.toString()
            map["ctmin"] = me.timeMinNs.toString()
            map["ctmax"] = me.timeMaxNs.toString()
        } ?: run { map["cme"] = "0" }
        map["cawblock"] = if (controls.awbLock) "1" else "0"
        val wbIds = controls.wb.presets.map { it.id } + if (controls.wb.manualKelvin) listOf(WhiteBalanceMode.MANUAL.id) else emptyList()
        if (wbIds.isNotEmpty()) map["cwbm"] = wbIds.joinToString(",")
        map["cois"] = if (controls.opticalStabilizationSupported) "1" else "0"
        map["ceis"] = if (controls.videoStabilizationSupported) "1" else "0"
        if (controls.antiBandingModes.isNotEmpty()) map["cab"] = controls.antiBandingModes.joinToString(",") { it.id }
        map["ctorch"] = if (controls.torch) "1" else "0"
        map["czsm"] = "1"

        if (lensOptions.isNotEmpty()) {
            val encodedLenses = buildString {
                for (option in lensOptions) {
                    val entry = "${sanitizeToken(option.key, 16)}|${sanitizeToken(option.label, 24)}"
                    val sep = if (isEmpty()) "" else ";"
                    if ((length + sep.length + entry.length) > 160) break
                    append(sep).append(entry)
                }
            }
            if (encodedLenses.isNotEmpty()) map["clens"] = encodedLenses
        }

        map["flk"] = if (value.focusLocked) "1" else "0"
        map["fdist"] = value.focusDistance?.let { String.format(Locale.US, "%.2f", it) } ?: "-1"
        map["ev"] = value.exposure.toString()
        map["ael"] = if (value.aeLock) "1" else "0"
        map["em"] = if (value.exposureMode == ExposureMode.MANUAL) "1" else "0"
        value.iso?.let { map["iso"] = it.toString() }
        value.exposureTimeNs?.let { map["sh"] = it.toString() }
        map["wbm"] = value.wbMode.id
        map["wbk"] = value.wbKelvin.toString()
        map["awbl"] = if (value.awbLock) "1" else "0"
        map["ois"] = value.opticalStabilization.id
        map["eis"] = value.videoStabilization.id
        map["ab"] = value.antiBanding.id
        map["torch"] = if (value.torch) "1" else "0"
        map["dim"] = screenSaverLevel.coerceIn(0, 2).toString()
        val cleanKey = sanitizeToken(currentRouteKey, 24)
        if (cleanKey.isNotEmpty()) map["clkey"] = cleanKey
        return map
    }

    fun applyRemoteControlCommand(cmd: String, value: String, controls: CameraControls): CameraControlValues? {
        val current = controls.requested
        val updated = when (cmd) {
            "af_trigger" -> {
                if (!controls.autofocus) return null
                current.copy(focusDistance = null, focusLocked = false)
            }
            "focus_lock" -> {
                if (!controls.focusLock) return null
                val lock = when (value) { "1" -> true; "0" -> false; else -> return null }
                current.copy(focusDistance = null, focusLocked = lock)
            }
            "focus_dist" -> {
                if (value == "auto") {
                    if (!controls.autofocus && controls.maximumFocus == null) return null
                    current.copy(focusDistance = null, focusLocked = false)
                } else {
                    val max = controls.maximumFocus ?: return null
                    val diopters = value.toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
                    current.copy(focusDistance = diopters.coerceIn(0f, max), focusLocked = false)
                }
            }
            "ev" -> {
                val range = controls.exposureRange ?: return null
                val ev = value.toIntOrNull() ?: return null
                controls.mode(ExposureMode.AUTO).copy(exposure = range.clamp(ev))
            }
            "ae_lock" -> {
                if (!controls.aeLock) return null
                val lock = when (value) { "1" -> true; "0" -> false; else -> return null }
                controls.mode(ExposureMode.AUTO).copy(aeLock = lock)
            }
            "exp_mode" -> {
                if (controls.manualExposure == null) return null
                val target = when (value) {
                    "manual" -> ExposureMode.MANUAL
                    "auto" -> ExposureMode.AUTO
                    else -> return null
                }
                controls.mode(target)
            }
            "iso" -> {
                val cap = controls.manualExposure ?: return null
                val iso = value.toIntOrNull() ?: return null
                controls.mode(ExposureMode.MANUAL).copy(iso = cap.iso(iso))
            }
            "shutter_ns" -> {
                val cap = controls.manualExposure ?: return null
                val ns = value.toLongOrNull() ?: return null
                controls.mode(ExposureMode.MANUAL).copy(exposureTimeNs = cap.time(ns))
            }
            "awb_lock" -> {
                if (!controls.awbLock) return null
                val lock = when (value) { "1" -> true; "0" -> false; else -> return null }
                current.copy(wbMode = WhiteBalanceMode.AUTO, awbLock = lock)
            }
            "wb_mode" -> {
                val mode = WhiteBalanceMode.entries.firstOrNull { it.id == value } ?: return null
                val supported = if (mode == WhiteBalanceMode.MANUAL) controls.wb.manualKelvin else controls.wb.presets.contains(mode)
                if (!supported) return null
                current.copy(wbMode = mode)
            }
            "wb_kelvin" -> {
                if (!controls.wb.manualKelvin) return null
                val kelvin = value.toIntOrNull() ?: return null
                current.copy(wbMode = WhiteBalanceMode.MANUAL, wbKelvin = WhiteBalance.snapKelvin(kelvin))
            }
            "ois" -> {
                if (!controls.opticalStabilizationSupported) return null
                val choice = StabilizationChoice.entries.firstOrNull { it.id == value } ?: return null
                current.copy(opticalStabilization = choice)
            }
            "eis" -> {
                if (!controls.videoStabilizationSupported) return null
                val choice = StabilizationChoice.entries.firstOrNull { it.id == value } ?: return null
                current.copy(videoStabilization = choice)
            }
            "antibanding" -> {
                val mode = AntiBandingMode.entries.firstOrNull { it.id == value } ?: return null
                if (!controls.antiBandingModes.contains(mode)) return null
                current.copy(antiBanding = mode)
            }
            "torch" -> {
                if (!controls.torch) return null
                val on = when (value) { "1" -> true; "0" -> false; else -> return null }
                current.copy(torch = on)
            }
            else -> return null
        }
        return controls.validate(updated)
    }
}
