using System.Net;
using System.Net.Sockets;
using System.Diagnostics;

internal static class UsbNetworkSelfTest
{
    private sealed class Sink : IEncodedVideoSink
    {
        public List<EncodedVideoAccessUnit> Units { get; } = [];
        public void Submit(EncodedVideoAccessUnit unit) => Units.Add(unit);
    }
    internal static void Run()
    {
        void Require(bool value, string label) { if (!value) throw new InvalidOperationException(label); }
        var timing = new ReceiveTimingStats();
        var t = Stopwatch.Frequency;
        timing.Received(t, t, 1200);
        timing.BeforeReceive(t + Stopwatch.Frequency / 100);
        timing.Received(t, t, 1200);
        Require(timing.Report().Contains("receive-bucket-1ms-max=2400bytes"), "Receive burst accounting");
        Require(timing.Report().Contains("receive-service-max=10"), "Service pause measurement");
        timing.Idle();
        timing.BeforeReceive(t + Stopwatch.Frequency);
        Require(timing.Report().Contains("receive-service-max=10"), "Network idle excluded from service pause");
        using (var entered = new ManualResetEventSlim())
        using (var release = new ManualResetEventSlim()) {
            var writer = new LatestTelemetryWriter(_ => { entered.Set(); release.Wait(); });
            try {
                writer.Publish("first");
                Require(entered.Wait(1000), "Telemetry worker start");
                for (var i = 0; i < 1000; i++) writer.Publish("snapshot " + i);
                Require(writer.Replaced == 999, "Blocked telemetry remains bounded to one pending snapshot without blocking producer");
            } finally { release.Set(); writer.Dispose(); }
        }
        var local = IPAddress.Parse("192.0.2.1"); var peer = IPAddress.Parse("192.0.2.2");
        var selected = new UsbNetworkSelection("fixture", "Simulated", local, 24);
        Require(UsbNetworkSelection.Select([selected], "fixture", local, peer) == selected, "Explicit selection");
        void Rejected(Action action) { try { action(); } catch (ArgumentException) { return; } throw new InvalidOperationException("Unsafe selection accepted"); }
        Rejected(() => UsbNetworkSelection.Select([selected, selected], "fixture", local, peer));
        Rejected(() => UsbNetworkSelection.Select([], "fixture", local, peer));
        Rejected(() => UsbNetworkSelection.Select([selected], "fixture", local, IPAddress.Parse("192.0.2.255")));
        Rejected(() => UsbNetworkSelection.Select([selected], "fixture", local, IPAddress.Parse("198.51.100.2")));
        Require(UsbNetworkSelection.AcceptPeer(peer, new IPEndPoint(peer, 12345)), "Expected peer");
        Require(!UsbNetworkSelection.AcceptPeer(peer, new IPEndPoint(local, 12345)), "Foreign peer rejected before RTP");
        Require(Program.Options.TryParse([], out var lan, out _) && !lan.Usb && lan.BindAddress.Equals(IPAddress.Any) && lan.Port == 5004, "LAN defaults");
        Require(!Program.Options.TryParse(["--transport", "usb"], out _, out _), "USB wildcard forbidden");
        Require(!Program.Options.TryParse(["--receive-buffer-kib", "256"], out _, out _), "USB buffer override cannot alter LAN defaults");
        Require(!Program.Options.TryParse(["--receive-buffer-kib", "257"], out _, out _), "Receive buffer cap");
        Require(Program.Options.TryParse(["--transport", "usb", "--adapter", "fixture", "--bind", "192.0.2.1", "--peer", "192.0.2.2", "--receive-buffer-kib", "256"], out var trial, out _) && trial.ReceiveBufferKiB == 256, "Explicit USB burst-buffer trial");
        Require(Program.Options.TryParse(["--transport", "usb", "--adapter", "fixture", "--bind", "192.0.2.1", "--peer", "192.0.2.2"], out var usb, out _) && usb.Usb, "USB CLI");
        using (var socket = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp)) {
            socket.Bind(new IPEndPoint(IPAddress.Loopback, 0));
            Require(((IPEndPoint)socket.LocalEndPoint!).Address.Equals(IPAddress.Loopback), "Explicit socket bind (host only)");
            Require(!socket.Poll(1000, SelectMode.SelectRead), "Readiness idle without receive cancellation");
            using var sender = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp);
            var target = socket.LocalEndPoint!;
            for (var i = 0; i < 128; i++) {
                sender.SendTo(new byte[] { (byte)i }, target);
                Require(socket.Poll(1_000_000, SelectMode.SelectRead), "Readiness sees sent packet");
                EndPoint from = new IPEndPoint(IPAddress.Any, 0);
                var data = new byte[2];
                Require(socket.ReceiveFrom(data, ref from) == 1 && data[0] == i, "Readiness receive preserves datagram sequence");
            }
        }
        var nonce = new string('a', 32);
        Require(UsbReceiverDiscovery.Response("CSUSB1?|" + nonce, 5004, "Studio PC")?.StartsWith("CSUSB1!|" + nonce + "|5004|") == true, "USB nonce/port/name response");
        Require(UsbReceiverDiscovery.Response("CSUSB1?|bad", 5004, "PC") is null &&
            UsbReceiverDiscovery.Response("CSUSB1?|" + nonce + "|extra", 5004, "PC") is null &&
            UsbReceiverDiscovery.Response("CSUSB1?|" + new string('z', 32), 5004, "PC") is null, "Malformed discovery rejected");
        Require(UsbNetworkSelection.ResolvePeer([selected], "fixture", local, [peer]).Equals(peer), "Automatic gateway validated on selected subnet");
        Rejected(() => UsbNetworkSelection.ResolvePeer([selected], "fixture", local, []));
        Rejected(() => UsbNetworkSelection.ResolvePeer([selected], "fixture", local, [peer, local]));
        Rejected(() => UsbNetworkSelection.ResolvePeer([selected], "fixture", local, [IPAddress.Parse("198.51.100.2")]));
        Rejected(() => UsbNetworkSelection.ResolvePeer([selected, new("other", "Overlap", IPAddress.Parse("192.0.2.3"), 24)], "fixture", local, [peer]));
        Require(Program.Options.TryParse(["--transport", "usb", "--adapter", "fixture", "--bind", "192.0.2.1", "--peer-auto"], out var automatic, out _) && automatic.AutoPeer, "Automatic USB CLI");
        Require(!Program.Options.TryParse(["--peer-auto"], out _, out _) &&
            !Program.Options.TryParse(["--transport", "usb", "--adapter", "fixture", "--bind", "192.0.2.1", "--peer-auto", "--peer", "192.0.2.2"], out _, out _), "Automatic mode scope and conflicting peer rejected");
        Require(!Program.Options.TryParse(["--transport", "usb", "--adapter", "fixture", "--bind", "192.0.2.1", "--peer-auto", "--port", "5003"], out _, out _), "Discovery/media port collision rejected");
        DiscoverySocketTest(Require);
        var sink = new Sink(); var receiver = new RtpH264Receiver(sink, 100, true);
        void Send(uint stream, ushort sequence, byte[] nal, bool marker) {
            var p = ReceiverSelfTest.Packet(sequence, 0, 100, nal, marker, true, stream);
            receiver.Process(p, p.Length, Stopwatch.GetTimestamp());
        }
        Send(1, 1, [0x67, 1], false); Send(1, 2, [0x68, 2], false); Send(1, 3, [0x65, 3], true);
        var first = sink.Units.Single();
        Send(2, 1, [0x67, 4], false); Send(2, 2, [0x68, 5], false); Send(2, 3, [0x65, 6], true);
        Require(sink.Units.Count == 2 && sink.Units[^1].SessionId != first.SessionId && sink.Units[^1].Discontinuity, "Fresh generation/config/IDR");
        Send(1, 4, [0x65, 9], true);
        Require(sink.Units.Count == 2, "Retired SSRC cannot revive stale video");
        var partial = ReceiverSelfTest.Packet(4, 3000, 33433, [0x7c, 0x85, 1], false, true, 2);
        var now = Stopwatch.GetTimestamp(); receiver.Process(partial, partial.Length, now);
        receiver.ExpireStaleAccessUnit(now + Stopwatch.Frequency / 5);
        Require(receiver.FormatReport(TimeSpan.FromSeconds(1)).Contains("stale-AUs=1"), "USB partial AU expires at 100ms");
        Console.WriteLine("PASS: simulated USB selection/ambiguity/subnet, peer isolation, host bind, LAN defaults, generation/discontinuity, retired SSRC and 100ms expiry. No physical USB claim.");
    }
    private static void DiscoverySocketTest(Action<bool, string> require)
    {
        var link = UsbNetworkSelection.Enumerate().FirstOrDefault(a => a.PrefixLength is >= 1 and <= 30);
        if (link is null) { Console.WriteLine("SKIP: discovery socket test needs an up Ethernet IPv4 adapter."); return; }
        // Self-hosted socket test intentionally uses the host as both endpoints;
        // it does not certify a physical USB adapter or Android route.
        using var client = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp);
        client.Bind(new IPEndPoint(link.Address, 0)); client.EnableBroadcast = true; client.ReceiveTimeout = 2000;
        var value = System.Buffers.Binary.BinaryPrimitives.ReadUInt32BigEndian(link.Address.GetAddressBytes());
        var mask = (uint)((1UL << (32 - link.PrefixLength)) - 1);
        var bytes = new byte[4]; System.Buffers.Binary.BinaryPrimitives.WriteUInt32BigEndian(bytes, value | mask);
        var target = new IPEndPoint(new IPAddress(bytes), UsbReceiverDiscovery.Port);
        var query = System.Text.Encoding.ASCII.GetBytes("CSUSB1?|" + new string('b', 32));
        using (var first = new UsbReceiverDiscovery(link, link.Address, 55001))
        using (var second = new UsbReceiverDiscovery(link, link.Address, 55002)) {
            client.SendTo(query, target);
            var ports = new HashSet<int>();
            for (var i = 0; i < 2; i++) {
                EndPoint sender = new IPEndPoint(IPAddress.Any, 0); var response = new byte[512];
                var length = client.ReceiveFrom(response, ref sender);
                require(((IPEndPoint)sender).Address.Equals(link.Address), "Discovery reply uses selected address");
                var parts = System.Text.Encoding.UTF8.GetString(response, 0, length).Split('|');
                require(parts.Length == 4 && parts[1] == new string('b', 32), "Socket response nonce preserved");
                ports.Add(int.Parse(parts[2]));
            }
            require(ports.SetEquals([55001, 55002]), "Two source receivers share discovery without stealing replies");
        }
        using (var foreign = new UsbReceiverDiscovery(link, IPAddress.Parse("192.0.2.254"), 55003)) {
            client.SendTo(query, target);
            require(!client.Poll(300_000, SelectMode.SelectRead), "Discovery rejects unexpected peer");
        }
        Console.WriteLine("PASS: host broadcast discovery, two receiver replies, selected reply address, nonce, peer rejection and socket teardown/rebind. No physical USB claim.");
    }
}
