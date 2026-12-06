using System.Buffers.Binary;
using System.Diagnostics;

internal sealed class RtpReorderBuffer
{
    private readonly record struct BufferedPacket(byte[] Data, int Length, long ReceivedTicks);

    private readonly RtpH264Receiver _receiver;
    private readonly int _holdMs;
    private readonly int _maxPackets;
    private readonly bool _usb;
    private readonly Dictionary<ushort, BufferedPacket> _buffered = new();
    private readonly Dictionary<ushort, long> _nackedAtTicks = new();

    private uint? _currentSsrc;
    private ushort _expectedSeq;
    private bool _hasExpectedSeq;
    private long _gapSinceTicks;

    private bool _hasPrevArrival;
    private long _prevArrivalTicks;
    private uint _prevRtpTimestamp;
    private double _jitter90k;

    private long _windowStartTicks;
    private long _windowReceived;
    private long _windowLost;
    private ushort _lossPermille;

    private uint _feedbackSequence;
    private long _lastTelemetrySentTicks;
    private bool _immediateGreetingPending;

    public RtpReorderBuffer(RtpH264Receiver receiver, LatencyProfileSettings settings, bool usb)
    {
        _receiver = receiver;
        _usb = usb;
        _holdMs = usb ? 5 : settings.VideoReorderHoldMs;
        _maxPackets = usb ? 16 : settings.VideoMaxReorderPackets;
    }

    public bool HasPendingGap => _buffered.Count > 0;
    public long ReorderedDelivered { get; private set; }
    public long NackRepaired { get; private set; }
    public long DuplicatesIgnored { get; private set; }
    public long NacksSent { get; private set; }
    public ushort LossPermille => _lossPermille;
    public uint JitterUs => (uint)Math.Clamp(Math.Round(_jitter90k * 1_000_000.0 / 90_000.0), 0, uint.MaxValue);

    public string FormatReport() =>
        $"reordered={ReorderedDelivered}, nack-repaired={NackRepaired}, dup-ignored={DuplicatesIgnored}, nacks-sent={NacksSent}, loss={_lossPermille}‰, jitter-us={JitterUs}";

    public void Process(byte[] packet, int length, long nowTicks)
    {
        if (length < 12 || length > 1200 || (packet[0] >> 6) != 2 || (packet[1] & 0x7f) is not (96 or 97))
        {
            _receiver.Process(packet, length, nowTicks);
            return;
        }

        var seq = BinaryPrimitives.ReadUInt16BigEndian(packet.AsSpan(2, 2));
        var rtpTimestamp = BinaryPrimitives.ReadUInt32BigEndian(packet.AsSpan(4, 4));
        var ssrc = BinaryPrimitives.ReadUInt32BigEndian(packet.AsSpan(8, 4));

        if (_currentSsrc is null || _currentSsrc != ssrc)
        {
            ResetForStream(ssrc, seq, nowTicks);
            UpdateMetrics(rtpTimestamp, nowTicks, receivedCount: 1, lostCount: 0);
            _receiver.Process(packet, length, nowTicks);
            _expectedSeq = unchecked((ushort)(seq + 1));
            _hasExpectedSeq = true;
            return;
        }

        UpdateMetrics(rtpTimestamp, nowTicks, receivedCount: 1, lostCount: 0);

        if (!_hasExpectedSeq)
        {
            _receiver.Process(packet, length, nowTicks);
            _expectedSeq = unchecked((ushort)(seq + 1));
            _hasExpectedSeq = true;
            return;
        }

        var forwardDistance = unchecked((ushort)(seq - _expectedSeq));
        if (forwardDistance == 0)
        {
            if (_nackedAtTicks.Remove(seq)) NackRepaired++;
            _receiver.Process(packet, length, nowTicks);
            _expectedSeq = unchecked((ushort)(_expectedSeq + 1));
            DrainContiguous(nowTicks);
            return;
        }

        if (forwardDistance >= 0x8000)
        {
            DuplicatesIgnored++;
            return;
        }

        if (_buffered.ContainsKey(seq))
        {
            DuplicatesIgnored++;
            return;
        }

        while (forwardDistance >= _maxPackets || _buffered.Count >= _maxPackets)
        {
            if (!AdvancePastNextGap(nowTicks)) break;
            forwardDistance = unchecked((ushort)(seq - _expectedSeq));
            if (forwardDistance == 0)
            {
                if (_nackedAtTicks.Remove(seq)) NackRepaired++;
                _receiver.Process(packet, length, nowTicks);
                _expectedSeq = unchecked((ushort)(_expectedSeq + 1));
                DrainContiguous(nowTicks);
                return;
            }
            if (forwardDistance >= 0x8000)
            {
                DuplicatesIgnored++;
                return;
            }
        }

        var copy = GC.AllocateUninitializedArray<byte>(length);
        packet.AsSpan(0, length).CopyTo(copy);
        _buffered[seq] = new BufferedPacket(copy, length, nowTicks);
        if (_gapSinceTicks == 0) _gapSinceTicks = nowTicks;
    }

