using System.Buffers.Binary;
using System.Diagnostics;
using System.IO.Pipes;

internal sealed record PcmAudioBlock(ulong Session, long Pts, byte[] Samples, uint Flags, long Received);

// PCM has no video dependency: loss conceals silence rather than requiring an IDR.
internal sealed class PcmAudioPipe : IDisposable
{
    private readonly object _gate = new();
    private readonly SortedDictionary<long, PcmAudioBlock> _queue = new();
    private readonly CancellationTokenSource _stop = new();
    private readonly Task _worker;
    private readonly TaskCompletionSource _started = new(TaskCreationOptions.RunContinuationsAsynchronously);
    private ulong _session;
    private long _lastPts = -1, _received, _dropped, _rejected, _written, _errors;
    public PcmAudioPipe(string name) { _worker = Task.Run(async () => {
        try { await _started.Task.WaitAsync(_stop.Token); await Run(name + "-audio"); }
        catch (OperationCanceledException) when (_stop.IsCancellationRequested) { }
    }); }
    public static bool IsAudio(byte[] packet, int size) => size >= 4 && BinaryPrimitives.ReadUInt32LittleEndian(packet) == 0x50415343;
    public static PcmAudioBlock? Parse(byte[] packet, int size, uint? videoSsrc, ulong session, long received)
    {
        if (size != 992 || !IsAudio(packet, size) || BinaryPrimitives.ReadUInt32LittleEndian(packet.AsSpan(4)) != 1 ||
            videoSsrc is null || BinaryPrimitives.ReadUInt32LittleEndian(packet.AsSpan(8)) != videoSsrc ||
            BinaryPrimitives.ReadUInt32LittleEndian(packet.AsSpan(24)) != 480 ||
            BinaryPrimitives.ReadUInt32LittleEndian(packet.AsSpan(28)) > 1) return null;
        var pts = BinaryPrimitives.ReadInt64LittleEndian(packet.AsSpan(16));
        if (pts < 0 || pts > long.MaxValue / 1000) return null;
        return new(session, pts, packet.AsSpan(32, 960).ToArray(), BinaryPrimitives.ReadUInt32LittleEndian(packet.AsSpan(28)), received);
    }
    public void Submit(PcmAudioBlock? block)
    {
        lock (_gate) {
            if (block is null) { _rejected++; return; }
            _received++;
            if (_session != block.Session) { _dropped += _queue.Count; _queue.Clear(); _lastPts = -1; _session = block.Session; }
            if (block.Pts <= _lastPts || _queue.ContainsKey(block.Pts) || _queue.Count >= 10) { _dropped++; return; }
            _queue.Add(block.Pts, block);
            _started.TrySetResult();
        }
    }
    private async Task Run(string name)
    {
        while (!_stop.IsCancellationRequested) {
            PcmAudioBlock? inFlight = null;
            try {
                using var pipe = new NamedPipeClientStream(".", name, PipeDirection.Out, PipeOptions.Asynchronous);
                await pipe.ConnectAsync(250, _stop.Token);
                lock (_gate) { _dropped += _queue.Count; _queue.Clear(); }
                while (!_stop.IsCancellationRequested) {
                    PcmAudioBlock? block = null;
                    lock (_gate) {
                        if (_queue.Count > 0) {
                            var first = _queue.First(); var age = Stopwatch.GetElapsedTime(first.Value.Received).TotalMilliseconds;
                            if (age >= 30) {
                                _queue.Remove(first.Key);
                                if (age > 100) _dropped++;
                                else { block = first.Value; _lastPts = block.Pts; }
                            }
                        }
                    }
                    if (block is null) { await Task.Delay(2, _stop.Token); continue; }
                    inFlight = block;
                    var header = new byte[48];
                    BinaryPrimitives.WriteUInt32LittleEndian(header, 0x50415343);
                    BinaryPrimitives.WriteUInt32LittleEndian(header.AsSpan(4), 1);
                    BinaryPrimitives.WriteUInt64LittleEndian(header.AsSpan(8), block.Session);
                    BinaryPrimitives.WriteInt64LittleEndian(header.AsSpan(16), block.Pts);
                    BinaryPrimitives.WriteInt64LittleEndian(header.AsSpan(24), block.Received);
                    BinaryPrimitives.WriteUInt32LittleEndian(header.AsSpan(32), 480);
                    BinaryPrimitives.WriteUInt32LittleEndian(header.AsSpan(36), block.Flags);
                    using var timeout = CancellationTokenSource.CreateLinkedTokenSource(_stop.Token);
                    timeout.CancelAfter(100);
                    await pipe.WriteAsync(header, timeout.Token);
                    await pipe.WriteAsync(block.Samples, timeout.Token);
                    Interlocked.Increment(ref _written);
                    inFlight = null;
                }
            } catch (Exception error) when (error is IOException or TimeoutException or OperationCanceledException) {
                if (!_stop.IsCancellationRequested) Interlocked.Increment(ref _errors);
                lock (_gate) { _dropped += _queue.Count + (inFlight is null ? 0 : 1); _queue.Clear(); }
                if (!_stop.IsCancellationRequested) try { await Task.Delay(100, _stop.Token); } catch (OperationCanceledException) { }
            }
        }
    }
    public string Report() { lock (_gate) return $"audio received={_received} written={_written} dropped={_dropped} rejected={_rejected} errors={_errors} depth={_queue.Count}/10 jitter=30ms age-limit=100ms"; }
    public void Dispose() { _stop.Cancel(); _worker.GetAwaiter().GetResult(); _stop.Dispose(); }
}
