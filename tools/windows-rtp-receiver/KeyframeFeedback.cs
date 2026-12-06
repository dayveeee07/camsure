using System.Buffers.Binary;
using System.Diagnostics;

internal readonly record struct KeyframeFeedbackMessage(byte Reason, uint Ssrc, uint Sequence);

internal static class KeyframeFeedback
{
    public const int Size = 24;
    public const uint Magic = 0x43534B46; // "CSKF"
    public const byte Version = 1;
    public const byte ReasonPacketLoss = 1;
    public const byte ReasonDecoderReset = 2;
    public const double MinIntervalMs = 250.0;

    public static byte[] Encode(uint ssrc, uint sequence, byte reason = ReasonPacketLoss)
    {
        if (reason is < ReasonPacketLoss or > ReasonDecoderReset)
            throw new ArgumentOutOfRangeException(nameof(reason));
        if (sequence == 0)
            throw new ArgumentOutOfRangeException(nameof(sequence));
        var bytes = new byte[Size];
        BinaryPrimitives.WriteUInt32BigEndian(bytes.AsSpan(0, 4), Magic);
        bytes[4] = Version;
        bytes[5] = reason;
        BinaryPrimitives.WriteUInt32BigEndian(bytes.AsSpan(8, 4), ssrc);
        BinaryPrimitives.WriteUInt32BigEndian(bytes.AsSpan(12, 4), sequence);
        return bytes;
    }

    public static bool TryDecode(ReadOnlySpan<byte> bytes, out KeyframeFeedbackMessage message)
    {
        message = default;
        if (bytes.Length != Size) return false;
        if (BinaryPrimitives.ReadUInt32BigEndian(bytes[..4]) != Magic) return false;
        var version = bytes[4];
        var reason = bytes[5];
        if (version != Version || reason is < ReasonPacketLoss or > ReasonDecoderReset) return false;
        if (bytes[6] != 0 || bytes[7] != 0 || bytes[16..].ContainsAnyExcept((byte)0)) return false;
        var ssrc = BinaryPrimitives.ReadUInt32BigEndian(bytes.Slice(8, 4));
        var sequence = BinaryPrimitives.ReadUInt32BigEndian(bytes.Slice(12, 4));
        if (sequence == 0) return false;
        message = new KeyframeFeedbackMessage(reason, ssrc, sequence);
        return true;
    }
}

internal sealed class KeyframeFeedbackLimiter
{
    private bool _needed;
    private byte _reason = KeyframeFeedback.ReasonPacketLoss;
    private bool _hasSent;
    private long _lastSentTicks;
    private uint _sequence;
    private long _sentCount;

    public long SentCount => _sentCount;

    public void NoteLoss(byte reason = KeyframeFeedback.ReasonPacketLoss)
    {
        _needed = true;
        _reason = reason;
    }

    public void NoteKeyframe()
    {
        _needed = false;
    }

    public void Reset()
    {
        _needed = false;
        _reason = KeyframeFeedback.ReasonPacketLoss;
        _hasSent = false;
        _lastSentTicks = 0;
    }

    public bool TryBuild(uint ssrc, long nowTicks, out byte[] datagram)
    {
        if (!_needed)
        {
            datagram = [];
            return false;
        }
        if (_hasSent)
        {
            var elapsedMs = (nowTicks - _lastSentTicks) * 1000.0 / Stopwatch.Frequency;
            if (elapsedMs < KeyframeFeedback.MinIntervalMs)
            {
                datagram = [];
                return false;
            }
        }
        _sequence = _sequence == uint.MaxValue ? 1 : _sequence + 1;
        _hasSent = true;
        _lastSentTicks = nowTicks;
        _sentCount++;
        datagram = KeyframeFeedback.Encode(ssrc, _sequence, _reason);
        return true;
    }
}
