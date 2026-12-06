using System.Buffers.Binary;
using System.Diagnostics;
using System.IO.MemoryMappedFiles;
using System.Net;
using System.Net.Sockets;

internal static class Program
{
    private static int Main(string[] args)
    {
        try { return Run(args); }
        catch (Exception error) {
            Console.Error.WriteLine("Connection failure: " + error.Message);
            return 1;
        }
    }

    private static int Run(string[] args)
    {
        if (args.SequenceEqual(new[] { "--list-adapters" })) {
            foreach (var a in UsbNetworkSelection.Enumerate()) Console.WriteLine($"{a.AdapterId} | {a.AdapterName} | {a.Address}/{a.PrefixLength} (confirm USB adapter)");
            return 0;
        }
        if (args.SequenceEqual(new[] { "--self-test" })) return ReceiverSelfTest.Run();
        if (args.Length == 2 && args[0] == "--zoom-native-test") return ZoomControlSelfTest.Native(args[1]);
        if (args.Length == 4 && args[0] == "--zoom-obs-test") return ZoomControlSelfTest.Native(args[1], args[2], args[3]);
        if (args.Length == 3 && args[0] == "--replay-test" && int.TryParse(args[2], out var testPort)) return ReplayTest.Run(args[1], testPort);
        if (args.Length == 3 && args[0] == "--replay-av-test" && int.TryParse(args[2], out var avPort)) return ReplayTest.Run(args[1], avPort, true);
        if (args.Length == 3 && args[0] == "--replay-av-hot-test" && int.TryParse(args[2], out var hotPort)) return ReplayTest.Run(args[1], hotPort, true, induceLoss: false);
        if (args.Length == 4 && args[0] == "--replay-wireless-feedback-test" && int.TryParse(args[2], out var feedbackPort) && args[3].Length == 32 && args[3].All(char.IsAsciiHexDigit))
            return ReplayTest.Run(args[1], feedbackPort, slotId: args[3], induceLoss: false, confirmFeedback: true);
        if (args.Length == 4 && args[0] is "--replay-test" or "--replay-av-test" or "--replay-av-hot-test" && int.TryParse(args[2], out var wirelessPort) && args[3].Length == 32 && args[3].All(char.IsAsciiHexDigit))
            return ReplayTest.Run(args[1], wirelessPort, args[0] != "--replay-test", args[3], args[0] != "--replay-av-hot-test");
        if (!Options.TryParse(args, out var options, out var error))
        {
            Console.Error.WriteLine(error);
            Console.Error.WriteLine("Usage: dotnet run --project tools/windows-rtp-receiver -- [--bind 0.0.0.0] [--port 5004] [--duration-seconds N]");
            return 2;
        }

        UsbNetworkSelection? usb = null;
        if (options.Usb) {
            if (options.AutoPeer) options = options with { Peer = UsbNetworkSelection.ResolvePeer(options.AdapterId!, options.BindAddress) };
            try { usb = UsbNetworkSelection.Select(UsbNetworkSelection.Enumerate(), options.AdapterId!, options.BindAddress, options.Peer!); }
            catch (ArgumentException e) { Console.Error.WriteLine(e.Message); return 2; }
        }
        var profileSettings = LatencyProfileSettings.For(options.LatencyProfile);
        using var socket = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp)
        {
            ReceiveBufferSize = options.Usb ? options.ReceiveBufferKiB * 1024 : 2 * 1024 * 1024
        };
        if (options.Usb) socket.SendBufferSize = 64 * 1024;
        socket.Bind(new IPEndPoint(options.BindAddress, options.Port));
        var mediaPort = ((IPEndPoint)socket.LocalEndPoint!).Port;
        var slot = options.SlotId is null ? null : new WirelessSlot(options.SlotId);
        Console.WriteLine("CamSure Phase 4 RTP/H.264 counter receiver");
        Console.WriteLine($"Listening on {options.BindAddress}:{mediaPort} (IPv4 UDP)");
        Console.WriteLine($"Effective OS receive buffer: {socket.ReceiveBufferSize} bytes; application access-unit reassembly: 4 MiB / {(options.Usb ? 100 : 500)} ms");
        Console.WriteLine("Profile: RTP PT=96 H.264 / PT=97 HEVC, 90 kHz clock, RFC 8285 profile 0xBEDE");
        Console.WriteLine($"transport={(options.Usb ? "USB_NETWORK" : "LAN")}, adapter={usb?.AdapterName}, adapter-id={usb?.AdapterId}, local={socket.LocalEndPoint}, expected-peer={options.Peer}, effective-receive={socket.ReceiveBufferSize}, effective-send={socket.SendBufferSize}, epoch={DateTime.UtcNow.Ticks}");
        using var discovery = options.Usb ? null : StartDiscoveryAdvertisement(mediaPort,
            options.BindAddress.Equals(IPAddress.Any) ? null : options.BindAddress, options.SlotId, options.SlotName);
        using var usbDiscovery = StartUsbDiscovery(usb, options.Peer, options.Port);
        Console.WriteLine(options.PipeName is null ? "Counter-only mode; use --obs-pipe camsure-camera-1 for OBS." : $"Encoded AU bridge: {options.PipeName}");

        using var lifecycle = new ReceiverLifecycle(options.StopEvent, options.ReadyEvent);
        using var videoFeedback = slot is null ? null : OpenVideoFeedback(options.ReadyEvent);
        using var stop = new ManualResetEventSlim(false);
        Console.CancelKeyPress += (_, eventArgs) =>
        {
            eventArgs.Cancel = true;
            stop.Set();
        };

