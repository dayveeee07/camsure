import XCTest
@testable import CamSure

final class ProtocolTests: XCTestCase {
    func testWirelessSlotProtocolRoundTrip() {
        let slotId = "0123456789abcdef0123456789abcdef"
        XCTAssertTrue(WirelessSlotProtocol.validId(slotId))
        XCTAssertFalse(WirelessSlotProtocol.validId("012345"))

        let req = WirelessSlotProtocol.request(
            operation: WirelessSlotProtocol.opAcquire,
            slotId: slotId,
            token: [UInt8](repeating: 0xAB, count: 16),
            installId: UUID(),
            ssrc: 0x1234_5678
        )
        XCTAssertEqual(req.count, 96)
        XCTAssertEqual(Array(req[0..<4]), Array("CSWS".utf8))

        var reply = req
        reply[5] = req[5] | 0x80
        reply[6] = UInt8(WirelessSlotProtocol.statusGranted)
        reply[7] = 0
        XCTAssertEqual(WirelessSlotProtocol.responseStatus(reply: reply, request: req), WirelessSlotProtocol.statusGranted)

        reply[7] = 1
        XCTAssertNil(WirelessSlotProtocol.responseStatus(reply: reply, request: req))
    }

    func testKeyframeFeedbackProtocol() {
        let encoded = KeyframeFeedbackProtocol.encode(ssrc: 0xCAFE_BABE, sequence: 7, reason: KeyframeFeedbackProtocol.reasonDecoderReset)
        XCTAssertEqual(encoded.count, 24)
        let decoded = KeyframeFeedbackProtocol.decode(encoded)
        XCTAssertEqual(decoded, KeyframeRequest(reason: 2, ssrc: 0xCAFE_BABE, sequence: 7))

        var bad = encoded
        bad[0] = 0
        XCTAssertNil(KeyframeFeedbackProtocol.decode(bad))
    }

    func testNackFeedbackProtocol() {
        let encoded = NackFeedbackProtocol.encode(
            ssrc: 0x1122_3344,
            feedbackSeq: 42,
            missingSequences: [100, 102, 105, 116],
            lossPermille: 125,
            jitterUs: 3200
        )
        XCTAssertEqual(encoded.count, 24)
        let decoded = NackFeedbackProtocol.decode(encoded)
        XCTAssertEqual(decoded?.missingSequences, [100, 102, 105, 116])
        XCTAssertEqual(decoded?.lossPermille, 125)
        XCTAssertEqual(decoded?.jitterUs, 3200)
        XCTAssertEqual(decoded?.ssrc, 0x1122_3344)
    }

    func testZoomMessageRoundTrip() {
        let original = ZoomMessage(
            type: 4,
            ssrc: 0xDEAD_BEEF,
            request: 9,
            nonce: 123_456_789,
            minimum: 0.5,
            maximum: 10.0,
            requested: 2.5,
            submitted: 2.5,
            reported: 2.48,
            status: 0
        )
        let encoded = original.encode()
        XCTAssertEqual(encoded.count, 64)
        XCTAssertEqual(ZoomMessage.decode(encoded), original)
    }

    func testControlProtocolV2RoundTripAndCrewCue() {
        let frame = ControlProtocolV2.encodeFrame(
            type: ControlProtocolV2.typeHello,
            ssrc: 77,
            fields: ["nonce": "99", "bat": "84", "lens": "Wide=1\n2"]
        )
        XCTAssertNotNil(frame)
        let decoded = ControlProtocolV2.decodeFrame(frame!)
        XCTAssertEqual(decoded?.type, ControlProtocolV2.typeHello)
        XCTAssertEqual(decoded?.ssrc, 77)
        XCTAssertEqual(decoded?.fields["bat"], "84")
        XCTAssertEqual(decoded?.fields["lens"], "Wide12")

        let cue = ShotCue.decode("5|next|Tight on speaker")
        XCTAssertEqual(cue?.id, 5)
        XCTAssertEqual(cue?.timing, .nextShot)
        XCTAssertEqual(cue?.text, "Tight on speaker")
    }

    func testCsapAndCsaoAudioProtocols() {
        let pcm = CsapPacketProtocol.encode(
            videoSsrc: 12,
            sequence: 3,
            ptsUs: 10_000,
            muted: false,
            samples: [Int16](repeating: 1000, count: 480)
        )
        XCTAssertEqual(pcm.count, 992)
        XCTAssertEqual(BinaryCoding.readLE32(pcm, at: 0), CsapPacketProtocol.magic)

        let csaoBytes = CsaoPacketProtocol.encode(
            videoSsrc: 12,
            sequence: 4,
            ptsUs: 40_000,
            channels: 1,
            muted: false,
            primaryPayload: [1, 2, 3, 4],
            redundantPayload: [9, 8],
            redundantPtsUs: 20_000
        )
        XCTAssertNotNil(csaoBytes)
        let decoded = CsaoPacketProtocol.decode(csaoBytes!)
        XCTAssertEqual(decoded?.primaryPayload, [1, 2, 3, 4])
        XCTAssertEqual(decoded?.redundantPayload, [9, 8])
        XCTAssertEqual(decoded?.redundantPtsUs, 20_000)
    }

    func testH264AndHevcFragmentation() {
        var h264Chunks: [(Int, Bool)] = []
        let bigH264 = [UInt8](repeating: 0x65, count: 3000)
        H264RtpPacketizer.packetizeNal(bigH264, payloadCapacity: 1168, finalNal: true) { payload, marker, _ in
            XCTAssertLessThanOrEqual(payload.count, 1168)
            XCTAssertEqual(payload[0] & 0x1f, 28) // FU-A
            h264Chunks.append((payload.count, marker))
        }
        XCTAssertGreaterThan(h264Chunks.count, 2)
        XCTAssertTrue(h264Chunks.last?.1 == true)

        var hevcChunks: [(Int, Bool)] = []
        var bigHevc = [UInt8](repeating: 0x11, count: 3000)
        bigHevc[0] = (19 << 1) // IDR_W_RADL
        bigHevc[1] = 0x01
        HevcRtpPacketizer.packetizeNal(bigHevc, payloadCapacity: 1168, finalNal: true) { payload, marker, _ in
            XCTAssertLessThanOrEqual(payload.count, 1168)
            XCTAssertEqual((payload[0] >> 1) & 0x3f, 49) // HEVC FU
            hevcChunks.append((payload.count, marker))
        }
        XCTAssertGreaterThan(hevcChunks.count, 2)
        XCTAssertTrue(hevcChunks.last?.1 == true)
    }

    func testRemoteCommandValidation() {
        var caps = CameraControlCapabilities()
        caps.manualExposureSupported = true
        caps.isoMin = 50
        caps.isoMax = 1600
        caps.wbManualKelvin = true
        caps.torchSupported = true
        let initial = CameraControlValues()
        let updated = ControlProtocolV2.applyRemoteCommand(cmd: "iso", value: "9999", capabilities: caps, current: initial)
        XCTAssertEqual(updated?.iso, 1600)
        XCTAssertEqual(updated?.exposureMode, .manual)
        XCTAssertNil(ControlProtocolV2.applyRemoteCommand(cmd: "ois", value: "on", capabilities: caps, current: initial))
    }
}
