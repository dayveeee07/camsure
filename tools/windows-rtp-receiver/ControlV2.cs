using System.Buffers.Binary;
using System.Globalization;
using System.Text;

internal sealed record ControlFrameV2(ushort Type, uint Ssrc, Dictionary<string, string> Fields)
{
    public const uint Magic = 0x43534332; // "CSC2"
    public const uint ZoomMagic = 0x43535A31; // "CSZ1"
    public const ushort Version = 1;
    public const int HeaderSize = 16;
    public const int MaxPayload = 1024;

    public const ushort TypeHello = 1;
    public const ushort TypeStatus = 2;
    public const ushort TypeCommand = 3;
    public const ushort TypeAck = 4;
    public const ushort TypePoll = 5;

    public static string SanitizeValue(string? raw, int maxBytes)
    {
        if (string.IsNullOrEmpty(raw) || maxBytes <= 0) return "";
        var sb = new StringBuilder(raw.Length);
        foreach (var ch in raw)
        {
            if (ch == '\r' || ch == '\n' || ch == '=' || ch < 0x20 || ch == 0x7f) continue;
            sb.Append(ch);
        }
        var clean = sb.ToString().Trim();
        if (Encoding.UTF8.GetByteCount(clean) <= maxBytes) return clean;
        int end = clean.Length;
        while (end > 0 && Encoding.UTF8.GetByteCount(clean.AsSpan(0, end)) > maxBytes) end--;
        return clean[..end];
    }

    public static bool IsValidKey(string key)
    {
        if (string.IsNullOrEmpty(key)) return false;
        foreach (var ch in key)
        {
            if (!((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '_')) return false;
        }
        return true;
    }

    public byte[] Encode()
    {
        var sb = new StringBuilder();
        foreach (var (key, value) in Fields)
        {
            if (!IsValidKey(key)) throw new InvalidDataException($"Invalid CSC2 key: {key}");
            sb.Append(key).Append('=').Append(SanitizeValue(value, MaxPayload)).Append('\n');
        }
        var payload = Encoding.UTF8.GetBytes(sb.ToString());
        if (payload.Length > MaxPayload) throw new InvalidDataException("CSC2 payload too large");
        var frame = new byte[HeaderSize + payload.Length];
        BinaryPrimitives.WriteUInt32BigEndian(frame.AsSpan(0, 4), Magic);
        BinaryPrimitives.WriteUInt16BigEndian(frame.AsSpan(4, 2), Version);
        BinaryPrimitives.WriteUInt16BigEndian(frame.AsSpan(6, 2), Type);
        BinaryPrimitives.WriteUInt32BigEndian(frame.AsSpan(8, 4), Ssrc);
        BinaryPrimitives.WriteUInt32BigEndian(frame.AsSpan(12, 4), (uint)payload.Length);
        payload.CopyTo(frame, HeaderSize);
        return frame;
    }

    public static ControlFrameV2 Decode(ReadOnlySpan<byte> bytes)
    {
        if (bytes.Length < HeaderSize) throw new InvalidDataException("Truncated CSC2 header");
        if (BinaryPrimitives.ReadUInt32BigEndian(bytes[..4]) != Magic) throw new InvalidDataException("Invalid CSC2 magic");
        var version = BinaryPrimitives.ReadUInt16BigEndian(bytes.Slice(4, 2));
        var type = BinaryPrimitives.ReadUInt16BigEndian(bytes.Slice(6, 2));
        var ssrc = BinaryPrimitives.ReadUInt32BigEndian(bytes.Slice(8, 4));
        var length = BinaryPrimitives.ReadUInt32BigEndian(bytes.Slice(12, 4));
        if (version != Version || type is < TypeHello or > TypePoll || length > MaxPayload)
            throw new InvalidDataException("Invalid CSC2 header fields");
        if (bytes.Length != HeaderSize + (int)length) throw new InvalidDataException("CSC2 length mismatch");
        return new ControlFrameV2(type, ssrc, DecodePayload(bytes.Slice(HeaderSize, (int)length)));
    }

    public static Dictionary<string, string> DecodePayload(ReadOnlySpan<byte> payload)
    {
        if (payload.Length > MaxPayload) throw new InvalidDataException("CSC2 payload too large");
        var text = Encoding.UTF8.GetString(payload);
        var fields = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (var line in text.Split('\n'))
        {
            if (line.Length == 0) continue;
            var eq = line.IndexOf('=');
            if (eq <= 0) throw new InvalidDataException("Malformed CSC2 payload line");
            var key = line[..eq];
            if (!IsValidKey(key)) throw new InvalidDataException("Invalid CSC2 payload key");
            fields[key] = line[(eq + 1)..];
        }
        return fields;
    }

    public static async Task<uint> ReadMagicAsync(Stream stream, CancellationToken stop)
    {
        var magicBytes = new byte[4];
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(stop);
        timeout.CancelAfter(2000);
        await stream.ReadExactlyAsync(magicBytes, timeout.Token);
        return BinaryPrimitives.ReadUInt32BigEndian(magicBytes);
    }

    public static async Task<ControlFrameV2> ReadAfterMagicAsync(Stream stream, CancellationToken stop)
    {
        var rest = new byte[HeaderSize - 4];
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(stop);
        timeout.CancelAfter(2000);
        await stream.ReadExactlyAsync(rest, timeout.Token);
        var version = BinaryPrimitives.ReadUInt16BigEndian(rest.AsSpan(0, 2));
        var type = BinaryPrimitives.ReadUInt16BigEndian(rest.AsSpan(2, 2));
        var ssrc = BinaryPrimitives.ReadUInt32BigEndian(rest.AsSpan(4, 4));
        var length = BinaryPrimitives.ReadUInt32BigEndian(rest.AsSpan(8, 4));
        if (version != Version || type is < TypeHello or > TypePoll || length > MaxPayload)
            throw new InvalidDataException("Invalid CSC2 header fields");
        var payload = new byte[length];
        if (length > 0) await stream.ReadExactlyAsync(payload, timeout.Token);
        return new ControlFrameV2(type, ssrc, DecodePayload(payload));
    }

    public static async Task WriteAsync(Stream stream, ControlFrameV2 frame, CancellationToken stop)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(stop);
        timeout.CancelAfter(1000);
        await stream.WriteAsync(frame.Encode(), timeout.Token);
    }