        using var bridge = options.PipeName is null ? null : new EncodedAuPipe(options.PipeName);
        var receiver = new RtpH264Receiver(bridge, options.Usb ? 100 : 500, options.Usb);
        var reorder = new RtpReorderBuffer(receiver, profileSettings, options.Usb);
        using var audio = options.PipeName is null ? null : new PcmAudioPipe(options.PipeName, options.Usb, profileSettings);
        using var zoom = options.PipeName is null ? null : StartZoom(options.BindAddress, mediaPort, options.PipeName);
        long lastZoomObservation = 0;
        ulong zoomEpoch = 0;
        IPAddress? videoPeer = null;
        EndPoint? videoRemote = null;
        long rejectedPeers = 0;
        var packet = new byte[RtpH264Receiver.MaxDatagramBytes];
        EndPoint remote = new IPEndPoint(IPAddress.Any, 0);
        var clock = Stopwatch.StartNew();
        var previousReport = TimeSpan.Zero;
        var start = clock.Elapsed;
        var linkLost = 0;
        using var linkStop = new CancellationTokenSource();
        var linkMonitor = usb is null ? Task.CompletedTask : Task.Run(async () =>
        {
            try {
                while (!linkStop.IsCancellationRequested) {
                    if (!usb.IsPresent()) {
                        Interlocked.Exchange(ref linkLost, 1);
                        socket.Close();
                        return;
                    }
                    await Task.Delay(100, linkStop.Token);
                }
            } catch (OperationCanceledException) { }
        });
        using var telemetry = new LatestTelemetryWriter();
        var receiveTiming = new ReceiveTimingStats();

        lifecycle.Ready();
        while (!stop.IsSet && !lifecycle.StopRequested)
        {
            try
            {
                remote = new IPEndPoint(IPAddress.Any, 0);
                var receiveStarted = Stopwatch.GetTimestamp();
                receiveTiming.BeforeReceive(receiveStarted);
                // USB: wait for readiness without issuing a timed receive that must
                // be cancelled between 30 FPS bursts. This socket has one reader.
                var pollUs = options.Usb ? 25_000 : (reorder.HasPendingGap ? 2_000 : 10_000);
                if (socket.Poll(pollUs, SelectMode.SelectRead)) {
                    var length = socket.ReceiveFrom(packet, ref remote);
                    receiveTiming.Received(receiveStarted, Stopwatch.GetTimestamp(), length);
                    if (slot is not null) {
                        var source = (IPEndPoint)remote;
                        if (WirelessSlot.IsMessage(packet.AsSpan(0, length))) {
                            uint? liveSsrc = null;
                            if (length == WirelessSlot.Size && packet[5] == 5 && videoFeedback is not null &&
                                HasFreshObsVideo(videoFeedback.ReadUInt64(0), receiver.CurrentSession, (uint)Environment.TickCount64))
                                liveSsrc = receiver.CurrentSsrc;
                            var reply = slot.Handle(packet.AsSpan(0, length), source.Address, Stopwatch.GetTimestamp(),
                                videoFeedback is not null, liveSsrc);
                            if (reply is not null) socket.SendTo(reply, remote);
                            if (!slot.Reserved) videoRemote = null;
                            continue;
                        }
                        if (!slot.AcceptMedia(packet.AsSpan(0, length), source.Address, Stopwatch.GetTimestamp())) {
                            rejectedPeers++; continue;
                        }
                    }
                    if (options.Peer is not null && !UsbNetworkSelection.AcceptPeer(options.Peer, remote)) rejectedPeers++;
                    else if (PcmAudioPipe.IsOpus(packet, length)) {
                        audio?.SubmitOpus(((IPEndPoint)remote).Address.Equals(videoPeer) ? PcmAudioPipe.ParseOpus(packet, length, receiver.CurrentSsrc, receiver.CurrentSession, Stopwatch.GetTimestamp()) : null);
                    }
                    else if (PcmAudioPipe.IsAudio(packet, length)) {
                        audio?.Submit(((IPEndPoint)remote).Address.Equals(videoPeer) ? PcmAudioPipe.Parse(packet, length, receiver.CurrentSsrc, receiver.CurrentSession, Stopwatch.GetTimestamp()) : null);
                    }
                    else { if (options.Usb) receiver.ExpireStaleAccessUnit(Stopwatch.GetTimestamp());
                        var completeBefore = receiver.CompletedAccessUnits;
                        reorder.Process(packet, length, Stopwatch.GetTimestamp());
                        if (length >= 12 && (packet[1] & 0x7f) is 96 or 97 && BinaryPrimitives.ReadUInt32BigEndian(packet.AsSpan(8)) == receiver.CurrentSsrc) { videoPeer = ((IPEndPoint)remote).Address; videoRemote = remote; }
                        if (zoom is not null && receiver.CompletedAccessUnits != completeBefore && receiver.CurrentSsrc is uint stream && videoPeer is not null &&
                            (zoomEpoch != receiver.CurrentSession || Stopwatch.GetElapsedTime(lastZoomObservation).TotalMilliseconds >= 200)) {
                            zoom.ObserveVideo(videoPeer, stream, receiver.CurrentSession);
                            zoom.ObserveStats(receiver.PacketGaps, receiver.KeyframeRequestsSent);
                            lastZoomObservation = Stopwatch.GetTimestamp(); zoomEpoch = receiver.CurrentSession;
                        }
                    }
                } else receiveTiming.Idle();
            }
            catch (SocketException socketError) when (
                socketError.SocketErrorCode == SocketError.TimedOut ||
                socketError.SocketErrorCode == SocketError.WouldBlock)
            {
                // Periodically expire an access unit whose marker packet was lost.
                receiveTiming.Idle();
            }
            catch (ObjectDisposedException) when (options.Usb && Volatile.Read(ref linkLost) != 0) { break; }
            catch (SocketException e) when (options.Usb) {
                telemetry.Publish("USB socket failed; epoch terminated: " + e.SocketErrorCode);
                Interlocked.Exchange(ref linkLost, 1); socket.Close(); break;
            }

            var feedbackNow = Stopwatch.GetTimestamp();
            reorder.FlushDue(feedbackNow);
            receiver.ExpireStaleAccessUnit(feedbackNow);
            if (slot is not null && slot.Expire(feedbackNow)) videoRemote = null;
            if (videoRemote is not null && (slot is null || slot.Reserved)) {
                if (reorder.TryBuildFeedback(feedbackNow, out var nackPacket)) {
                    try { socket.SendTo(nackPacket, videoRemote); } catch (SocketException) { }
                }
                if (receiver.TryBuildKeyframeRequest(feedbackNow, out var keyframeRequest)) {
                    try { socket.SendTo(keyframeRequest, videoRemote); } catch (SocketException) { }
                }
            }
            if (clock.Elapsed - previousReport >= TimeSpan.FromSeconds(1))
            {
                zoom?.ObserveStats(receiver.PacketGaps, receiver.KeyframeRequestsSent);
                telemetry.Publish($"telemetry-replaced={telemetry.Replaced}, rejected-peer={rejectedPeers} " + receiver.FormatReport(clock.Elapsed - start) +
                    Environment.NewLine + reorder.FormatReport() +
                    Environment.NewLine + receiveTiming.Report() +
                    (bridge is null ? "" : Environment.NewLine + bridge.Report()) +
                    (audio is null ? "" : Environment.NewLine + audio.Report()));
                previousReport = clock.Elapsed;
            }

            if (options.DurationSeconds > 0 && clock.Elapsed - start >= TimeSpan.FromSeconds(options.DurationSeconds))
                break;
        }

