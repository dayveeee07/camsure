using System.Buffers.Binary;
using System.Diagnostics;
using System.Net;
using System.Text;

// Small, versioned setup messages on the existing UDP media port. Owned by the
// receiver loop: no locks, queues, media buffering or camera singleton required.
internal sealed class WirelessSlot(string id)
{
    internal const int Size = 96;
    private readonly byte[] slot = Encoding.ASCII.GetBytes(id);
    private byte[]? owner;
    private IPAddress? peer;
    private uint ssrc;
    private long expires;
    private const double LeaseSeconds = 5;

    internal static bool IsMessage(ReadOnlySpan<byte> data) => data.Length >= 4 && data[..4].SequenceEqual("CSWS"u8);

    internal byte[]? Handle(ReadOnlySpan<byte> request, IPAddress address, long now,
        bool feedbackAvailable = false, uint? liveSsrc = null)
    {
        if (request.Length != Size || !IsMessage(request) || request[4] != 1 ||
            request[5] is < 1 or > 5 || (request[5] == 5 && !feedbackAvailable) || request[6] != 0 || request[7] != 0 ||
            !request[92..].SequenceEqual(new byte[4])) return null;
        Expire(now);
        var operation = request[5];
        var response = request.ToArray();
        response[5] |= 0x80;
        slot.CopyTo(response, 24);
        var sameSlot = request.Slice(24, 32).SequenceEqual(slot);
        var sameOwner = owner is not null && address.Equals(peer) &&
            request.Slice(56, 36).SequenceEqual(owner);
        byte status;
        if (operation == 1) status = owner is null ? (byte)0 : (byte)2;
        else if (!sameSlot) status = 3;
        else if (operation == 2 && (owner is null || sameOwner)) {
            owner = request.Slice(56, 36).ToArray();
            peer = address;
            ssrc = BinaryPrimitives.ReadUInt32BigEndian(request[88..]);
            expires = now + (long)(LeaseSeconds * Stopwatch.Frequency);
            status = 1;
        } else if (operation is 3 or 5 && sameOwner) {
            expires = now + (long)(LeaseSeconds * Stopwatch.Frequency);
            status = operation == 5 && liveSsrc == ssrc ? (byte)5 : (byte)1;
        } else if (operation == 4 && sameOwner) {
            owner = null; peer = null;
            status = 0;
        } else status = owner is null ? (byte)4 : (byte)2;
        response[6] = status;
        return response;
    }

    internal bool AcceptMedia(ReadOnlySpan<byte> data, IPAddress address, long now)
    {
        Expire(now);
        if (owner is null || !address.Equals(peer)) return false;
        if (data.Length >= 4 && data[..4].SequenceEqual("CSAP"u8))
            return data.Length >= 12 && BinaryPrimitives.ReadUInt32LittleEndian(data[8..]) == ssrc;
        if (data.Length >= 4 && data[..4].SequenceEqual("CSAO"u8))
            return data.Length >= 40 && BinaryPrimitives.ReadUInt32LittleEndian(data[8..]) == ssrc;
        return data.Length >= 12 && (data[0] >> 6) == 2 && (data[1] & 0x7f) is 96 or 97 &&
            BinaryPrimitives.ReadUInt32BigEndian(data[8..]) == ssrc;
    }

    internal bool Reserved => owner is not null;

    internal bool Expire(long now) { if (owner is not null && now >= expires) { owner = null; peer = null; return true; } return false; }
}
