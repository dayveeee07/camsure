package com.camsure.profiler.control

import com.camsure.profiler.phase4.FixedReceiverEndpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class ControlProtocolV2Test {
    @Test
    fun crewRepliesFollowTheDisplayedCueAndSession() {
        val snapshots = mutableListOf<CrewSnapshot>()
        val messages = CrewMessages { snapshots.add(it) }
        val cue = ShotCue.decode("7|next|Choir · wide")
        assertEquals(ShotCue(7, CueTiming.NEXT_SHOT, "Choir · wide"), cue)
        assertEquals(ShotCue(8, CueTiming.MOVE_NOW, "Pulpit"), ShotCue.decode("8|now|Pulpit"))
        assertEquals(ShotCue(9, CueTiming.INSTRUCTION, "Hold shot"), ShotCue.decode("9|cue|Hold shot"))
        assertNull(ShotCue.decode("7|later|Choir"))
        messages.update(100L, cue)
        val displayed = snapshots.last()
        assertTrue(messages.reply(displayed, CameraReply.READY))
        messages.update(100L, cue)
        assertEquals("7", messages.statusFields()["cue_seen"])
        assertEquals("7", messages.statusFields()["cue_reply_to"])
        assertEquals("ready", messages.statusFields()["cue_reply"])

        messages.update(100L, ShotCue.decode("8|now|Pulpit"))
        assertFalse(messages.reply(displayed, CameraReply.CANT_GET_SHOT))
        assertNull(messages.statusFields()["cue_reply"])
        messages.update(0L, null)
        assertFalse(messages.reply(snapshots.last(), CameraReply.NEED_HELP))
        messages.update(200L, null)
        assertFalse(messages.reply(displayed, CameraReply.READY))
        assertTrue(messages.reply(snapshots.last(), CameraReply.NEED_HELP))
        assertEquals("0", messages.statusFields()["cue_reply_to"])
        assertEquals("help", messages.statusFields()["cue_reply"])
    }

    @Test
    fun controlNonceUsesUnsignedDecimalOnTheWire() {
        val zoom = ZoomMessage(2, 99L, 0L, -1L, 1f, 4f, 1f, 1f, 1f, 0)
        assertEquals("18446744073709551615", ControlProtocolV2.statusFields(zoom, PhoneHealthTelemetry())["nonce"])
    }

    @Test
    fun roundTripEncodeDecodeAndReadStream() {
        val zoom = ZoomMessage(
            type = 2,
            ssrc = 0x12345678L,
            request = 9L,
            nonce = 0x0102030405060708L,
            minimum = 0.5f,
            maximum = 8.0f,
            requested = 2.25f,
            submitted = 2.25f,
            reported = 2.25f,
            status = 0
        )
        val health = PhoneHealthTelemetry(
            batteryPercent = 84,
            charging = true,
            batteryTempC = 34.5f,
            thermalLevel = 1,
            fps = 30.0f,
            bitrateKbps = 8100,
            lens = "24 mm"
        )
        val fields = ControlProtocolV2.statusFields(zoom, health)
        val encoded = ControlProtocolV2.encodeFrame(ControlProtocolV2.TYPE_STATUS, zoom.ssrc, fields)
        val decoded = ControlProtocolV2.decodeFrame(encoded)
        assertEquals(ControlProtocolV2.TYPE_STATUS, decoded.type)
        assertEquals(0x12345678L, decoded.ssrc)
        assertEquals("84", decoded.fields["bat"])
        assertEquals("1", decoded.fields["chg"])
        assertEquals("34.5", decoded.fields["temp"])
        assertEquals("1", decoded.fields["therm"])
        assertEquals("30.0", decoded.fields["fps"])
        assertEquals("8100", decoded.fields["kbps"])
        assertEquals("24 mm", decoded.fields["lens"])

        val streamed = ControlProtocolV2.readFrame(DataInputStream(ByteArrayInputStream(encoded)))
        assertEquals(decoded, streamed)
    }

    @Test
    fun sanitizesValuesAndEnforcesBounds() {
        assertEquals("Cam 1 Main", ControlProtocolV2.sanitizeValue("Cam= 1\r\n Main\t", 32))
        val longUtf8 = "é".repeat(30)
        val clamped = ControlProtocolV2.sanitizeValue(longUtf8, 16)
        assertTrue(clamped.toByteArray(Charsets.UTF_8).size <= 16)
    }

    @Test
    fun controlFieldsStayWithinMaxPayloadAndGateUnsupportedCommands() {
        val controls = CameraControls(null, CameraControlValues())
        val lenses = (0..10).map { RemoteLensOption("$it:", "Lens $it Wide Angle 24mm") }
        val fields = ControlProtocolV2.controlFields(controls, 2, "0:", lenses)
        assertEquals("2", fields["dim"])
        assertEquals("0:", fields["clkey"])
        assertEquals("1", fields["czsm"])
        assertTrue((fields["clens"]?.length ?: 0) <= 160)

        val zoom = ZoomMessage(2, 99L, 0L, 55L, 1f, 4f, 1f, 1f, 1f, 0)
        val combined = LinkedHashMap<String, String>(
            ControlProtocolV2.statusFields(zoom, PhoneHealthTelemetry(batteryPercent = 90, lens = "24 mm"))
        ).apply { putAll(fields) }
        val frame = ControlProtocolV2.encodeFrame(ControlProtocolV2.TYPE_STATUS, 99L, combined)
        assertTrue(frame.size <= ControlProtocolV2.HEADER_SIZE + ControlProtocolV2.MAX_PAYLOAD)

        // Unsupported capabilities on null CameraCharacteristics must fail closed.
        assertNull(ControlProtocolV2.applyRemoteControlCommand("af_trigger", "1", controls))
        assertNull(ControlProtocolV2.applyRemoteControlCommand("wb_kelvin", "4200", controls))
        assertNull(ControlProtocolV2.applyRemoteControlCommand("exp_mode", "manual", controls))
        assertNull(ControlProtocolV2.applyRemoteControlCommand("torch", "1", controls))
        assertNull(ControlProtocolV2.applyRemoteControlCommand("unknown_cmd", "1", controls))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsOversizedPayload() {
        ControlProtocolV2.encodeFrame(
            ControlProtocolV2.TYPE_STATUS,
            1L,
            mapOf("lens" to "a".repeat(ControlProtocolV2.MAX_PAYLOAD + 1))
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBadMagic() {
        val bytes = ControlProtocolV2.encodeFrame(ControlProtocolV2.TYPE_HELLO, 1L, mapOf("nonce" to "5"))
        bytes[0] = 'X'.code.toByte()
        ControlProtocolV2.decodeFrame(bytes)
    }

    @Test
    fun recoversCsc2AfterEarlyCloseAndRejectedCsz1Fallback() {
        val ssrc = 0x11223344L
        val serverError = AtomicReference<Throwable?>(null)
        val gotTally = CountDownLatch(1)
        val gotStatusReply = CountDownLatch(1)
        val server = ServerSocket(0, 4, InetAddress.getLoopbackAddress())
        val serverThread = Thread {
            try {
                // 1. Simulate early CSC2 close before receiver is ready.
                server.accept().use { s ->
                    val hello = ControlProtocolV2.readFrame(DataInputStream(s.getInputStream()))
                    assertEquals(ControlProtocolV2.TYPE_HELLO, hello.type)
                }
                // 2. Reject immediate CSZ1 fallback without answering.
                server.accept().use { s ->
                    val legacy = ByteArray(64)
                    DataInputStream(s.getInputStream()).readFully(legacy)
                    assertEquals(1, ZoomMessage.decode(legacy).type)
                }
                // 3. Accept subsequent CSC2 retry and deliver On Air + crew_ui=1.
                server.accept().use { s ->
                    val input = DataInputStream(s.getInputStream())
                    val hello = ControlProtocolV2.readFrame(input)
                    assertEquals(ControlProtocolV2.TYPE_HELLO, hello.type)
                    val nonce = hello.fields["nonce"]!!
                    s.getOutputStream().write(
                        ControlProtocolV2.encodeFrame(
                            ControlProtocolV2.TYPE_POLL,
                            ssrc,
                            mapOf(
                                "nonce" to nonce,
                                "req" to "0",
                                "tally" to ControlProtocolV2.TALLY_PROGRAM.toString(),
                                "idseq" to "0",
                                "crew_ui" to "1"
                            )
                        )
                    )
                    val status = ControlProtocolV2.readFrame(input)
                    assertEquals(ControlProtocolV2.TYPE_STATUS, status.type)
                    assertEquals("1", status.fields["crew_v"])
                    gotStatusReply.countDown()
                }
            } catch (t: Throwable) {
                serverError.set(t)
            }
        }.apply { isDaemon = true; start() }

        val client = RemoteZoomClient(
            endpoint = FixedReceiverEndpoint(InetAddress.getLoopbackAddress(), server.localPort),
            link = null,
            ssrc = ssrc,
            state = { type, reqId, nonce -> ZoomMessage(type, ssrc, reqId, nonce, 1f, 4f, 1f, 1f, 1f, 0) },
            apply = { _, _, done -> done(true) },
            onTallyChanged = { tally -> if (tally == ControlProtocolV2.TALLY_PROGRAM) gotTally.countDown() }
        )
        try {
            assertTrue("Expected RemoteZoomClient to recover CSC2 and receive On Air tally", gotTally.await(5, TimeUnit.SECONDS))
            assertTrue("Expected CSC2 TYPE_STATUS reply", gotStatusReply.await(5, TimeUnit.SECONDS))
            assertNull(serverError.get())
        } finally {
            client.close()
            server.close()
            serverThread.join(1000)
        }
    }
}