        linkStop.Cancel();
        linkMonitor.GetAwaiter().GetResult();
        telemetry.Dispose();
        if (Volatile.Read(ref linkLost) != 0) Console.Error.WriteLine("USB link/socket lost: epoch terminated; reselect and restart both endpoints.");
        Console.WriteLine("Final counters:");
        Console.WriteLine($"rejected-peer={rejectedPeers} " + receiver.FormatReport(clock.Elapsed - start));
        Console.WriteLine(reorder.FormatReport());
        Console.WriteLine(receiveTiming.Report());
                if (bridge is not null) Console.WriteLine(bridge.Report());
        if (audio is not null) Console.WriteLine(audio.Report());
        return Volatile.Read(ref linkLost) != 0 ? 3 : 0;
    }

    private static MemoryMappedViewAccessor? OpenVideoFeedback(string? readyEvent)
    {
        if (readyEvent is null || !OperatingSystem.IsWindows()) return null;
        try {
            var name = "Local\\CamSure-video-" + readyEvent["Local\\CamSure-ready-".Length..];
            using var mapping = MemoryMappedFile.OpenExisting(name, MemoryMappedFileRights.Read);
            return mapping.CreateViewAccessor(0, sizeof(ulong), MemoryMappedFileAccess.Read);
        } catch (FileNotFoundException) { return null; } // older plugin or standalone receiver
    }

    internal static bool HasFreshObsVideo(ulong marker, ulong epoch, uint tickMs) =>
        epoch != 0 && (marker >> 32) == epoch && unchecked(tickMs - (uint)marker) < 2_000;

    private static UsbReceiverDiscovery? StartUsbDiscovery(UsbNetworkSelection? link, IPAddress? peer, int port)
    {
        if (link is null || peer is null) return null;
        try { return new UsbReceiverDiscovery(link, peer, port); }
        catch (Exception e) { Console.Error.WriteLine("USB discovery unavailable; manual connection remains available: " + e.Message); return null; }
    }
    private static ZoomControl? StartZoom(IPAddress bind, int port, string pipe)
    {
        try { return new ZoomControl(bind, port, pipe); }
        catch (Exception e) { Console.Error.WriteLine("Remote zoom unavailable; video remains active: " + e.Message); return null; }
    }

    private static DnsSdReceiverAdvertisement? StartDiscoveryAdvertisement(int mediaPort, IPAddress? selectedAddress, string? slotId, string? slotName)
    {
        try
        {
            var advertisement = DnsSdReceiverAdvertisement.Start(mediaPort, selectedAddress, slotId, slotName);
            Console.WriteLine($"DNS-SD: advertising '{advertisement.InstanceName}' as {DnsSdReceiverAdvertisement.ServiceType}");
            Console.WriteLine($"DNS-SD IPv4 interfaces: {advertisement.AdvertisedAddresses}; media endpoint UDP {mediaPort}; mDNS UDP 5353");
            Console.WriteLine("If discovery is blocked, allow this receiver on the Windows Private network and check that AP multicast/client isolation is disabled.");
            return advertisement;
        }
        catch (Exception error)
        {
            Console.Error.WriteLine("DNS-SD advertisement unavailable; fixed-address RTP remains available: " + error.Message);
            return null;
        }
    }

    internal sealed record Options(IPAddress BindAddress, int Port, int DurationSeconds, string? PipeName, bool Usb = false, string? AdapterId = null, IPAddress? Peer = null, int ReceiveBufferKiB = 64, string? StopEvent = null, string? ReadyEvent = null, bool AutoPeer = false, string? SlotId = null, string? SlotName = null, WirelessLatencyProfile LatencyProfile = WirelessLatencyProfile.Balanced)
    {
        public static bool TryParse(string[] args, out Options options, out string error)
        {
            var bind = IPAddress.Any;
            var port = 5004;
            var duration = 0;
            string? pipeName = null;
            bool usbMode = false;
            bool autoPeer = false;
            string? adapterId = null;
            IPAddress? peer = null;
            int? receiveBufferKiB = null;
            string? stopEvent = null, readyEvent = null;
            string? slotId = null, slotName = null;
            bool automaticWireless = false;
            var latencyProfile = WirelessLatencyProfile.Balanced;
            for (var index = 0; index < args.Length; index++)
            {
                var value = index + 1 < args.Length ? args[index + 1] : null;
                switch (args[index])
                {
                    case "--automatic-wireless": automaticWireless = true; break;
                    case "--latency-profile" when value is not null && LatencyProfileSettings.TryParse(value, out var parsedProfile):
                        latencyProfile = parsedProfile; index++; break;
                    case "--slot-id" when value is not null && value.Length == 32 && value.All(char.IsAsciiHexDigit):
                        slotId = value.ToLowerInvariant(); index++; break;
                    case "--slot-name-hex" when value is not null && value.Length is > 0 and <= 384 && value.Length % 2 == 0 && value.All(char.IsAsciiHexDigit):
                        slotName = System.Text.Encoding.UTF8.GetString(Convert.FromHexString(value)); index++; break;
                    case "--peer-auto": autoPeer = true; break;
                    case "--stop-event" when value is not null && value.StartsWith("Local\\CamSure-stop-", StringComparison.Ordinal) && value.Length <= 200:
                        stopEvent = value; index++; break;
                    case "--ready-event" when value is not null && value.StartsWith("Local\\CamSure-ready-", StringComparison.Ordinal) && value.Length <= 200:
                        readyEvent = value; index++; break;
                    case "--receive-buffer-kib" when value is not null && int.TryParse(value, out var bufferKiB) && bufferKiB is >= 64 and <= 256:
                        receiveBufferKiB = bufferKiB; index++; break;
                    case "--transport" when value is "usb" or "lan": usbMode = value == "usb"; index++; break;
                    case "--adapter" when value is not null: adapterId = value; index++; break;
                    case "--peer" when value is not null && IPAddress.TryParse(value, out var pa) && UsbNetworkSelection.Usable(pa): peer = pa; index++; break;
                    case "--obs-pipe" when value is not null:
                        pipeName = value; index++; break;
                    case "--bind" when value is not null && IPAddress.TryParse(value, out var address) && address.AddressFamily == AddressFamily.InterNetwork:
                        bind = address;
                        index++;
                        break;
                    case "--port" when value is not null && int.TryParse(value, out var parsedPort) && parsedPort is >= 0 and <= 65535:
                        port = parsedPort;
                        index++;
                        break;
                    case "--duration-seconds" when value is not null && int.TryParse(value, out var parsedDuration) && parsedDuration >= 0:
                        duration = parsedDuration;
                        index++;
                        break;
                    default:
                        options = new Options(bind, port, duration, pipeName);
                        error = $"Invalid or incomplete argument near '{args[index]}'.";
                        return false;
                }
            }

            options = new Options(bind, port, duration, pipeName, usbMode, adapterId, peer, receiveBufferKiB ?? 64, stopEvent, readyEvent, autoPeer, slotId, slotName, latencyProfile);
            if (automaticWireless && (usbMode || slotId is null || slotName is null || !bind.Equals(IPAddress.Any))) { error = "Automatic wireless requires a named slot and wildcard LAN binding."; return false; }
            if (port == 0 && !automaticWireless) { error = "Port zero requires automatic wireless."; return false; }
            if ((slotId is not null || slotName is not null) && (!automaticWireless || slotId is null || slotName is null)) { error = "Slot identity and name require automatic wireless."; return false; }
            if (usbMode && port == UsbReceiverDiscovery.Port) { error = "USB port 5003 is reserved for discovery."; return false; }
            if (autoPeer && (!usbMode || peer is not null)) { error = "--peer-auto requires USB and cannot be combined with --peer."; return false; }
            if ((stopEvent is null) != (readyEvent is null)) { error = "Managed receiver requires both lifecycle events."; return false; }
            if (!usbMode && receiveBufferKiB is not null) { error = "--receive-buffer-kib requires --transport usb (64 to 256 KiB)."; return false; }
            if (usbMode && (adapterId is null || (peer is null && !autoPeer) || !UsbNetworkSelection.Usable(bind))) { error = "USB requires --adapter ID --bind LOCAL_IPV4 and --peer-auto or --peer ANDROID_IPV4; use --list-adapters."; return false; }
            if (!usbMode && (adapterId is not null || peer is not null)) { error = "--adapter/--peer require --transport usb."; return false; }
            error = string.Empty;
            return true;
        }
    }
}