    public static bool TryExtractZoom(ControlFrameV2 frame, out ZoomMessage zoom)
    {
        zoom = new ZoomMessage(frame.Type, frame.Ssrc);
        if (!frame.Fields.TryGetValue("nonce", out var nonceText) || !ulong.TryParse(nonceText, NumberStyles.Integer, CultureInfo.InvariantCulture, out var nonce))
            return false;
        uint req = 0;
        if (frame.Fields.TryGetValue("req", out var reqText) && !uint.TryParse(reqText, NumberStyles.Integer, CultureInfo.InvariantCulture, out req))
            return false;
        float F(string key, float fallback) =>
            frame.Fields.TryGetValue(key, out var raw) && float.TryParse(raw, NumberStyles.Float, CultureInfo.InvariantCulture, out var v) ? v : fallback;
        float reported = float.NaN;
        if (frame.Fields.TryGetValue("zrep", out var repRaw) && !string.Equals(repRaw, "nan", StringComparison.OrdinalIgnoreCase))
        {
            if (!float.TryParse(repRaw, NumberStyles.Float, CultureInfo.InvariantCulture, out reported)) return false;
        }
        uint status = 4;
        if (frame.Fields.TryGetValue("zst", out var stRaw) && (!uint.TryParse(stRaw, NumberStyles.Integer, CultureInfo.InvariantCulture, out status) || status > 4))
            return false;
        zoom = new ZoomMessage(
            Type: frame.Type,
            Ssrc: frame.Ssrc,
            Request: req,
            Nonce: nonce,
            Minimum: F("zmin", 0f),
            Maximum: F("zmax", 0f),
            Requested: F("zreq", 1f),
            Submitted: F("zsub", 1f),
            Reported: reported,
            Status: status);
        if (!float.IsFinite(zoom.Minimum) || !float.IsFinite(zoom.Maximum) || !float.IsFinite(zoom.Requested) ||
            !float.IsFinite(zoom.Submitted) || float.IsInfinity(zoom.Reported))
            return false;
        return true;
    }

    public static Dictionary<string, string> BuildStatusFields(
        ZoomMessage zoom,
        IReadOnlyDictionary<string, string> health,
        bool phoneV2,
        long packetGaps,
        long kfRequests)
    {
        var fields = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (var (k, v) in health)
        {
            if (IsValidKey(k)) fields[k] = v;
        }
        fields["nonce"] = zoom.Nonce.ToString(CultureInfo.InvariantCulture);
        fields["req"] = zoom.Request.ToString(CultureInfo.InvariantCulture);
        fields["zmin"] = zoom.Minimum.ToString("0.####", CultureInfo.InvariantCulture);
        fields["zmax"] = zoom.Maximum.ToString("0.####", CultureInfo.InvariantCulture);
        fields["zreq"] = zoom.Requested.ToString("0.####", CultureInfo.InvariantCulture);
        fields["zsub"] = zoom.Submitted.ToString("0.####", CultureInfo.InvariantCulture);
        fields["zrep"] = float.IsNaN(zoom.Reported) ? "nan" : zoom.Reported.ToString("0.####", CultureInfo.InvariantCulture);
        fields["zst"] = zoom.Status.ToString(CultureInfo.InvariantCulture);
        fields["v2"] = phoneV2 ? "1" : "0";
        fields["gaps"] = Math.Max(0, packetGaps).ToString(CultureInfo.InvariantCulture);
        fields["kfreq"] = Math.Max(0, kfRequests).ToString(CultureInfo.InvariantCulture);
        return fields;
    }
}
