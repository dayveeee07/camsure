using System.Buffers.Binary;
using System.Diagnostics;

internal static class ReceiverSelfTest
{
    private sealed class Sink : IEncodedVideoSink
    {
        public List<EncodedVideoAccessUnit> Units { get; } = [];
        public void Submit(EncodedVideoAccessUnit unit) => Units.Add(unit);
    }
    internal static byte[] Packet(ushort sequence, uint timestamp, long pts, byte[] nal, bool marker, bool key, uint stream = 9)
    {
        var packet = new byte[36 + nal.Length]; packet[0] = 0x90; packet[1] = (byte)(96 | (marker ? 128 : 0));
        BinaryPrimitives.WriteUInt16BigEndian(packet.AsSpan(2), sequence);
        BinaryPrimitives.WriteUInt32BigEndian(packet.AsSpan(4), timestamp);
        BinaryPrimitives.WriteUInt32BigEndian(packet.AsSpan(8), stream);
        BinaryPrimitives.WriteUInt16BigEndian(packet.AsSpan(12), 0xbede);
        BinaryPrimitives.WriteUInt16BigEndian(packet.AsSpan(14), 5);
        packet[16] = 0x17; BinaryPrimitives.WriteInt64BigEndian(packet.AsSpan(17), pts);
        packet[25] = 0x23; packet[30] = 0x30; packet[31] = (byte)(key ? 3 : 0);
        nal.CopyTo(packet, 36); return packet;
    }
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

        Console.WriteLine("PASS: exact PTS, owned AU, cached SPS/PPS, FU-A, sequence loss/discontinuity, stream restart isolation, CSKF + CSNK NACK/reorder feedback.");
        return 0;
    }
}
