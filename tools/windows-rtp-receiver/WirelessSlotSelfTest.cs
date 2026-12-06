using System.Buffers.Binary;
using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Text;

internal static class WirelessSlotSelfTest
{
    internal static void Run()
    {
        const string id = "0123456789abcdef0123456789abcdef";
        var slot = new WirelessSlot(id);
        var now = Stopwatch.GetTimestamp();
        var peer = IPAddress.Parse("192.168.1.10");
        byte[] Request(byte operation, byte owner = 1, uint ssrc = 42) {
            var bytes = new byte[96]; "CSWS"u8.CopyTo(bytes); bytes[4] = 1; bytes[5] = operation;
            Random.Shared.NextBytes(bytes.AsSpan(8, 16)); Encoding.ASCII.GetBytes(id).CopyTo(bytes, 24);
            bytes[56] = owner; bytes[72] = owner;
            BinaryPrimitives.WriteUInt32BigEndian(bytes.AsSpan(88), ssrc); return bytes;
        }
        void Check(bool value, string message) { if (!value) throw new InvalidOperationException("Wireless slot: " + message); }
        byte Status(byte[] request, IPAddress? address = null, long? time = null) => slot.Handle(request, address ?? peer, time ?? now)![6];
        Check(Status(Request(1)) == 0, "available before claim");
        var claim = Request(2);
        var reply = slot.Handle(claim, peer, now)!;
        Check(reply[5] == 130 && reply[6] == 1 && reply.AsSpan(8).SequenceEqual(claim.AsSpan(8)), "claim and nonce correlation");
        Check(Status(Request(2)) == 1, "idempotent claim retry");
        Check(slot.Handle(Request(5), peer, now) is null, "old receiver can ignore the feedback operation");
        Check(slot.Handle(Request(5), peer, now, true)![6] == 1, "leased sender without fresh OBS video");
        Check(slot.Handle(Request(5), peer, now, true, 43)![6] == 1, "a different sender's frame cannot confirm this lease");
        Check(slot.Handle(Request(5), peer, now, true, 42)![6] == 5, "fresh OBS video from this lease");
        Check(slot.Handle(Request(5, 2), peer, now, true, 42)![6] == 2, "another lease cannot read live status");
        const ulong marker = (7UL << 32) | 1234;
        Check(Program.HasFreshObsVideo(marker, 7, 3233) && !Program.HasFreshObsVideo(marker, 7, 3234) &&
            !Program.HasFreshObsVideo(marker, 8, 1234) && !Program.HasFreshObsVideo(0, 0, 0), "OBS feedback age and stream epoch");
        Check(Program.HasFreshObsVideo((7UL << 32) | uint.MaxValue, 7, 4), "OBS feedback tick wraps safely");
        Check(Status(Request(2, 2)) == 2 && Status(Request(1)) == 2, "second phone cannot replace owner");
        var media = ReceiverSelfTest.Packet(1, 0, 0, [0x65, 0], true, true, 42);
        Check(slot.AcceptMedia(media, peer, now), "claimed SSRC accepted");
        var hevcMedia = ReceiverSelfTest.HevcPacket(1, 0, 0, [0x26, 0x01, 0x11], true, true, 42);
        Check(slot.AcceptMedia(hevcMedia, peer, now), "claimed HEVC PT=97 SSRC accepted");
        var unknownPt = ReceiverSelfTest.Packet(1, 0, 0, [0x65, 0], true, true, 42);
        unknownPt[1] = (byte)(98 | 128);
        Check(!slot.AcceptMedia(unknownPt, peer, now), "unknown payload type PT=98 rejected");
        Check(!slot.AcceptMedia(media, IPAddress.Loopback, now), "wrong peer rejected");
        media[11] = 43; Check(!slot.AcceptMedia(media, peer, now), "wrong SSRC rejected");
        var pcm = ReplayTest.AudioPacket(42, 0, 0);
        Check(slot.AcceptMedia(pcm, peer, now), "little-endian PCM SSRC");
        Check(Status(Request(4, 2)) == 2 && Status(Request(3, 2)) == 2, "foreign release and renew rejected");
        Check(Status(Request(3)) == 1 && Status(Request(4)) == 0, "owner renew/release");
        Check(!slot.AcceptMedia(pcm, peer, now), "released media rejected");
        Check(Status(Request(2, 2)) == 1, "next phone can claim after release");
        var later = now + Stopwatch.Frequency * 6;
        Check(Status(Request(1), time: later) == 0 && !slot.AcceptMedia(pcm, peer, later), "crashed phone lease expires");
        var wrongSlot = Request(2); wrongSlot[24] = (byte)'f';
        Check(Status(wrongSlot, time: later) == 3, "stale endpoint identity rejected");
        var malformed = Request(2); malformed[4] = 2;
        Check(slot.Handle(malformed, peer, now) is null && slot.Handle(claim.AsSpan(0, 95), peer, now) is null, "version/size rejection");
        Check(!Program.Options.TryParse(["--port", "0"], out _, out _), "legacy port zero rejected");
        Check(Program.Options.TryParse(["--automatic-wireless", "--slot-id", id, "--slot-name-hex", "43616d2041", "--port", "0"], out var options, out _) && options.SlotName == "Cam A", "automatic port/name CLI");
        Check(!Program.Options.TryParse(["--automatic-wireless", "--slot-id", id, "--slot-name-hex", "43", "--bind", "127.0.0.1"], out _, out _), "automatic mode refuses explicit bind");
        Console.WriteLine("PASS: wireless slot nonce/identity, exclusive claim, RTP/PCM peer/SSRC filtering, renew/release/expiry, malformed packets and automatic CLI.");
        RealReceiver(id);
    }