internal sealed class RtpH264Receiver
{
    public const int MaxDatagramBytes = 65_507;
    private const int MaxAcceptedDatagramBytes = 1_200;
    private const int MaxAccessUnitBytes = 4 * 1024 * 1024;
    private readonly int MaxAccessUnitAgeMs;
    private const int PayloadTypeH264 = 96;
    private const int PayloadTypeHevc = 97;
    private const int H264ClockHz = 90_000;
    private const int ExtensionProfileOneByte = 0xbede;
    private const int NalFuA = 28;
    private const int NalStapA = 24;
    private const int NalIdr = 5;
    private const int NalSps = 7;
    private const int NalPps = 8;
    private const int HevcNalVps = 32;
    private const int HevcNalSps = 33;
    private const int HevcNalPps = 34;
    private const int HevcNalAp = 48;
    private const int HevcNalFu = 49;
    private const int ExtensionFlagKeyFrame = 0x01;
    private const int ExtensionFlagCodecConfig = 0x02;

    private readonly IEncodedVideoSink? _sink;
    private bool _discontinuity = true;
    private ulong _session = 1;
    public uint? CurrentSsrc => _ssrc;
    public ulong CurrentSession => _session;
    public long CompletedAccessUnits => _completeAccessUnits;
    private readonly bool _usbEpoch;
    private readonly HashSet<uint> _retiredStreams = [];
    private long _retiredPackets;
    private VideoCodec? _streamCodec;
    private VideoCodec _accessUnitCodec = VideoCodec.H264;
    private byte[] _vps = [], _sps = [], _pps = [];
    public RtpH264Receiver(IEncodedVideoSink? sink = null, int maxAccessUnitAgeMs = 500, bool usbEpoch = false) {
        _sink = sink; MaxAccessUnitAgeMs = maxAccessUnitAgeMs; _usbEpoch = usbEpoch;
        if (usbEpoch) _session = (ulong)DateTime.UtcNow.Ticks;
    }
    private byte[] _buffer = new byte[MaxAccessUnitBytes];
    private long _datagrams;
    private long _validRtpPackets;
    private long _receivedBytes;
    private long _wrongPayloadType;
    private long _oversizedDatagrams;
    private long _malformedPackets;
    private long _unsupportedPayloads;
    private long _packetGaps;
    private long _outOfOrderPackets;
    private long _incompleteAccessUnits;
    private long _completeAccessUnits;
    private long _completeKeyframes;
    private long _accessUnitsWithCodecConfig;
    private long _accessUnitsMissingSpsPps;
    private long _timestampMapMismatches;
    private long _nonMonotonicSourcePts;
    private long _keyframeFlagMismatches;
    private long _malformedFuA;
    private long _oversizedAccessUnits;
    private long _staleAccessUnits;
    private long _streamRestarts;
    private long _highWaterAccessUnitBytes;
    private long _highWaterAccessUnitAgeMs;
    private uint? _ssrc;
    private ushort? _lastSequence;
    private bool _hasRtpPtsOrigin;
    private long _rtpPtsOriginUs;
    private uint _rtpTimestampOrigin;
    private bool _accessUnitActive;
    private bool _accessUnitIncomplete;
    private bool _accessUnitOversized;
    private bool _fuActive;
    private int _accessUnitLength;
    private uint _accessUnitRtpTimestamp;
    private long? _accessUnitSourcePtsUs;
    private uint? _accessUnitCodecFlags;
    private byte? _accessUnitExtensionFlags;
    private long _accessUnitStartedAtTicks;
    private bool _accessUnitHasIdr;
    private bool _accessUnitHasVps;
    private bool _accessUnitHasSps;
    private bool _accessUnitHasPps;
    private long? _lastCompletedPtsUs;
    private readonly KeyframeFeedbackLimiter _keyframeFeedback = new();
    public long PacketGaps => _packetGaps;
    public long KeyframeRequestsSent => _keyframeFeedback.SentCount;
    public bool TryBuildKeyframeRequest(long nowTicks, out byte[] datagram)
    {
        if (_ssrc is uint ssrc) return _keyframeFeedback.TryBuild(ssrc, nowTicks, out datagram);
        datagram = [];
        return false;
    }

