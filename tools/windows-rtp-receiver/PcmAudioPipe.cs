using System.Buffers.Binary;
using System.Diagnostics;
using System.IO.Pipes;

internal sealed record PcmAudioBlock(
    ulong Session,
    uint Sequence,
    long Pts,
    byte[] Samples,
    uint Flags,
    long Received,
    bool IsOpus = false,
    ushort FrameSamples = 480,
    byte Channels = 1);

// Audio has no video dependency: loss conceals or uses piggybacked FEC rather than requiring an IDR.
internal sealed class PcmAudioPipe : IDisposable
{
    internal const int LanQueueCapacity = 30;
    internal const int LanReorderWindowMs = 60;
    internal const int LanMaxBlockAgeMs = 250;
    internal const int UsbQueueCapacity = 15;
    internal const int UsbReorderWindowMs = 30;
    internal const int UsbMaxBlockAgeMs = 150;
    internal const uint MagicPcm = 0x50415343;  // "CSAP"
    internal const uint MagicOpus = 0x4F415343; // "CSAO"

    private readonly int _queueCapacity;
    private readonly int _reorderWindowMs;
    private readonly int _maxBlockAgeMs;
    private readonly object _gate = new();
    private readonly SortedDictionary<long, PcmAudioBlock> _queue = new();
    private readonly SemaphoreSlim _queueChanged = new(0, 1);
    private readonly CancellationTokenSource _stop = new();
    private readonly Task _worker;
    private readonly TaskCompletionSource _started = new(TaskCreationOptions.RunContinuationsAsynchronously);
    private ulong _session;
    private long _lastPts = -1;
    private uint? _lastSequence;
    private long _received, _rejected, _written, _pipeErrors, _sequenceSkipped, _fecRecovered;
    private long _late, _duplicate, _overflow, _expired, _queueCleared, _writeDropped;

    public PcmAudioPipe(string name, bool usb = false, LatencyProfileSettings? profile = null)
    {
        if (usb)
        {
            _queueCapacity = UsbQueueCapacity;
            _reorderWindowMs = UsbReorderWindowMs;
            _maxBlockAgeMs = UsbMaxBlockAgeMs;
        }
        else
        {
            var effective = profile ?? LatencyProfileSettings.For(WirelessLatencyProfile.Balanced);
            _queueCapacity = effective.AudioQueueCapacity;
            _reorderWindowMs = effective.AudioReorderWindowMs;
            _maxBlockAgeMs = effective.AudioMaxBlockAgeMs;
        }
        _worker = Task.Run(async () =>
        {
            try { await _started.Task.WaitAsync(_stop.Token); await Run(name + "-audio"); }
            catch (OperationCanceledException) when (_stop.IsCancellationRequested) { }
        });
    }

    public static bool IsAudio(byte[] packet, int size) =>
        size >= 4 && BinaryPrimitives.ReadUInt32LittleEndian(packet) == MagicPcm;

    public static bool IsOpus(byte[] packet, int size) =>
        size >= 4 && BinaryPrimitives.ReadUInt32LittleEndian(packet) == MagicOpus;

    public static PcmAudioBlock? Parse(byte[] packet, int size, uint? videoSsrc, ulong session, long received)
    {
        if (size != 992 || !IsAudio(packet, size) || BinaryPrimitives.ReadUInt32LittleEndian(packet.AsSpan(4)) != 1 ||
            videoSsrc is null || BinaryPrimitives.ReadUInt32LittleEndian(packet.AsSpan(8)) != videoSsrc ||
            BinaryPrimitives.ReadUInt32LittleEndian(packet.AsSpan(24)) != 480 ||
            BinaryPrimitives.ReadUInt32LittleEndian(packet.AsSpan(28)) > 1) return null;
        var pts = BinaryPrimitives.ReadInt64LittleEndian(packet.AsSpan(16));
        if (pts < 0 || pts > long.MaxValue / 1000) return null;
        var sequence = BinaryPrimitives.ReadUInt32LittleEndian(packet.AsSpan(12));
        return new(session, sequence, pts, packet.AsSpan(32, 960).ToArray(),
            BinaryPrimitives.ReadUInt32LittleEndian(packet.AsSpan(28)), received);
    }