    private static void RealReceiver(string id)
    {
        var info = new ProcessStartInfo(Environment.ProcessPath!) { UseShellExecute = false, CreateNoWindow = true,
            RedirectStandardOutput = true, RedirectStandardError = true };
        if (Path.GetFileNameWithoutExtension(Environment.ProcessPath!).Equals("dotnet", StringComparison.OrdinalIgnoreCase))
            info.ArgumentList.Add(typeof(Program).Assembly.Location);
        foreach (var arg in new[] { "--automatic-wireless", "--slot-id", id, "--slot-name-hex", "43616d2041", "--port", "0", "--duration-seconds", "4" }) info.ArgumentList.Add(arg);
        using var process = Process.Start(info)!;
        var stderr = process.StandardError.ReadToEndAsync();
        try {
            process.StandardOutput.ReadLineAsync().WaitAsync(TimeSpan.FromSeconds(8)).GetAwaiter().GetResult();
            var listening = process.StandardOutput.ReadLineAsync().WaitAsync(TimeSpan.FromSeconds(3)).GetAwaiter().GetResult()!;
            var port = int.Parse(listening.Split(':')[1].Split(' ')[0]);
            if (port == 0) throw new InvalidOperationException("Automatic port was not allocated.");
            using var socket = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp) { ReceiveTimeout = 2000 };
            socket.Connect(IPAddress.Loopback, port);
            var request = new byte[96]; "CSWS"u8.CopyTo(request); request[4] = 1;
            Random.Shared.NextBytes(request.AsSpan(8, 16)); Encoding.ASCII.GetBytes(id).CopyTo(request, 24);
            request[56] = 1; request[72] = 1; BinaryPrimitives.WriteUInt32BigEndian(request.AsSpan(88), 42);
            byte Exchange(byte op, byte owner = 1) {
                request[5] = op; request[56] = owner;
                Random.Shared.NextBytes(request.AsSpan(8, 16)); socket.Send(request);
                var reply = new byte[97]; var size = socket.Receive(reply);
                if (size != 96 || reply[5] != (op | 128) || !reply.AsSpan(8, 88).SequenceEqual(request.AsSpan(8)))
                    throw new InvalidOperationException("Real UDP slot response correlation.");
                return reply[6];
            }
            if (Exchange(1) != 0 || Exchange(2) != 1 || Exchange(2, 2) != 2 || Exchange(3) != 1 || Exchange(4) != 0)
                throw new InvalidOperationException("Real receiver claim/renew/release isolation.");
            var output = process.StandardOutput.ReadToEndAsync();
            if (!process.WaitForExit(8000) || process.ExitCode != 0)
                throw new InvalidOperationException("Real wireless receiver failed: " + stderr.GetAwaiter().GetResult());
            output.GetAwaiter().GetResult();
            Console.WriteLine("PASS: real automatic receiver allocates a UDP port and answers correlated status/claim/busy/renew/release exchanges; timed cleanup.");
        } finally { if (!process.HasExited) { process.Kill(true); process.WaitForExit(3000); } }
    }
}