    public void Process(byte[] packet, int length, long nowTicks)
    {
        _datagrams++;
        _receivedBytes += length;
        if (length > MaxAcceptedDatagramBytes)
        {
            _oversizedDatagrams++;
            return;
        }
        if (length < 12 || (packet[0] >> 6) != 2)
        {
            _malformedPackets++;
            return;
        }

        var marker = (packet[1] & 0x80) != 0;
        var payloadType = packet[1] & 0x7f;
        VideoCodec codec;
        if (payloadType == PayloadTypeH264) codec = VideoCodec.H264;
        else if (payloadType == PayloadTypeHevc) codec = VideoCodec.Hevc;
        else
        {
            _wrongPayloadType++;
            return;
        }

        var sequence = BinaryPrimitives.ReadUInt16BigEndian(packet.AsSpan(2, 2));
        var rtpTimestamp = BinaryPrimitives.ReadUInt32BigEndian(packet.AsSpan(4, 4));
        var ssrc = BinaryPrimitives.ReadUInt32BigEndian(packet.AsSpan(8, 4));
        if (_usbEpoch && _retiredStreams.Contains(ssrc)) { _retiredPackets++; return; }
        if (_ssrc is not null && (_ssrc != ssrc || (_streamCodec is not null && _streamCodec != codec))) {
            if (_usbEpoch && _ssrc != ssrc) {
                if (_retiredStreams.Count >= 64) throw new InvalidOperationException("USB epoch restart limit reached; restart receiver.");
                _retiredStreams.Add(_ssrc.Value);
            }
            StartNewStream();
        }
        _ssrc = ssrc;
        _streamCodec = codec;

        var headerLength = 12 + (packet[0] & 0x0f) * 4;
        if (headerLength > length)
        {
            _malformedPackets++;
            return;
        }

        long? sourcePtsUs = null;
        uint? codecFlags = null;
        byte? unitFlags = null;
        if ((packet[0] & 0x10) != 0)
        {
            if (!TryReadExtensions(packet, length, ref headerLength, out sourcePtsUs, out codecFlags, out unitFlags))
            {
                _malformedPackets++;
                return;
            }
        }

        var payloadEnd = length;
        if ((packet[0] & 0x20) != 0)
        {
            var padding = packet[length - 1];
            if (padding == 0 || padding > payloadEnd - headerLength)
            {
                _malformedPackets++;
                return;
            }
            payloadEnd -= padding;
        }
        if (payloadEnd <= headerLength)
        {
            _malformedPackets++;
            return;
        }
        _validRtpPackets++;

        var sequenceGapDetected = false;
        if (_lastSequence is not null)
        {
            var expected = unchecked((ushort)(_lastSequence.Value + 1));
            if (sequence != expected)
            {
                var forwardDistance = unchecked((ushort)(sequence - expected));
                if (forwardDistance < 0x8000)
                {
                    _packetGaps += forwardDistance;
                    _discontinuity = true;
                    sequenceGapDetected = true;
                    _keyframeFeedback.NoteLoss(KeyframeFeedback.ReasonPacketLoss);
                    if (_accessUnitActive && _accessUnitRtpTimestamp == rtpTimestamp)
                    {
                        _accessUnitIncomplete = true;
                        _fuActive = false;
                    }
                }
                else
                {
                    _outOfOrderPackets++;
                    _discontinuity = true;
                    _keyframeFeedback.NoteLoss(KeyframeFeedback.ReasonPacketLoss);
                    if (_accessUnitActive && _accessUnitRtpTimestamp == rtpTimestamp)
                    {
                        _accessUnitIncomplete = true;
                        _fuActive = false;
                    }
                    return;
                }
            }
        }
        _lastSequence = sequence;

        if (sourcePtsUs is not null) ValidateTimestampMap(rtpTimestamp, sourcePtsUs.Value);
        if (!_accessUnitActive)
        {
            StartAccessUnit(rtpTimestamp, sourcePtsUs, codecFlags, unitFlags, nowTicks, codec);
            if (sequenceGapDetected) _accessUnitIncomplete = true;
        }
        else if (_accessUnitRtpTimestamp != rtpTimestamp)
        {
            FinishAccessUnit(marker: false);
            StartAccessUnit(rtpTimestamp, sourcePtsUs, codecFlags, unitFlags, nowTicks, codec);
            if (sequenceGapDetected) _accessUnitIncomplete = true;
        }
        else
        {
            if (sourcePtsUs != _accessUnitSourcePtsUs || codecFlags != _accessUnitCodecFlags || unitFlags != _accessUnitExtensionFlags || _accessUnitCodec != codec)
            {
                _malformedPackets++;
                _accessUnitIncomplete = true;
            }
        }

        var payload = packet.AsSpan(headerLength, payloadEnd - headerLength);
        if (codec == VideoCodec.Hevc) ConsumeHevcPayload(payload);
        else ConsumeH264Payload(payload);
        if (marker) FinishAccessUnit(marker: true);
        UpdateHighWater(nowTicks);
    }