    public static (PcmAudioBlock Primary, PcmAudioBlock? Redundant)? ParseOpus(
        byte[] packet, int size, uint? videoSsrc, ulong session, long received)
    {
        if (size < 40 || !IsOpus(packet, size) || BinaryPrimitives.ReadUInt32LittleEndian(packet.AsSpan(4)) != 1 ||
            videoSsrc is null || BinaryPrimitives.ReadUInt32LittleEndian(packet.AsSpan(8)) != videoSsrc)
            return null;
        var sequence = BinaryPrimitives.ReadUInt32LittleEndian(packet.AsSpan(12));
        var pts = BinaryPrimitives.ReadInt64LittleEndian(packet.AsSpan(16));
        var frameSamples = BinaryPrimitives.ReadUInt16LittleEndian(packet.AsSpan(24));
        var channels = packet[26];
        var flags = packet[27];
        var primaryLen = BinaryPrimitives.ReadUInt16LittleEndian(packet.AsSpan(28));
        var redundantLen = BinaryPrimitives.ReadUInt16LittleEndian(packet.AsSpan(30));
        var redundantPts = BinaryPrimitives.ReadInt64LittleEndian(packet.AsSpan(32));

        if (pts < 0 || pts > long.MaxValue / 1000) return null;
        if (frameSamples != 960 || (channels != 1 && channels != 2)) return null;
        if ((flags & ~3) != 0) return null;
        var muted = (flags & 1) != 0;
        var hasRedundant = (flags & 2) != 0;
        if (muted)
        {
            if (hasRedundant || primaryLen != 0 || redundantLen != 0 || redundantPts != 0) return null;
        }
        else
        {
            if (primaryLen is < 1 or > 512) return null;
            if (hasRedundant)
            {
                if (redundantLen is < 1 or > 512 || redundantPts < 0 || redundantPts >= pts) return null;
            }
            else if (redundantLen != 0 || redundantPts != 0)
            {
                return null;
            }
        }
        if (40 + primaryLen + redundantLen != size) return null;

        uint ipcFlags = (muted ? 1u : 0u) | (channels == 2 ? 2u : 0u);
        var primaryBytes = primaryLen == 0 ? Array.Empty<byte>() : packet.AsSpan(40, primaryLen).ToArray();
        var primary = new PcmAudioBlock(session, sequence, pts, primaryBytes, ipcFlags, received,
            IsOpus: true, FrameSamples: frameSamples, Channels: channels);
        PcmAudioBlock? redundant = null;
        if (redundantLen > 0)
        {
            var redBytes = packet.AsSpan(40 + primaryLen, redundantLen).ToArray();
            redundant = new PcmAudioBlock(session, unchecked(sequence - 1), redundantPts, redBytes,
                channels == 2 ? 2u : 0u, received, IsOpus: true, FrameSamples: frameSamples, Channels: channels);
        }
        return (primary, redundant);
    }

    public void Submit(PcmAudioBlock? block)
    {
        lock (_gate)
        {
            if (block is null) { _rejected++; return; }
            _received++;
            EnsureSessionLocked(block.Session);
            EnqueueLocked(block, countDuplicateOrLate: true);
        }
    }

    public void SubmitOpus((PcmAudioBlock Primary, PcmAudioBlock? Redundant)? parsed)
    {
        lock (_gate)
        {
            if (parsed is null) { _rejected++; return; }
            _received++;
            var (primary, redundant) = parsed.Value;
            EnsureSessionLocked(primary.Session);
            if (redundant is not null && redundant.Pts > _lastPts && !_queue.ContainsKey(redundant.Pts))
            {
                if (EnqueueLocked(redundant, countDuplicateOrLate: false))
                    _fecRecovered++;
            }
            EnqueueLocked(primary, countDuplicateOrLate: true);
        }
    }

    private void EnsureSessionLocked(ulong session)
    {
        if (_session != session)
        {
            ClearQueue();
            _lastPts = -1;
            _session = session;
        }
    }

    private bool EnqueueLocked(PcmAudioBlock block, bool countDuplicateOrLate)
    {
        if (block.Pts < _lastPts) { if (countDuplicateOrLate) _late++; return false; }
        if (block.Pts == _lastPts || _queue.ContainsKey(block.Pts)) { if (countDuplicateOrLate) _duplicate++; return false; }
        if (_queue.Count >= _queueCapacity)
        {
            var oldestKey = _queue.First().Key;
            _overflow++;
            if (block.Pts < oldestKey) return false;
            _queue.Remove(oldestKey);
        }
        var queueWasEmpty = _queue.Count == 0;
        _queue.Add(block.Pts, block);
        _started.TrySetResult();
        if (queueWasEmpty && _queueChanged.CurrentCount == 0) _queueChanged.Release();
        return true;
    }

    private void ClearQueue()
    {
        _queueCleared += _queue.Count;
        _queue.Clear();
        _lastSequence = null;
    }

    internal static int ReleaseDelayMs(IEnumerable<PcmAudioBlock> blocks, long now,
        int reorderWindowMs = LanReorderWindowMs, int maxBlockAgeMs = LanMaxBlockAgeMs)
    {
        // Once any buffered block is due, release its timestamp predecessors too.
        // A late predecessor must not restart the wait for blocks already queued.
        var delayMs = reorderWindowMs;
        foreach (var block in blocks)
        {
            var ageMs = Stopwatch.GetElapsedTime(block.Received, now).TotalMilliseconds;
            if (ageMs > maxBlockAgeMs) continue;
            delayMs = Math.Min(delayMs, Math.Max(0, (int)Math.Ceiling(reorderWindowMs - ageMs)));
        }
        return delayMs;
    }

