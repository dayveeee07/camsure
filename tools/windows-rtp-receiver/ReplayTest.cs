using System.Buffers.Binary;
using System.Net;
using System.Net.Sockets;
using System.Diagnostics;

// Host-only test sender. Synthetic H.264 from the native decoder probe; no phone proof.
internal static class ReplayTest
{
    public static int Run(string fixture, int port, bool audio = false, string? slotId = null, bool induceLoss = true, bool confirmFeedback = false)
    {
        var units = new List<(byte[] Bytes, bool Key)>();
        using (var file = File.OpenRead(fixture))
        {
            while (file.Position < file.Length)
            {
                var header = new byte[48]; file.ReadExactly(header);
                var length = BinaryPrimitives.ReadInt32LittleEndian(header.AsSpan(8));
                var configLength = BinaryPrimitives.ReadInt32LittleEndian(header.AsSpan(12));
                if (length is < 1 or > 2 * 1024 * 1024 || configLength is < 0 or > 65536) throw new InvalidDataException();
                var bytes = new byte[configLength + length]; file.ReadExactly(bytes);
                units.Add((bytes, (BinaryPrimitives.ReadUInt32LittleEndian(header.AsSpan(16)) & 1) != 0));
            }
        }
        using var socket = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp);
        var destination = new IPEndPoint(IPAddress.Loopback, port);
        using var setup = slotId is null ? null : new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp) { ReceiveTimeout = 1000 };
        setup?.Connect(destination);
        var owner = new byte[32]; System.Security.Cryptography.RandomNumberGenerator.Fill(owner);
        byte Slot(byte operation, uint stream) {
            if (slotId is null) return 0;
            var request = new byte[96]; "CSWS"u8.CopyTo(request); request[4] = 1; request[5] = operation;
            System.Security.Cryptography.RandomNumberGenerator.Fill(request.AsSpan(8, 16));
            System.Text.Encoding.ASCII.GetBytes(slotId).CopyTo(request, 24); owner.CopyTo(request, 56);
            BinaryPrimitives.WriteUInt32BigEndian(request.AsSpan(88), stream);
            setup!.Send(request); var reply = new byte[97];
            int count;
            try { count = setup.Receive(reply); }
            catch (SocketException error) { throw new InvalidOperationException($"Wireless slot operation {operation} got no response on {port}.", error); }
            if (count != 96 || reply[5] != (operation | 128) ||
                (reply[6] != (operation == 4 ? 0 : 1) && (operation != 5 || reply[6] != 5)) ||
                !reply.AsSpan(8, 88).SequenceEqual(request.AsSpan(8))) throw new InvalidOperationException("Synthetic wireless slot handshake failed.");
            return reply[6];
        }
        ushort sequence = 0;
        for (uint run = 1; run <= 2; run++)
        {
            Slot(2, run);
            if (confirmFeedback && Slot(5, run) != 1) throw new InvalidOperationException("OBS reported live video before receiving this stream.");
            var sawLive = false;
            var clock = Stopwatch.StartNew();
            var nextRenew = 1.0;
            var audioIndex = 0;
            for (var cycle = 0; cycle < 3; cycle++)
            for (var index = 0; index < units.Count; index++)
            {
                var unit = units[index]; var nals = Split(unit.Bytes);
                if (clock.Elapsed.TotalSeconds >= nextRenew) {
                    sawLive |= Slot(confirmFeedback ? (byte)5 : (byte)3, run) == 5;
                    nextRenew = clock.Elapsed.TotalSeconds + 1;
                }
                long pts = 1_000_000 + ((long)cycle * units.Count + index) * 33_333;
                uint timestamp = (uint)Math.Round((pts - 1_000_000) * .09, MidpointRounding.AwayFromZero);
                for (var n = 0; n < nals.Count; n++)
                {
                    var nal = nals[n];
                    if (nal.Length <= 1100)
                    {
                        var packet = ReceiverSelfTest.Packet(++sequence, timestamp, pts, nal, n == nals.Count - 1, unit.Key, run);
                        if (induceLoss && run == 1 && cycle == 1 && index == 10 && n == nals.Count - 1 && !unit.Key)
                        { Console.WriteLine("Synthetic induced RTP packet loss"); continue; }
                        socket.SendTo(packet, destination);
                    }
                    else
                    {
                        for (var offset = 1; offset < nal.Length;)
                        {
                            var count = Math.Min(1098, nal.Length - offset);
                            var payload = new byte[count + 2];
                            payload[0] = (byte)((nal[0] & 0xe0) | 28);
                            payload[1] = (byte)((nal[0] & 31) | (offset == 1 ? 128 : 0) | (offset + count == nal.Length ? 64 : 0));
                            nal.AsSpan(offset, count).CopyTo(payload.AsSpan(2));
                            var packet = ReceiverSelfTest.Packet(++sequence, timestamp, pts, payload, n == nals.Count - 1 && offset + count == nal.Length, unit.Key, run);
                            socket.SendTo(packet, destination); offset += count;
                        }
                    }
                }
                var deadline = ((long)cycle * units.Count + index + 1) / 30.0;
                while (clock.Elapsed.TotalSeconds < deadline) {
                    while (audio && clock.Elapsed.TotalSeconds >= audioIndex * .01) {
                        var muted = audioIndex % 200 >= 150;
                        var packet = AudioPacket(run, audioIndex, 1_000_000 + audioIndex * 10_002L, muted); // 200 ppm sample-clock drift
                        if (audioIndex % 103 != 70) socket.SendTo(packet, destination); // bounded missing-block concealment
                        if (audioIndex % 101 == 60) socket.SendTo(packet, destination); // duplicate
                        audioIndex++;
                    }
                    Thread.Sleep(1);
                }
            }
            Slot(4, run);
            if (confirmFeedback && !sawLive) throw new InvalidOperationException("Fresh video never made it back through the OBS confirmation reply.");
            if (run == 1) { Console.WriteLine("Synthetic sender pause/restart (new stream identity)"); Thread.Sleep(1900); sequence = 0; }
        }
        if (confirmFeedback) Console.WriteLine("PASS: OBS feedback distinguished Sending and Live for two successive camera epochs.");
        Console.WriteLine("PASS: synthetic 1080p RTP replay sent with FU-A and stream stop/restart.");
        return 0;
    }
    internal static byte[] AudioPacket(uint stream, int sequence, long pts, bool muted = false)
    {
        var packet = new byte[992];
        BinaryPrimitives.WriteUInt32LittleEndian(packet, 0x50415343);
        BinaryPrimitives.WriteUInt32LittleEndian(packet.AsSpan(4), 1);
        BinaryPrimitives.WriteUInt32LittleEndian(packet.AsSpan(8), stream);
        BinaryPrimitives.WriteInt32LittleEndian(packet.AsSpan(12), sequence);
        BinaryPrimitives.WriteInt64LittleEndian(packet.AsSpan(16), pts);
        BinaryPrimitives.WriteInt32LittleEndian(packet.AsSpan(24), 480);
        BinaryPrimitives.WriteInt32LittleEndian(packet.AsSpan(28), muted ? 1 : 0);
        for (var i = 0; i < 480; i++) BinaryPrimitives.WriteInt16LittleEndian(packet.AsSpan(32 + i * 2),
            muted ? (short)0 : (short)(Math.Sin(i * Math.PI * 2 / 48) * 8192));
        return packet;
    }
    private static List<byte[]> Split(byte[] bytes)
    {
        var result = new List<byte[]>(); var starts = new List<(int Offset, int Prefix)>();
        for (var i = 0; i + 3 < bytes.Length; i++)
        {
            if (bytes[i] != 0 || bytes[i + 1] != 0) continue;
            var prefix = bytes[i + 2] == 1 ? 3 : bytes[i + 2] == 0 && bytes[i + 3] == 1 ? 4 : 0;
            if (prefix == 0) continue;
            starts.Add((i, prefix)); i += prefix - 1;
        }
        for (var n = 0; n < starts.Count; n++)
        {
            var start = starts[n].Offset + starts[n].Prefix; var end = n + 1 < starts.Count ? starts[n + 1].Offset : bytes.Length;
            result.Add(bytes.AsSpan(start, end - start).ToArray());
        }
        return result;
    }
}