    public void ExpireStaleAccessUnit(long nowTicks)
    {
        if (!_accessUnitActive) return;
        var ageMs = TicksToMilliseconds(nowTicks - _accessUnitStartedAtTicks);
        _highWaterAccessUnitAgeMs = Math.Max(_highWaterAccessUnitAgeMs, ageMs);
        if (ageMs > MaxAccessUnitAgeMs)
        {
            _staleAccessUnits++;
            _keyframeFeedback.NoteLoss(KeyframeFeedback.ReasonPacketLoss);
            FinishAccessUnit(marker: false);
        }
    }

    public string FormatReport(TimeSpan elapsed) =>
        $"t={elapsed:hh\\:mm\\:ss} | packets={_validRtpPackets}/{_datagrams} ({_receivedBytes} bytes) | " +
        $"AUs complete={_completeAccessUnits}, IDR={_completeKeyframes}, incomplete={_incompleteAccessUnits} | " +
        $"gaps={_packetGaps}, out-of-order={_outOfOrderPackets}, bad-packets={_malformedPackets}, oversized-datagrams={_oversizedDatagrams}, unsupported={_unsupportedPayloads} | " +
        $"PTS-map-mismatch={_timestampMapMismatches}, nonmonotonic-PTS={_nonMonotonicSourcePts}, key-flag-mismatch={_keyframeFlagMismatches} | " +
        $"config-AUs={_accessUnitsWithCodecConfig}, AUs-without-SPS/PPS={_accessUnitsMissingSpsPps} | " +
        $"session={_session}, stale-epoch-packets={_retiredPackets}, stale-AUs={_staleAccessUnits}, oversized-AUs={_oversizedAccessUnits}, reassembly-depth={(_accessUnitActive ? 1 : 0)}/1, bytes={_accessUnitLength}/{MaxAccessUnitBytes}, age={CurrentAccessUnitAgeMs()} ms/{MaxAccessUnitAgeMs} ms, " +
        $"high-water={_highWaterAccessUnitBytes} bytes/{_highWaterAccessUnitAgeMs} ms | " +
        $"SSRC={_ssrc?.ToString() ?? "waiting"}, restarts={_streamRestarts}, kf-req={_keyframeFeedback.SentCount}";

    private bool TryReadExtensions(
        byte[] packet,
        int packetLength,
        ref int headerLength,
        out long? sourcePtsUs,
        out uint? codecFlags,
        out byte? unitFlags)
    {
        sourcePtsUs = null;
        codecFlags = null;
        unitFlags = null;
        if (headerLength + 4 > packetLength) return false;
        var profile = BinaryPrimitives.ReadUInt16BigEndian(packet.AsSpan(headerLength, 2));
        var extensionWords = BinaryPrimitives.ReadUInt16BigEndian(packet.AsSpan(headerLength + 2, 2));
        var extensionStart = headerLength + 4;
        var extensionEnd = extensionStart + extensionWords * 4;
        if (extensionEnd > packetLength) return false;
        if (profile == ExtensionProfileOneByte)
        {
            var offset = extensionStart;
            while (offset < extensionEnd)
            {
                var elementHeader = packet[offset++];
                if (elementHeader == 0) continue;
                var id = elementHeader >> 4;
                if (id == 15) break;
                var elementLength = (elementHeader & 0x0f) + 1;
                if (offset + elementLength > extensionEnd) return false;
                switch (id)
                {
                    case 1 when elementLength == 8:
                        sourcePtsUs = BinaryPrimitives.ReadInt64BigEndian(packet.AsSpan(offset, 8));
                        break;
                    case 2 when elementLength == 4:
                        codecFlags = BinaryPrimitives.ReadUInt32BigEndian(packet.AsSpan(offset, 4));
                        break;
                    case 3 when elementLength == 1:
                        unitFlags = packet[offset];
                        break;
                }
                offset += elementLength;
            }
        }
        headerLength = extensionEnd;
        return true;
    }

    private void ValidateTimestampMap(uint rtpTimestamp, long sourcePtsUs)
    {
        if (!_hasRtpPtsOrigin)
        {
            _hasRtpPtsOrigin = true;
            _rtpPtsOriginUs = sourcePtsUs;
            _rtpTimestampOrigin = rtpTimestamp;
            return;
        }
        var deltaUs = sourcePtsUs - _rtpPtsOriginUs;
        var expectedTicks = (long)Math.Round(deltaUs * (double)H264ClockHz / 1_000_000.0, MidpointRounding.AwayFromZero);
        var expected = unchecked((uint)((long)_rtpTimestampOrigin + expectedTicks));
        if (expected != rtpTimestamp) _timestampMapMismatches++;
    }

    private void ConsumeH264Payload(ReadOnlySpan<byte> payload)
    {
        var type = payload[0] & 0x1f;
        if (type is >= 1 and <= 23)
        {
            if (_fuActive)
            {
                _malformedFuA++;
                _accessUnitIncomplete = true;
                _fuActive = false;
            }
            AddNal(payload);
            return;
        }

        if (type == NalStapA)
        {
            ConsumeStapA(payload);
            return;
        }

        if (type == NalFuA)
        {
            ConsumeFuA(payload);
            return;
        }

        _unsupportedPayloads++;
        _accessUnitIncomplete = true;
    }

    private void ConsumeHevcPayload(ReadOnlySpan<byte> payload)
    {
        if (payload.Length < 2 || (payload[0] & 0x80) != 0)
        {
            _malformedPackets++;
            _accessUnitIncomplete = true;
            _fuActive = false;
            return;
        }
        var type = (payload[0] >> 1) & 0x3f;
        if (type <= 47)
        {
            if (_fuActive)
            {
                _malformedFuA++;
                _accessUnitIncomplete = true;
                _fuActive = false;
            }
            AddHevcNal(payload);
            return;
        }
        if (type == HevcNalAp)
        {
            ConsumeHevcAp(payload);
            return;
        }
        if (type == HevcNalFu)
        {
            ConsumeHevcFu(payload);
            return;
        }
        _unsupportedPayloads++;
        _accessUnitIncomplete = true;
    }