    public void FlushDue(long nowTicks)
    {
        while (_buffered.Count > 0 && _gapSinceTicks != 0 && TicksToMs(nowTicks - _gapSinceTicks) >= _holdMs)
        {
            if (!AdvancePastNextGap(nowTicks)) break;
        }
        MaybeExpireLossWindow(nowTicks);
    }

    public bool TryBuildFeedback(long nowTicks, out byte[] datagram)
    {
        datagram = [];
        if (_usb || _currentSsrc is not uint ssrc) return false;

        if (_immediateGreetingPending)
        {
            _immediateGreetingPending = false;
            _lastTelemetrySentTicks = nowTicks;
            _feedbackSequence = _feedbackSequence == uint.MaxValue ? 1 : _feedbackSequence + 1;
            datagram = NackFeedback.Encode(ssrc, _feedbackSequence, [], _lossPermille, JitterUs);
            return true;
        }

        if (_buffered.Count > 0 && _gapSinceTicks != 0)
        {
            var gapAgeMs = TicksToMs(nowTicks - _gapSinceTicks);
            if (gapAgeMs >= 2 && gapAgeMs < _holdMs)
            {
                ushort highestOffset = 0;
                foreach (var key in _buffered.Keys)
                {
                    var d = unchecked((ushort)(key - _expectedSeq));
                    if (d < 0x8000 && d > highestOffset) highestOffset = d;
                }

                Span<ushort> missing = stackalloc ushort[NackFeedback.MaxMissingCount];
                var count = 0;
                var limit = Math.Min((int)highestOffset, 17);
                for (var offset = 0; offset < limit && count < NackFeedback.MaxMissingCount; offset++)
                {
                    var candidate = unchecked((ushort)(_expectedSeq + offset));
                    if (_buffered.ContainsKey(candidate)) continue;
                    if (_nackedAtTicks.TryGetValue(candidate, out var sentAt) && TicksToMs(nowTicks - sentAt) < 10)
                        continue;
                    missing[count++] = candidate;
                }

                if (count > 0)
                {
                    var minBase = missing[0];
                    var cappedCount = 0;
                    for (var i = 0; i < count; i++)
                    {
                        var delta = unchecked((ushort)(missing[i] - minBase));
                        if (delta <= 16)
                        {
                            _nackedAtTicks[missing[i]] = nowTicks;
                            cappedCount++;
                        }
                    }
                    _lastTelemetrySentTicks = nowTicks;
                    _feedbackSequence = _feedbackSequence == uint.MaxValue ? 1 : _feedbackSequence + 1;
                    NacksSent++;
                    datagram = NackFeedback.Encode(ssrc, _feedbackSequence, missing[..cappedCount], _lossPermille, JitterUs);
                    return true;
                }
            }
        }

        if (_lastTelemetrySentTicks == 0 || TicksToMs(nowTicks - _lastTelemetrySentTicks) >= 500)
        {
            _lastTelemetrySentTicks = nowTicks;
            _feedbackSequence = _feedbackSequence == uint.MaxValue ? 1 : _feedbackSequence + 1;
            datagram = NackFeedback.Encode(ssrc, _feedbackSequence, [], _lossPermille, JitterUs);
            return true;
        }

        return false;
    }