    private PcmAudioBlock? TakeReadyBlock(out int delayMs)
    {
        lock (_gate)
        {
            var now = Stopwatch.GetTimestamp();
            while (_queue.Count > 0)
            {
                var first = _queue.First();
                if (Stopwatch.GetElapsedTime(first.Value.Received, now).TotalMilliseconds > _maxBlockAgeMs)
                {
                    _queue.Remove(first.Key);
                    _expired++;
                    continue;
                }
                delayMs = ReleaseDelayMs(_queue.Values, now, _reorderWindowMs, _maxBlockAgeMs);
                if (delayMs > 0) return null;

                _queue.Remove(first.Key);
                _lastPts = first.Key;
                if (_lastSequence is not uint previous) _lastSequence = first.Value.Sequence;
                else
                {
                    var distance = unchecked(first.Value.Sequence - previous);
                    if (distance is > 0 and <= int.MaxValue)
                    {
                        _sequenceSkipped += distance - 1;
                        _lastSequence = first.Value.Sequence;
                    }
                }
                return first.Value;
            }
            delayMs = Timeout.Infinite;
            return null;
        }
    }

    private async Task Run(string name)
    {
        while (!_stop.IsCancellationRequested)
        {
            PcmAudioBlock? inFlight = null;
            try
            {
                using var pipe = new NamedPipeClientStream(".", name, PipeDirection.Out, PipeOptions.Asynchronous);
                await pipe.ConnectAsync(250, _stop.Token);
                lock (_gate) ClearQueue();
                while (!_stop.IsCancellationRequested)
                {
                    var block = TakeReadyBlock(out var delayMs);
                    if (block is null)
                    {
                        await _queueChanged.WaitAsync(delayMs, _stop.Token);
                        continue;
                    }
                    inFlight = block;
                    var header = new byte[48];
                    BinaryPrimitives.WriteUInt32LittleEndian(header, block.IsOpus ? MagicOpus : MagicPcm);
                    BinaryPrimitives.WriteUInt32LittleEndian(header.AsSpan(4), 1);
                    BinaryPrimitives.WriteUInt64LittleEndian(header.AsSpan(8), block.Session);
                    BinaryPrimitives.WriteInt64LittleEndian(header.AsSpan(16), block.Pts);
                    BinaryPrimitives.WriteInt64LittleEndian(header.AsSpan(24), block.Received);
                    BinaryPrimitives.WriteUInt32LittleEndian(header.AsSpan(32), block.FrameSamples);
                    BinaryPrimitives.WriteUInt32LittleEndian(header.AsSpan(36), block.Flags);
                    if (block.IsOpus)
                    {
                        BinaryPrimitives.WriteUInt32LittleEndian(header.AsSpan(40), (uint)block.Samples.Length);
                        BinaryPrimitives.WriteUInt32LittleEndian(header.AsSpan(44), 0u);
                    }
                    using var timeout = CancellationTokenSource.CreateLinkedTokenSource(_stop.Token);
                    timeout.CancelAfter(Math.Max(_maxBlockAgeMs, 250));
                    await pipe.WriteAsync(header, timeout.Token);
                    if (block.Samples.Length > 0)
                        await pipe.WriteAsync(block.Samples, timeout.Token);
                    lock (_gate) _written++;
                    inFlight = null;
                }
            }
            catch (Exception error) when (error is IOException or TimeoutException or OperationCanceledException)
            {
                lock (_gate)
                {
                    if (!_stop.IsCancellationRequested) _pipeErrors++;
                    if (inFlight is not null) _writeDropped++;
                    ClearQueue();
                }
                if (!_stop.IsCancellationRequested) try { await Task.Delay(100, _stop.Token); } catch (OperationCanceledException) { }
            }
        }
    }

    public string Report()
    {
        lock (_gate)
        {
            var dropped = _late + _duplicate + _overflow + _expired + _queueCleared + _writeDropped;
            return $"audio received={_received} written={_written} dropped={dropped} rejected={_rejected} errors={_pipeErrors} " +
                $"depth={_queue.Count}/{_queueCapacity} jitter={_reorderWindowMs}ms age-limit={_maxBlockAgeMs}ms " +
                $"late={_late} duplicate={_duplicate} overflow={_overflow} expired={_expired} " +
                $"queue-cleared={_queueCleared} write-dropped={_writeDropped} fec-recovered={_fecRecovered} sequence-skipped={_sequenceSkipped}";
        }
    }

    public void Dispose()
    {
        _stop.Cancel();
        _worker.GetAwaiter().GetResult();
        _queueChanged.Dispose();
        _stop.Dispose();
    }
}
