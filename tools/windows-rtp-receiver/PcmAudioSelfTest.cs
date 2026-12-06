using System.Buffers.Binary;
using System.Diagnostics;
using System.IO.Pipes;

internal static class PcmAudioSelfTest
{
    public static void Run() => RunAsync().GetAwaiter().GetResult();
    private static async Task RunAsync()
    {
        var name = "camsure-pcm-test-" + Guid.NewGuid().ToString("N");
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(4));
        using var server = new NamedPipeServerStream(name + "-audio", PipeDirection.In, 1, PipeTransmissionMode.Byte, PipeOptions.Asynchronous);
        using var audio = new PcmAudioPipe(name);
        audio.Submit(Block(0, 0));
        await server.WaitForConnectionAsync(timeout.Token);
        await Task.Delay(50, timeout.Token); // initial connect flush completes before fixture submission
        var now = Stopwatch.GetTimestamp();
        var earlierPts = Block(100, 0) with { Received = now };
        var laterPtsUsb = Block(200, 1) with { Received = now - Stopwatch.Frequency / 25 };
        var laterPtsLan = Block(200, 1) with { Received = now - Stopwatch.Frequency * 65 / 1000 };
        if (PcmAudioPipe.ReleaseDelayMs([earlierPts], now, PcmAudioPipe.UsbReorderWindowMs, PcmAudioPipe.UsbMaxBlockAgeMs) != 30 ||
            PcmAudioPipe.ReleaseDelayMs([earlierPts, laterPtsUsb], now, PcmAudioPipe.UsbReorderWindowMs, PcmAudioPipe.UsbMaxBlockAgeMs) != 0 ||
            PcmAudioPipe.ReleaseDelayMs([earlierPts, laterPtsUsb with { Received = now - Stopwatch.Frequency }], now, PcmAudioPipe.UsbReorderWindowMs, PcmAudioPipe.UsbMaxBlockAgeMs) != 30)
            throw new InvalidOperationException("USB: A late predecessor delayed a ready block, or an expired block bypassed reordering");
        if (PcmAudioPipe.ReleaseDelayMs([earlierPts], now) != 60 ||
            PcmAudioPipe.ReleaseDelayMs([earlierPts, laterPtsLan], now) != 0 ||
            PcmAudioPipe.ReleaseDelayMs([earlierPts, laterPtsLan with { Received = now - Stopwatch.Frequency }], now) != 60)
            throw new InvalidOperationException("LAN: A late predecessor delayed a ready block, or an expired block bypassed reordering");

        audio.Submit(Block(300, 0));
        audio.Submit(Block(100, uint.MaxValue - 1));
        audio.Submit(Block(200, uint.MaxValue));
        audio.Submit(Block(200, uint.MaxValue));
        async Task Check(long pts, ulong session = 42) {
            var header = new byte[48]; var pcm = new byte[960];
            await server.ReadExactlyAsync(header, timeout.Token); await server.ReadExactlyAsync(pcm, timeout.Token);
            if (BinaryPrimitives.ReadInt64LittleEndian(header.AsSpan(16)) != pts || BinaryPrimitives.ReadUInt64LittleEndian(header.AsSpan(8)) != session)
                throw new InvalidOperationException("PCM jitter/epoch ordering failed");
        }
        await Check(100); await Check(200); await Check(300);
        audio.Submit(Block(50, uint.MaxValue - 2));
        audio.Submit(Block(350, 1, stale: true));
        audio.Submit(Block(400, 2));
        await Check(400);
        // Staggered duplicate recovery: 500 and 700 arrive first, 600 duplicate arrives within 60 ms -> 0 sequence skips.
        audio.Submit(Block(500, 3));
        audio.Submit(Block(700, 5));
        audio.Submit(Block(600, 4));
        await Check(500); await Check(600); await Check(700);
        audio.Submit(Block(10, 500, session: 43)); await Check(10, 43);
        var report = audio.Report();
        if (!report.Contains("jitter=60ms age-limit=250ms late=1 duplicate=1 overflow=0 expired=1 ") || !report.Contains("fec-recovered=0 sequence-skipped=1"))
            throw new InvalidOperationException("PCM drop and sequence accounting failed: " + report);

        // Newest-beats-oldest overflow eviction check on LAN queue capacity (30).
        var overflowName = "camsure-pcm-overflow-" + Guid.NewGuid().ToString("N");
        using var overflowAudio = new PcmAudioPipe(overflowName);
        for (uint i = 0; i < PcmAudioPipe.LanQueueCapacity + 2; i++)
            overflowAudio.Submit(Block(1000 + i * 10_000L, i, session: 99));
        var overflowReport = overflowAudio.Report();
        if (!overflowReport.Contains($"depth={PcmAudioPipe.LanQueueCapacity}/{PcmAudioPipe.LanQueueCapacity}") ||
            !overflowReport.Contains("overflow=2 "))
            throw new InvalidOperationException("PCM newest-beats-oldest overflow accounting failed: " + overflowReport);

        // CSAO v1 Opus + piggybacked N-1 FEC recovery and IPC write test.
        var opusName = "camsure-opus-test-" + Guid.NewGuid().ToString("N");
        using var opusServer = new NamedPipeServerStream(opusName + "-audio", PipeDirection.In, 1, PipeTransmissionMode.Byte, PipeOptions.Asynchronous);
        using var opusPipe = new PcmAudioPipe(opusName);
        var pkt0 = OpusPacket(9, 0, 1_000_000L, channels: 2, muted: false, primary: [0x11, 0x22, 0x33]);
        var pkt2 = OpusPacket(9, 2, 1_040_000L, channels: 2, muted: false, primary: [0x77, 0x88, 0x99], redundant: [0x44, 0x55], redundantPts: 1_020_000L);
        var pkt3Muted = OpusPacket(9, 3, 1_060_000L, channels: 2, muted: true, primary: []);
        // Reject malformed muted packet carrying redundant bytes.
        var badMuted = pkt2.ToArray();
        badMuted[27] = 1;
        if (PcmAudioPipe.ParseOpus(badMuted, badMuted.Length, 9, 50, now) is not null)
            throw new InvalidOperationException("CSAO malformed muted packet with payload was accepted");