    private void DrainContiguous(long nowTicks)
    {
        while (_buffered.Remove(_expectedSeq, out var buffered))
        {
            ReorderedDelivered++;
            if (_nackedAtTicks.Remove(_expectedSeq)) NackRepaired++;
            _receiver.Process(buffered.Data, buffered.Length, nowTicks);
            _expectedSeq = unchecked((ushort)(_expectedSeq + 1));
        }
        UpdateGapStartTicks();
    }

    private bool AdvancePastNextGap(long nowTicks)
    {
        if (_buffered.Count == 0)
        {
            _gapSinceTicks = 0;
            return false;
        }

        ushort? nextSeq = null;
        ushort minDistance = ushort.MaxValue;
        foreach (var key in _buffered.Keys)
        {
            var dist = unchecked((ushort)(key - _expectedSeq));
            if (dist < 0x8000 && dist < minDistance)
            {
                minDistance = dist;
                nextSeq = key;
            }
        }
        if (nextSeq is null)
        {
            _buffered.Clear();
            _gapSinceTicks = 0;
            return false;
        }

        var lost = minDistance;
        for (ushort offset = 0; offset < lost; offset++)
            _nackedAtTicks.Remove(unchecked((ushort)(_expectedSeq + offset)));
        UpdateMetrics(_prevRtpTimestamp, nowTicks, receivedCount: 0, lostCount: lost, updateJitter: false);

        _expectedSeq = nextSeq.Value;
        DrainContiguous(nowTicks);
        return true;
    }

    private void UpdateGapStartTicks()
    {
        if (_buffered.Count == 0)
        {
            _gapSinceTicks = 0;
            return;
        }
        var earliest = long.MaxValue;
        foreach (var item in _buffered.Values)
        {
            if (item.ReceivedTicks < earliest) earliest = item.ReceivedTicks;
        }
        _gapSinceTicks = earliest == long.MaxValue ? 0 : earliest;
    }

    private void ResetForStream(uint ssrc, ushort initialSeq, long nowTicks)
    {
        _buffered.Clear();
        _nackedAtTicks.Clear();
        _currentSsrc = ssrc;
        _expectedSeq = initialSeq;
        _hasExpectedSeq = false;
        _gapSinceTicks = 0;
        _hasPrevArrival = false;
        _jitter90k = 0;
        _windowStartTicks = nowTicks;
        _windowReceived = 0;
        _windowLost = 0;
        _lossPermille = 0;
        _immediateGreetingPending = !_usb;
        _lastTelemetrySentTicks = 0;
    }

    private void UpdateMetrics(uint rtpTimestamp, long nowTicks, long receivedCount, long lostCount, bool updateJitter = true)
    {
        if (updateJitter)
        {
            if (_hasPrevArrival)
            {
                var arrivalDelta90k = (nowTicks - _prevArrivalTicks) * 90_000.0 / Stopwatch.Frequency;
                var rtpDelta = unchecked((int)(rtpTimestamp - _prevRtpTimestamp));
                var d = Math.Abs(arrivalDelta90k - rtpDelta);
                _jitter90k += (d - _jitter90k) / 16.0;
            }
            _prevArrivalTicks = nowTicks;
            _prevRtpTimestamp = rtpTimestamp;
            _hasPrevArrival = true;
        }

        if (_windowStartTicks == 0) _windowStartTicks = nowTicks;
        _windowReceived += receivedCount;
        _windowLost += lostCount;
        var total = _windowReceived + _windowLost;
        if (total > 0)
            _lossPermille = (ushort)Math.Clamp((int)Math.Round(_windowLost * 1000.0 / total), 0, 1000);
        MaybeExpireLossWindow(nowTicks);
    }

    private void MaybeExpireLossWindow(long nowTicks)
    {
        if (_windowStartTicks == 0 || TicksToMs(nowTicks - _windowStartTicks) < 2000) return;
        if (_windowLost == 0) _lossPermille = 0;
        _windowStartTicks = nowTicks;
        _windowReceived = 0;
        _windowLost = 0;
    }

    private static double TicksToMs(long ticks) =>
        ticks <= 0 ? 0.0 : ticks * 1000.0 / Stopwatch.Frequency;
}