    private void ConsumeHevcAp(ReadOnlySpan<byte> payload)
    {
        if (_fuActive)
        {
            _malformedFuA++;
            _accessUnitIncomplete = true;
            _fuActive = false;
        }
        var offset = 2;
        while (offset + 2 <= payload.Length)
        {
            var nalLength = BinaryPrimitives.ReadUInt16BigEndian(payload.Slice(offset, 2));
            offset += 2;
            if (nalLength < 2 || offset + nalLength > payload.Length)
            {
                _malformedPackets++;
                _accessUnitIncomplete = true;
                return;
            }
            AddHevcNal(payload.Slice(offset, nalLength));
            offset += nalLength;
        }
        if (offset != payload.Length)
        {
            _malformedPackets++;
            _accessUnitIncomplete = true;
        }
    }

    private void ConsumeHevcFu(ReadOnlySpan<byte> payload)
    {
        if (payload.Length < 4 || (payload[0] & 0x80) != 0)
        {
            _malformedFuA++;
            _accessUnitIncomplete = true;
            _fuActive = false;
            return;
        }
        var b0 = payload[0];
        var b1 = payload[1];
        var fuHeader = payload[2];
        var start = (fuHeader & 0x80) != 0;
        var end = (fuHeader & 0x40) != 0;
        var nalType = fuHeader & 0x3f;
        if ((start && end) || nalType >= 48)
        {
            _malformedFuA++;
            _accessUnitIncomplete = true;
            _fuActive = false;
            return;
        }
        if (start)
        {
            if (_fuActive)
            {
                _malformedFuA++;
                _accessUnitIncomplete = true;
            }
            _fuActive = true;
            AppendStartCode();
            Span<byte> reconstructedHeader = stackalloc byte[2];
            reconstructedHeader[0] = (byte)((b0 & 0x81) | (nalType << 1));
            reconstructedHeader[1] = b1;
            AppendBytes(reconstructedHeader);
            TrackHevcNalType(nalType);
        }
        else if (!_fuActive)
        {
            _malformedFuA++;
            _accessUnitIncomplete = true;
            return;
        }
        AppendBytes(payload[3..]);
        if (end) _fuActive = false;
    }

    private void AddHevcNal(ReadOnlySpan<byte> nal)
    {
        if (nal.Length < 2 || (nal[0] & 0x80) != 0)
        {
            _malformedPackets++;
            _accessUnitIncomplete = true;
            return;
        }
        var type = (nal[0] >> 1) & 0x3f;
        if (type >= 48)
        {
            _malformedPackets++;
            _accessUnitIncomplete = true;
            return;
        }
        AppendStartCode();
        AppendBytes(nal);
        TrackHevcNalType(type);
    }

    private void TrackHevcNalType(int type)
    {
        if (type is >= 16 and <= 21) _accessUnitHasIdr = true;
        if (type == HevcNalVps) _accessUnitHasVps = true;
        if (type == HevcNalSps) _accessUnitHasSps = true;
        if (type == HevcNalPps) _accessUnitHasPps = true;
    }

    private void ConsumeStapA(ReadOnlySpan<byte> payload)
    {
        if (_fuActive)
        {
            _malformedFuA++;
            _accessUnitIncomplete = true;
            _fuActive = false;
        }
        var offset = 1;
        while (offset + 2 <= payload.Length)
        {
            var nalLength = BinaryPrimitives.ReadUInt16BigEndian(payload.Slice(offset, 2));
            offset += 2;
            if (nalLength == 0 || offset + nalLength > payload.Length)
            {
                _malformedPackets++;
                _accessUnitIncomplete = true;
                return;
            }
            AddNal(payload.Slice(offset, nalLength));
            offset += nalLength;
        }
        if (offset != payload.Length)
        {
            _malformedPackets++;
            _accessUnitIncomplete = true;
        }
    }

    private void ConsumeFuA(ReadOnlySpan<byte> payload)
    {
        if (payload.Length < 3)
        {
            _malformedFuA++;
            _accessUnitIncomplete = true;
            _fuActive = false;
            return;
        }
        var indicator = payload[0];
        var header = payload[1];
        var start = (header & 0x80) != 0;
        var end = (header & 0x40) != 0;
        var nalType = header & 0x1f;
        if (start && end)
        {
            _malformedFuA++;
            _accessUnitIncomplete = true;
            _fuActive = false;
            return;
        }
        if (start)
        {
            if (_fuActive)
            {
                _malformedFuA++;
                _accessUnitIncomplete = true;
            }
            _fuActive = true;
            AppendStartCode();
            Span<byte> reconstructedHeader = stackalloc byte[1];
            reconstructedHeader[0] = (byte)((indicator & 0xe0) | nalType);
            AppendBytes(reconstructedHeader);
            TrackNalType(nalType);
        }
        else if (!_fuActive)
        {
            _malformedFuA++;
            _accessUnitIncomplete = true;
            return;
        }

        AppendBytes(payload[2..]);
        if (end) _fuActive = false;
    }

    private void AddNal(ReadOnlySpan<byte> nal)
    {
        if (nal.IsEmpty)
        {
            _malformedPackets++;
            _accessUnitIncomplete = true;
            return;
        }
        AppendStartCode();
        AppendBytes(nal);
        TrackNalType(nal[0] & 0x1f);
    }

    private void TrackNalType(int type)
    {
        if (type == NalIdr) _accessUnitHasIdr = true;
        if (type == NalSps) _accessUnitHasSps = true;
        if (type == NalPps) _accessUnitHasPps = true;
    }

    private void AppendStartCode()
    {
        ReadOnlySpan<byte> startCode = stackalloc byte[] { 0, 0, 0, 1 };
        AppendBytes(startCode);
    }

    private void AppendBytes(ReadOnlySpan<byte> bytes)
    {
        if (_accessUnitOversized) return;
        if (_accessUnitLength + bytes.Length > MaxAccessUnitBytes)
        {
            _oversizedAccessUnits++;
            _accessUnitOversized = true;
            _accessUnitIncomplete = true;
            return;
        }
        bytes.CopyTo(_buffer.AsSpan(_accessUnitLength));
        _accessUnitLength += bytes.Length;
        _highWaterAccessUnitBytes = Math.Max(_highWaterAccessUnitBytes, _accessUnitLength);
    }

