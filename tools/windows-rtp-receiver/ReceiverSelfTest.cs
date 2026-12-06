using System.Buffers.Binary;
using System.Diagnostics;

internal static class ReceiverSelfTest
{
    private sealed class Sink : IEncodedVideoSink
    {
        public List<EncodedVideoAccessUnit> Units { get; } = [];
        public void Submit(EncodedVideoAccessUnit unit) => Units.Add(unit);
    }
    internal static byte[] Packet(ushort sequence, uint timestamp, long pts, byte[] nal, bool marker, bool key, uint stream = 9, byte payloadType = 96)
    {
        var packet = new byte[36 + nal.Length]; packet[0] = 0x90; packet[1] = (byte)(payloadType | (marker ? 128 : 0));
        BinaryPrimitives.WriteUInt16BigEndian(packet.AsSpan(2), sequence);
        BinaryPrimitives.WriteUInt32BigEndian(packet.AsSpan(4), timestamp);
        BinaryPrimitives.WriteUInt32BigEndian(packet.AsSpan(8), stream);
        BinaryPrimitives.WriteUInt16BigEndian(packet.AsSpan(12), 0xbede);
        BinaryPrimitives.WriteUInt16BigEndian(packet.AsSpan(14), 5);
        packet[16] = 0x17; BinaryPrimitives.WriteInt64BigEndian(packet.AsSpan(17), pts);
        packet[25] = 0x23; packet[30] = 0x30; packet[31] = (byte)(key ? 3 : 0);
        nal.CopyTo(packet, 36); return packet;
    }
    internal static byte[] HevcPacket(ushort sequence, uint timestamp, long pts, byte[] nal, bool marker, bool key, uint stream = 9) =>
        Packet(sequence, timestamp, pts, nal, marker, key, stream, payloadType: 97);
    public static int Run()
    {
        UsbNetworkSelfTest.Run();
        PcmAudioSelfTest.Run();
        ZoomControlSelfTest.Run();
        WirelessSlotSelfTest.Run();
        var pcm = ReplayTest.AudioPacket(9, 0, 123456);
        var audio = PcmAudioPipe.Parse(pcm, pcm.Length, 9, 42, Stopwatch.GetTimestamp());
        Require(audio is not null && audio.Session == 42 && audio.Pts == 123456 && audio.Samples.Length == 960, "PCM exact timestamp/epoch");
        pcm[32] = 99;
        Require(audio!.Samples[0] == 0, "PCM owned buffer");
        Require(PcmAudioPipe.Parse(pcm, pcm.Length, 10, 42, 0) is null && PcmAudioPipe.Parse(pcm, 991, 9, 42, 0) is null, "PCM source/length isolation");
        pcm[28] = 2;
        Require(PcmAudioPipe.Parse(pcm, 992, 9, 42, 0) is null, "PCM reserved flag rejection");
        Console.WriteLine("PASS: PCM exact PTS/epoch, owned storage, wrong-source/truncated/flag rejection.");
        var sink = new Sink(); var receiver = new RtpH264Receiver(sink);
        void Send(ushort sequence, uint timestamp, long pts, byte[] nal, bool marker, bool key, uint stream = 9)
        {
            var packet = Packet(sequence, timestamp, pts, nal, marker, key, stream);
            receiver.Process(packet, packet.Length, Stopwatch.GetTimestamp());
            Array.Fill(packet, (byte)0); // publication must survive receive-buffer reuse
        }
        void Require(bool condition, string message) { if (!condition) throw new InvalidOperationException(message); }
        Send(1, 0, 1_000_000, [0x67, 0x11], false, true);
        Send(2, 0, 1_000_000, [0x68, 0x22], false, true);
        Send(3, 0, 1_000_000, [0x65, 0x33], true, true);
        Require(sink.Units.Count == 1 && sink.Units[0].Keyframe && sink.Units[0].Discontinuity, "Startup/config/IDR");
        var first = sink.Units[0];
        Require(first.PresentationTimeUs == 1_000_000 && first.CodecConfiguration.Length == 12 && first.AnnexB[4] == 0x67, "PTS/config/ownership");
        Send(4, 3000, 1_033_333, [0x41, 0x44], true, false);
        Require(sink.Units.Count == 2 && !sink.Units[1].Discontinuity && sink.Units[1].CodecConfiguration.Length == 12, "Cached config");
        Send(6, 6000, 1_066_667, [0x41, 0x55], true, false);
        Require(sink.Units.Count == 2, "Sequence-gap AU must be discarded");
        Send(7, 9000, 1_100_000, [0x41, 0x66], true, false);
        Require(sink.Units.Count == 3 && sink.Units[2].Discontinuity, "Loss discontinuity");
        Send(8, 12000, 1_133_333, [0x7c, 0x85, 0x11, 0x22], false, true);
        Send(9, 12000, 1_133_333, [0x7c, 0x45, 0x33, 0x44], true, true);
        Require(sink.Units[^1].AnnexB.SequenceEqual(new byte[] {0,0,0,1,0x65,0x11,0x22,0x33,0x44}), "FU-A reconstruction");
        Send(1, 0, 100, [0x65, 0x88], true, true, 10);
        Require(sink.Units[^1].SessionId != first.SessionId && sink.Units[^1].Discontinuity && sink.Units[^1].CodecConfiguration.Length == 0, "Restart config isolation");
        Require(first.AnnexB[4] == 0x67 && first.AnnexB[^1] == 0x33, "Reassembly reuse changed owned AU");

        var kfEncoded = KeyframeFeedback.Encode(0x1234ABCDu, 7u, KeyframeFeedback.ReasonDecoderReset);
        Require(kfEncoded.Length == KeyframeFeedback.Size && KeyframeFeedback.TryDecode(kfEncoded, out var kfDecoded) &&
            kfDecoded.Ssrc == 0x1234ABCDu && kfDecoded.Sequence == 7u && kfDecoded.Reason == KeyframeFeedback.ReasonDecoderReset,
            "CSKF encode/decode round-trip");
        var badKf = kfEncoded.ToArray(); badKf[4] = 2;
        Require(!KeyframeFeedback.TryDecode(badKf, out _), "CSKF bad version rejection");
        badKf = kfEncoded.ToArray(); badKf[23] = 1;
        Require(!KeyframeFeedback.TryDecode(badKf, out _), "CSKF reserved byte rejection");

        var kfSink = new Sink(); var kfReceiver = new RtpH264Receiver(kfSink);
        long t0 = Stopwatch.GetTimestamp();
        kfReceiver.Process(Packet(1, 0, 1_000_000, [0x67, 0x11], false, true, 99), 38, t0);
        kfReceiver.Process(Packet(2, 0, 1_000_000, [0x68, 0x22], false, true, 99), 38, t0);
        kfReceiver.Process(Packet(3, 0, 1_000_000, [0x65, 0x33], true, true, 99), 38, t0);
        Require(!kfReceiver.TryBuildKeyframeRequest(t0, out _), "No CSKF before packet loss");
        kfReceiver.Process(Packet(5, 3000, 1_033_333, [0x41, 0x44], true, false, 99), 38, t0);
        Require(kfReceiver.TryBuildKeyframeRequest(t0, out var kf1) && KeyframeFeedback.TryDecode(kf1, out var m1) &&
            m1.Ssrc == 99u && m1.Sequence == 1u && m1.Reason == KeyframeFeedback.ReasonPacketLoss, "CSKF emitted on sequence gap");
        kfReceiver.Process(Packet(7, 6000, 1_066_667, [0x41, 0x55], true, false, 99), 38, t0);
        Require(!kfReceiver.TryBuildKeyframeRequest(t0 + Stopwatch.Frequency / 10, out _), "CSKF 250ms cooldown suppression");
        Require(kfReceiver.TryBuildKeyframeRequest(t0 + Stopwatch.Frequency / 2, out var kf2) && KeyframeFeedback.TryDecode(kf2, out var m2) &&
            m2.Sequence == 2u, "CSKF emitted after 250ms cooldown");
        kfReceiver.Process(Packet(8, 9000, 1_100_000, [0x65, 0x66], true, true, 99), 38, t0 + Stopwatch.Frequency);
        Require(!kfReceiver.TryBuildKeyframeRequest(t0 + Stopwatch.Frequency * 2, out _), "CSKF cleared after complete IDR");
        kfReceiver.Process(Packet(1, 0, 100, [0x41, 0x77], true, false, 100), 38, t0 + Stopwatch.Frequency * 2);
        Require(!kfReceiver.TryBuildKeyframeRequest(t0 + Stopwatch.Frequency * 3, out _), "CSKF resets on new SSRC");

        // CSNK v1 encode/decode & RtpReorderBuffer NACK repair / timeout fallback tests.
        var nackWire = NackFeedback.Encode(0xAABBCCDDu, 9u, [65534, 65535, 0, 3], lossPermille: 25, jitterUs: 1200u);
        Require(NackFeedback.TryDecode(nackWire, out var nackDec) && nackDec.Ssrc == 0xAABBCCDDu &&
            nackDec.FeedbackSequence == 9u && nackDec.LossPermille == 25 && nackDec.JitterUs == 1200u &&
            nackDec.MissingSequences.SequenceEqual(new ushort[] { 65534, 65535, 0, 3 }), "CSNK wraparound round-trip");
        var badNack = nackWire.ToArray(); badNack[5] = 2;
        Require(!NackFeedback.TryDecode(badNack, out _), "CSNK popcount mismatch rejection");

        var roSink = new Sink();
        var roReceiver = new RtpH264Receiver(roSink);
        var roBuffer = new RtpReorderBuffer(roReceiver, LatencyProfileSettings.For(WirelessLatencyProfile.Balanced), usb: false);
        long rt = Stopwatch.GetTimestamp();
        roBuffer.Process(Packet(1, 0, 1_000_000, [0x67, 0x11], false, true, 77), 38, rt);
        Require(roBuffer.TryBuildFeedback(rt, out var greeting) && NackFeedback.TryDecode(greeting, out var gMsg) &&
            gMsg.MissingSequences.Length == 0 && gMsg.Ssrc == 77u, "Immediate CSNK greeting on new SSRC");
        // Deliver seq 3 before seq 2 (out of order); should reorder cleanly with 0 gaps.
        roBuffer.Process(Packet(3, 0, 1_000_000, [0x65, 0x33], true, true, 77), 38, rt + Stopwatch.Frequency * 4 / 1000);
        Require(roBuffer.TryBuildFeedback(rt + Stopwatch.Frequency * 7 / 1000, out var nackPkt) &&
            NackFeedback.TryDecode(nackPkt, out var nackReq) && nackReq.MissingSequences.SequenceEqual(new ushort[] { 2 }),
            "CSNK NACK emitted for missing seq 2");
        roBuffer.Process(Packet(2, 0, 1_000_000, [0x68, 0x22], false, true, 77), 38, rt + Stopwatch.Frequency * 9 / 1000);
        Require(roSink.Units.Count == 1 && roBuffer.NackRepaired == 1 && roReceiver.PacketGaps == 0 &&
            roReceiver.KeyframeRequestsSent == 0, "NACK repair completes AU with 0 gaps and 0 CSKF");

        // Unrecovered drop expires after ReorderHoldMs (22 ms) and triggers CSKF.
        long rt2 = rt + Stopwatch.Frequency * 20 / 1000;
        roBuffer.Process(Packet(5, 3000, 1_033_333, [0x41, 0x44], true, false, 77), 38, rt2);
        roBuffer.FlushDue(rt2 + Stopwatch.Frequency * 25 / 1000);
        Require(roReceiver.PacketGaps == 1 && roReceiver.TryBuildKeyframeRequest(rt2 + Stopwatch.Frequency * 25 / 1000, out _),
            "Expired reorder hole falls back to CSKF");

        // PT=97 HEVC single-NAL, AP, FU, VPS+SPS+PPS caching, IRAP keyframe, NACK repair, and codec-switch isolation.
        var hevcSink = new Sink();
        var hevcRx = new RtpH264Receiver(hevcSink);
        void SendHevc(ushort seq, uint ts, long pts, byte[] payload, bool marker, bool key, uint ssrc = 50)
        {
            var pkt = HevcPacket(seq, ts, pts, payload, marker, key, ssrc);
            hevcRx.Process(pkt, pkt.Length, Stopwatch.GetTimestamp());
            Array.Fill(pkt, (byte)0);
        }
        // VPS(32)=0x40,0x01 | SPS(33)=0x42,0x01 | PPS(34)=0x44,0x01 via AP(48)=0x60,0x01 then IDR_W_RADL(19)=0x26,0x01
        SendHevc(1, 0, 2_000_000, [0x60, 0x01, 0, 3, 0x40, 0x01, 0xAA, 0, 3, 0x42, 0x01, 0xBB, 0, 3, 0x44, 0x01, 0xCC], false, true);
        SendHevc(2, 0, 2_000_000, [0x26, 0x01, 0x11, 0x22], true, true);
        Require(hevcSink.Units.Count == 1 && hevcSink.Units[0].Codec == VideoCodec.Hevc &&
            hevcSink.Units[0].Keyframe && hevcSink.Units[0].Discontinuity &&
            hevcSink.Units[0].CodecConfiguration.Length == 21, "HEVC AP VPS+SPS+PPS and IDR");
        // Non-IRAP P-slice via FU (49 = 0x62, LayerId=3 -> b0=0x62, b1=0x19; FU type=1 = 0x81 start, 0x41 end)
        SendHevc(3, 3000, 2_033_333, [0x62, 0x19, 0x81, 0x55, 0x66], false, false);
        SendHevc(4, 3000, 2_033_333, [0x62, 0x19, 0x41, 0x77, 0x88], true, false);
        Require(hevcSink.Units.Count == 2 && !hevcSink.Units[1].Discontinuity &&
            hevcSink.Units[1].Codec == VideoCodec.Hevc && !hevcSink.Units[1].Keyframe &&
            hevcSink.Units[1].AnnexB.SequenceEqual(new byte[] { 0, 0, 0, 1, 0x02, 0x19, 0x55, 0x66, 0x77, 0x88 }),
            "HEVC FU reconstruction with LayerId/TID preservation");
        // Switching back to H.264 on same receiver isolates codec config and emits discontinuity + VideoCodec.H264.
        var h264Switch = Packet(5, 6000, 2_066_667, [0x65, 0x99], true, true, 50);
        hevcRx.Process(h264Switch, h264Switch.Length, Stopwatch.GetTimestamp());
        Require(hevcSink.Units.Count == 3 && hevcSink.Units[2].Codec == VideoCodec.H264 &&
            hevcSink.Units[2].Discontinuity && hevcSink.Units[2].CodecConfiguration.Length == 0,
            "Mid-stream HEVC->H264 codec switch clears HEVC config");

        // RtpReorderBuffer NACK repair on PT=97 HEVC
        var hevcRoSink = new Sink();
        var hevcRoRx = new RtpH264Receiver(hevcRoSink);
        var hevcRoBuf = new RtpReorderBuffer(hevcRoRx, LatencyProfileSettings.For(WirelessLatencyProfile.Balanced), usb: false);
        long hrt = Stopwatch.GetTimestamp();
        var hp1 = HevcPacket(1, 0, 1_000_000, [0x40, 0x01, 0x01], false, true, 88);
        var hp2 = HevcPacket(2, 0, 1_000_000, [0x42, 0x01, 0x02], false, true, 88);
        var hp3 = HevcPacket(3, 0, 1_000_000, [0x44, 0x01, 0x03], false, true, 88);
        var hp4 = HevcPacket(4, 0, 1_000_000, [0x26, 0x01, 0x04], true, true, 88);
        hevcRoBuf.Process(hp1, hp1.Length, hrt);
        hevcRoBuf.TryBuildFeedback(hrt, out _); // greeting
        hevcRoBuf.Process(hp3, hp3.Length, hrt + Stopwatch.Frequency * 4 / 1000);
        hevcRoBuf.Process(hp4, hp4.Length, hrt + Stopwatch.Frequency * 5 / 1000);
        Require(hevcRoBuf.TryBuildFeedback(hrt + Stopwatch.Frequency * 7 / 1000, out var hNack) &&
            NackFeedback.TryDecode(hNack, out var hNackDec) && hNackDec.MissingSequences.SequenceEqual(new ushort[] { 2 }),
            "PT=97 HEVC CSNK NACK emitted for missing seq 2");
        hevcRoBuf.Process(hp2, hp2.Length, hrt + Stopwatch.Frequency * 9 / 1000);
        Require(hevcRoSink.Units.Count == 1 && hevcRoSink.Units[0].Codec == VideoCodec.Hevc &&
            hevcRoBuf.NackRepaired == 1 && hevcRoRx.PacketGaps == 0,
            "PT=97 HEVC NACK repair completes AU with 0 gaps");

        Console.WriteLine("PASS: exact PTS, owned AU, cached VPS/SPS/PPS, H.264+HEVC AP/FU, sequence loss/discontinuity, stream restart isolation, CSKF + CSNK NACK/reorder feedback.");
        return 0;
    }
}
