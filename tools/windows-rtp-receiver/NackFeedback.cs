using System.Buffers.Binary;
using System.Numerics;

internal readonly record struct NackFeedbackMessage(
    ushort[] MissingSequences,
    ushort LossPermille,
    uint Ssrc,
    uint FeedbackSequence,
    uint JitterUs);

internal static class NackFeedback
{
    public const int Size = 24;
    public const uint Magic = 0x43534E4B; // "CSNK"
    public const byte Version = 1;
    public const int MaxMissingCount = 17;
    public const ushort MaxLossPermille = 1000;

    public static byte[] Encode(
        uint ssrc,
        uint feedbackSequence,
        ReadOnlySpan<ushort> missingSequences,
        ushort lossPermille = 0,
        uint jitterUs = 0)
    {
        if (feedbackSequence == 0)
            throw new ArgumentOutOfRangeException(nameof(feedbackSequence));
        if (lossPermille > MaxLossPermille)
            throw new ArgumentOutOfRangeException(nameof(lossPermille));

        byte missingCount = 0;
        ushort baseSeq = 0;
        ushort extraBitmap = 0;
        if (!missingSequences.IsEmpty)
        {
            baseSeq = missingSequences[0];
            missingCount = 1;
            for (var i = 1; i < missingSequences.Length; i++)
            {
                var delta = unchecked((ushort)(missingSequences[i] - baseSeq));
                if (delta is >= 1 and <= 16)
                {
                    var bit = (ushort)(1 << (delta - 1));
                    if ((extraBitmap & bit) == 0)
                    {
                        extraBitmap |= bit;
                        missingCount++;
                    }
                }
            }
        }

        var bytes = new byte[Size];
        BinaryPrimitives.WriteUInt32BigEndian(bytes.AsSpan(0, 4), Magic);
        bytes[4] = Version;
        bytes[5] = missingCount;
        BinaryPrimitives.WriteUInt16BigEndian(bytes.AsSpan(6, 2), lossPermille);
        BinaryPrimitives.WriteUInt32BigEndian(bytes.AsSpan(8, 4), ssrc);
        BinaryPrimitives.WriteUInt32BigEndian(bytes.AsSpan(12, 4), feedbackSequence);
        BinaryPrimitives.WriteUInt16BigEndian(bytes.AsSpan(16, 2), baseSeq);
        BinaryPrimitives.WriteUInt16BigEndian(bytes.AsSpan(18, 2), extraBitmap);
        BinaryPrimitives.WriteUInt32BigEndian(bytes.AsSpan(20, 4), jitterUs);
        return bytes;
    }

    public static bool TryDecode(ReadOnlySpan<byte> bytes, out NackFeedbackMessage message)
    {
        message = default;
        if (bytes.Length != Size) return false;
        if (BinaryPrimitives.ReadUInt32BigEndian(bytes[..4]) != Magic) return false;
        var version = bytes[4];
        var missingCount = bytes[5];
        var lossPermille = BinaryPrimitives.ReadUInt16BigEndian(bytes.Slice(6, 2));
        var ssrc = BinaryPrimitives.ReadUInt32BigEndian(bytes.Slice(8, 4));
        var feedbackSeq = BinaryPrimitives.ReadUInt32BigEndian(bytes.Slice(12, 4));
        var baseSeq = BinaryPrimitives.ReadUInt16BigEndian(bytes.Slice(16, 2));
        var extraBitmap = BinaryPrimitives.ReadUInt16BigEndian(bytes.Slice(18, 2));
        var jitterUs = BinaryPrimitives.ReadUInt32BigEndian(bytes.Slice(20, 4));

        if (version != Version || feedbackSeq == 0 || lossPermille > MaxLossPermille)
            return false;

        ushort[] missing;
        if (missingCount == 0)
        {
            if (baseSeq != 0 || extraBitmap != 0) return false;
            missing = [];
        }
        else
        {
            if (missingCount > MaxMissingCount || missingCount != 1 + BitOperations.PopCount(extraBitmap))
                return false;
            missing = new ushort[missingCount];
            missing[0] = baseSeq;
            var idx = 1;
            for (var bit = 0; bit < 16; bit++)
            {
                if (((extraBitmap >> bit) & 1) != 0)
                    missing[idx++] = unchecked((ushort)(baseSeq + 1 + bit));
            }
        }

        message = new NackFeedbackMessage(missing, lossPermille, ssrc, feedbackSeq, jitterUs);
        return true;
    }
}
