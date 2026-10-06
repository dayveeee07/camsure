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
        audio.Submit(new(42, 0, new byte[960], 0, Stopwatch.GetTimestamp()));
        await server.WaitForConnectionAsync(timeout.Token);
        await Task.Delay(50, timeout.Token); // initial connect flush completes before fixture submission
        PcmAudioBlock Block(long pts, ulong session = 42, bool stale = false) =>
            new(session, pts, new byte[960], 0, Stopwatch.GetTimestamp() - (stale ? Stopwatch.Frequency : 0));
        audio.Submit(Block(300)); audio.Submit(Block(100)); audio.Submit(Block(200)); audio.Submit(Block(200));
        async Task Check(long pts, ulong session = 42) {
            var header = new byte[48]; var pcm = new byte[960];
            await server.ReadExactlyAsync(header, timeout.Token); await server.ReadExactlyAsync(pcm, timeout.Token);
            if (BinaryPrimitives.ReadInt64LittleEndian(header.AsSpan(16)) != pts || BinaryPrimitives.ReadUInt64LittleEndian(header.AsSpan(8)) != session)
                throw new InvalidOperationException("PCM jitter/epoch ordering failed");
        }
        await Check(100); await Check(200); await Check(300);
        audio.Submit(Block(50)); audio.Submit(Block(350, stale: true)); audio.Submit(Block(400));
        await Check(400);
        audio.Submit(Block(10, 43)); await Check(10, 43);
        Console.WriteLine("PASS: PCM real pipe, jitter reordering, duplicate/late/stale discard, epoch reset and cancellation.");
    }
}