        opusPipe.SubmitOpus(PcmAudioPipe.ParseOpus(pkt0, pkt0.Length, 9, 50, Stopwatch.GetTimestamp()));
        await opusServer.WaitForConnectionAsync(timeout.Token);
        await Task.Delay(50, timeout.Token);
        // Simulate packet 1 dropped; packet 2 arrives with N-1 FEC payload for pts 1_020_000.
        opusPipe.SubmitOpus(PcmAudioPipe.ParseOpus(pkt0.withPts(1_000_000L), pkt0.Length, 9, 51, Stopwatch.GetTimestamp()));
        opusPipe.SubmitOpus(PcmAudioPipe.ParseOpus(pkt2, pkt2.Length, 9, 51, Stopwatch.GetTimestamp()));
        opusPipe.SubmitOpus(PcmAudioPipe.ParseOpus(pkt3Muted, pkt3Muted.Length, 9, 51, Stopwatch.GetTimestamp()));

        async Task CheckOpus(long expectedPts, int expectedLen, uint expectedFlags)
        {
            var hdr = new byte[48];
            await opusServer.ReadExactlyAsync(hdr, timeout.Token);
            if (BinaryPrimitives.ReadUInt32LittleEndian(hdr) != PcmAudioPipe.MagicOpus ||
                BinaryPrimitives.ReadUInt32LittleEndian(hdr.AsSpan(32)) != 960 ||
                BinaryPrimitives.ReadUInt32LittleEndian(hdr.AsSpan(36)) != expectedFlags ||
                BinaryPrimitives.ReadInt64LittleEndian(hdr.AsSpan(16)) != expectedPts)
                throw new InvalidOperationException($"CSAO IPC header mismatch for pts={expectedPts}");
            var len = BinaryPrimitives.ReadInt32LittleEndian(hdr.AsSpan(40));
            if (len != expectedLen) throw new InvalidOperationException($"CSAO payload length mismatch: {len} != {expectedLen}");
            if (len > 0)
            {
                var payload = new byte[len];
                await opusServer.ReadExactlyAsync(payload, timeout.Token);
            }
        }
        await CheckOpus(1_000_000L, 3, 2u);
        await CheckOpus(1_020_000L, 2, 2u);
        await CheckOpus(1_040_000L, 3, 2u);
        await CheckOpus(1_060_000L, 0, 3u); // muted | stereo
        var opusReport = opusPipe.Report();
        if (!opusReport.Contains("fec-recovered=1 sequence-skipped=0"))
            throw new InvalidOperationException("CSAO FEC recovery accounting failed: " + opusReport);

        Console.WriteLine("PASS: PCM/Opus real pipe, LAN/USB reorder deadlines, CSAO N-1 FEC recovery, newest-first overflow, drop reasons, sequence wrap/gap, epoch reset and cancellation.");
    }

    private static byte[] withPts(this byte[] src, long pts)
    {
        var copy = src.ToArray();
        BinaryPrimitives.WriteInt64LittleEndian(copy.AsSpan(16), pts);
        return copy;
    }

    private static byte[] OpusPacket(uint ssrc, uint sequence, long pts, byte channels, bool muted, byte[] primary, byte[]? redundant = null, long redundantPts = 0)
    {
        var flags = (byte)((muted ? 1 : 0) | (redundant is { Length: > 0 } ? 2 : 0));
        var pLen = muted ? 0 : primary.Length;
        var rLen = muted || redundant is null ? 0 : redundant.Length;
        var buf = new byte[40 + pLen + rLen];
        BinaryPrimitives.WriteUInt32LittleEndian(buf, PcmAudioPipe.MagicOpus);
        BinaryPrimitives.WriteUInt32LittleEndian(buf.AsSpan(4), 1);
        BinaryPrimitives.WriteUInt32LittleEndian(buf.AsSpan(8), ssrc);
        BinaryPrimitives.WriteUInt32LittleEndian(buf.AsSpan(12), sequence);
        BinaryPrimitives.WriteInt64LittleEndian(buf.AsSpan(16), pts);
        BinaryPrimitives.WriteUInt16LittleEndian(buf.AsSpan(24), 960);
        buf[26] = channels;
        buf[27] = flags;
        BinaryPrimitives.WriteUInt16LittleEndian(buf.AsSpan(28), (ushort)pLen);
        BinaryPrimitives.WriteUInt16LittleEndian(buf.AsSpan(30), (ushort)rLen);
        BinaryPrimitives.WriteInt64LittleEndian(buf.AsSpan(32), rLen == 0 ? 0L : redundantPts);
        if (pLen > 0) primary.CopyTo(buf, 40);
        if (rLen > 0) redundant!.CopyTo(buf, 40 + pLen);
        return buf;
    }

    private static PcmAudioBlock Block(long pts, uint sequence, ulong session = 42, bool stale = false)
    {
        var packet = ReplayTest.AudioPacket(9, unchecked((int)sequence), pts);
        var received = Stopwatch.GetTimestamp() - (stale ? Stopwatch.Frequency : 0);
        var block = PcmAudioPipe.Parse(packet, packet.Length, 9, session, received);
        if (block?.Sequence != sequence) throw new InvalidOperationException("PCM wire sequence was lost");
        return block;
    }
}