    private void StartAccessUnit(
        uint rtpTimestamp,
        long? sourcePtsUs,
        uint? codecFlags,
        byte? unitFlags,
        long nowTicks,
        VideoCodec codec)
    {
        _accessUnitActive = true;
        _accessUnitIncomplete = false;
        _accessUnitOversized = false;
        _fuActive = false;
        _accessUnitLength = 0;
        _accessUnitRtpTimestamp = rtpTimestamp;
        _accessUnitSourcePtsUs = sourcePtsUs;
        _accessUnitCodecFlags = codecFlags;
        _accessUnitExtensionFlags = unitFlags;
        _accessUnitStartedAtTicks = nowTicks;
        _accessUnitCodec = codec;
        _accessUnitHasIdr = false;
        _accessUnitHasVps = false;
        _accessUnitHasSps = false;
        _accessUnitHasPps = false;
    }

    private void FinishAccessUnit(bool marker)
    {
        if (!_accessUnitActive) return;
        var complete = marker && !_accessUnitIncomplete && !_accessUnitOversized && !_fuActive && _accessUnitLength > 0;
        if (complete)
        {
            _completeAccessUnits++;
            PublishAccessUnit();
            if (_accessUnitHasIdr) { _completeKeyframes++; _keyframeFeedback.NoteKeyframe(); }
            var configExtension = _accessUnitExtensionFlags is not null &&
                (_accessUnitExtensionFlags.Value & ExtensionFlagCodecConfig) != 0;
            var hasConfig = _accessUnitCodec == VideoCodec.Hevc
                ? (_accessUnitHasVps && _accessUnitHasSps && _accessUnitHasPps)
                : (_accessUnitHasSps && _accessUnitHasPps);
            if (configExtension && hasConfig) _accessUnitsWithCodecConfig++;
            if (!hasConfig) _accessUnitsMissingSpsPps++;
            var keyframeExtension = _accessUnitExtensionFlags is not null &&
                (_accessUnitExtensionFlags.Value & ExtensionFlagKeyFrame) != 0;
            if (keyframeExtension != _accessUnitHasIdr) _keyframeFlagMismatches++;
            if (_accessUnitSourcePtsUs is not null)
            {
                if (_lastCompletedPtsUs is not null && _accessUnitSourcePtsUs <= _lastCompletedPtsUs)
                    _nonMonotonicSourcePts++;
                _lastCompletedPtsUs = _accessUnitSourcePtsUs;
            }
        }
        else
        {
            _incompleteAccessUnits++;
            _discontinuity = true;
            _keyframeFeedback.NoteLoss(KeyframeFeedback.ReasonPacketLoss);
        }

        _accessUnitActive = false;
        _accessUnitLength = 0;
        _accessUnitIncomplete = false;
        _accessUnitOversized = false;
        _fuActive = false;
    }

    private void PublishAccessUnit()
    {
        // Reassembly writes four-byte start codes, including reconstructed FU/FU-A NALs.
        for (var start = 0; start + 4 < _accessUnitLength;)
        {
            var end = start + 4;
            while (end + 3 < _accessUnitLength && !(_buffer[end] == 0 && _buffer[end + 1] == 0 && _buffer[end + 2] == 0 && _buffer[end + 3] == 1)) end++;
            if (end + 3 >= _accessUnitLength) end = _accessUnitLength;
            if (_accessUnitCodec == VideoCodec.Hevc)
            {
                var type = (_buffer[start + 4] >> 1) & 0x3f;
                if (type is HevcNalVps or HevcNalSps or HevcNalPps)
                {
                    var config = _buffer.AsSpan(start, end - start).ToArray();
                    var previous = type == HevcNalVps ? _vps : type == HevcNalSps ? _sps : _pps;
                    if (!previous.AsSpan().SequenceEqual(config)) _discontinuity = true;
                    if (type == HevcNalVps) _vps = config;
                    else if (type == HevcNalSps) _sps = config;
                    else _pps = config;
                }
            }
            else
            {
                var type = _buffer[start + 4] & 31;
                if (type is NalSps or NalPps)
                {
                    var config = _buffer.AsSpan(start, end - start).ToArray();
                    var previous = type == NalSps ? _sps : _pps;
                    if (!previous.AsSpan().SequenceEqual(config)) _discontinuity = true;
                    if (type == NalSps) _sps = config; else _pps = config;
                }
            }
            start = end;
        }
        if (_accessUnitSourcePtsUs is not long pts || pts < 0 ||
            (_lastCompletedPtsUs is long last && pts <= last))
        { _discontinuity = true; return; }
        var configuration = _accessUnitCodec == VideoCodec.Hevc
            ? (_vps.Length > 0 && _sps.Length > 0 && _pps.Length > 0 ? [.. _vps, .. _sps, .. _pps] : Array.Empty<byte>())
            : (_sps.Length > 0 && _pps.Length > 0 ? [.. _sps, .. _pps] : Array.Empty<byte>());
        _sink?.Submit(new EncodedVideoAccessUnit(_session, _buffer.AsSpan(0, _accessUnitLength).ToArray(),
            pts, _accessUnitHasIdr, configuration, _discontinuity, Stopwatch.GetTimestamp(), _accessUnitCodec));
        _discontinuity = false;
    }

    private void StartNewStream()
    {
        if (_accessUnitActive) FinishAccessUnit(marker: false);
        _streamRestarts++;
        _session++; _discontinuity = true; _streamCodec = null; _vps = []; _sps = []; _pps = [];
        _lastSequence = null;
        _hasRtpPtsOrigin = false;
        _lastCompletedPtsUs = null;
        _keyframeFeedback.Reset();
    }

    private long CurrentAccessUnitAgeMs() => _accessUnitActive
        ? TicksToMilliseconds(Stopwatch.GetTimestamp() - _accessUnitStartedAtTicks)
        : 0;

    private void UpdateHighWater(long nowTicks)
    {
        if (_accessUnitActive)
            _highWaterAccessUnitAgeMs = Math.Max(_highWaterAccessUnitAgeMs, TicksToMilliseconds(nowTicks - _accessUnitStartedAtTicks));
    }

    private static long TicksToMilliseconds(long ticks) =>
        ticks <= 0 ? 0 : (long)(ticks * 1000.0 / Stopwatch.Frequency);
}
