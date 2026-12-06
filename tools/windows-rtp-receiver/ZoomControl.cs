using System.Buffers.Binary;
using System.Diagnostics;
using System.Globalization;
using System.IO.Pipes;
using System.Net;
using System.Net.Sockets;

internal sealed record ZoomMessage(uint Type, uint Ssrc = 0, uint Request = 0, ulong Nonce = 0,
    float Minimum = 0, float Maximum = 0, float Requested = 1, float Submitted = 1,
    float Reported = float.NaN, uint Status = 4)
{
    public byte[] Encode()
    {
        var b = new byte[64];
        void U(int offset, uint value) => BinaryPrimitives.WriteUInt32BigEndian(b.AsSpan(offset), value);
        U(0, 0x43535a31); U(4, Type); U(8, Ssrc); U(12, Request);
        BinaryPrimitives.WriteUInt64BigEndian(b.AsSpan(16), Nonce);
        U(24, BitConverter.SingleToUInt32Bits(Minimum)); U(28, BitConverter.SingleToUInt32Bits(Maximum));
        U(32, BitConverter.SingleToUInt32Bits(Requested)); U(36, BitConverter.SingleToUInt32Bits(Submitted));
        U(40, float.IsNaN(Reported) ? 0x7fc00000 : BitConverter.SingleToUInt32Bits(Reported)); U(44, Status);
        return b;
    }
    public static ZoomMessage Decode(byte[] b)
    {
        if (b.Length != 64) throw new InvalidDataException("Zoom frame length");
        uint U(int offset) => BinaryPrimitives.ReadUInt32BigEndian(b.AsSpan(offset));
        float F(int offset) => BitConverter.UInt32BitsToSingle(U(offset));
        if (U(0) != 0x43535a31 || U(4) is < 1 or > 5 || U(44) > 4 || b.AsSpan(48).ContainsAnyExcept((byte)0))
            throw new InvalidDataException("Zoom frame version/type/reserved");
        var m = new ZoomMessage(U(4), U(8), U(12), BinaryPrimitives.ReadUInt64BigEndian(b.AsSpan(16)),
            F(24), F(28), F(32), F(36), F(40), U(44));
        if (!float.IsFinite(m.Minimum) || !float.IsFinite(m.Maximum) || !float.IsFinite(m.Requested) ||
            !float.IsFinite(m.Submitted) || float.IsInfinity(m.Reported)) throw new InvalidDataException("Zoom non-finite value");
        return m;
    }
    public static async Task<ZoomMessage> Read(Stream stream, CancellationToken stop)
    {
        var bytes = new byte[64];
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(stop); timeout.CancelAfter(2000);
        await stream.ReadExactlyAsync(bytes, timeout.Token);
        return Decode(bytes);
    }
    public static async Task<ZoomMessage> ReadAfterMagic(Stream stream, CancellationToken stop)
    {
        var bytes = new byte[64];
        BinaryPrimitives.WriteUInt32BigEndian(bytes.AsSpan(0, 4), ControlFrameV2.ZoomMagic);
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(stop); timeout.CancelAfter(2000);
        await stream.ReadExactlyAsync(bytes.AsMemory(4), timeout.Token);
        return Decode(bytes);
    }
    public static async Task Write(Stream stream, ZoomMessage m, CancellationToken stop)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(stop); timeout.CancelAfter(1000);
        await stream.WriteAsync(m.Encode(), timeout.Token);
    }
}

/// Per-source reliable TCP/IPC control owner supporting legacy CSZ1 zoom and CSC2 full controls/tally/telemetry.
internal sealed class ZoomControl : IDisposable
{
    private readonly record struct PendingCommand(string Cmd, string Val, uint Request, long At);

    private static readonly string[] ForwardedV2Keys =
    [
        "bat", "chg", "temp", "therm", "fps", "kbps", "lens",
        "caf", "cflock", "cfmax", "cevmin", "cevmax", "cevstep", "caelock",
        "cme", "cisomin", "cisomax", "ctmin", "ctmax",
        "cawblock", "cwbm", "cois", "ceis", "cab", "ctorch", "czsm", "clens",
        "flk", "fdist", "ev", "ael", "em", "iso", "sh",
        "wbm", "wbk", "awbl", "ois", "eis", "ab", "torch", "dim", "clkey",
        "crew_v", "cue_seen", "cue_reply_to", "cue_reply"
    ];

    private readonly object _gate = new();
    private readonly CancellationTokenSource _stop = new();
    private readonly SemaphoreSlim _wake = new(0, 1);
    private readonly TcpListener _listener;
    private readonly Task _network, _ipc;
    private IPAddress? _peer;
    private uint? _ssrc;
    private ulong _epoch;
    private long _lastMedia, _lastPhone;
    private ZoomMessage _state = new(2);
    private ZoomMessage? _pending;
    private readonly List<PendingCommand> _pendingCommands = new();
    private long _pendingAt;
    private uint _sequence;
    private bool _phoneV2;
    private Dictionary<string, string> _phoneState = new(StringComparer.Ordinal);
    private int _tally = -1;
    private long _lastTally;
    private bool _crewUi;
    private ulong _cueNonce;
    private string _cue = "";
    private uint _identifySeq;
    private string _identifyName = "";
    private long _packetGaps;
    private long _kfRequests;

    public int Port => ((IPEndPoint)_listener.LocalEndpoint).Port;

    public ZoomControl(IPAddress bind, int port, string pipe)
    {
        _listener = new TcpListener(bind, port);
        _listener.Server.ExclusiveAddressUse = true;
        _listener.Start(1);
        _network = Task.Run(NetworkLoop);
        _ipc = Task.Run(() => PipeLoop(pipe + "-zoom"));
    }

    private void SignalWake()
    {
        if (_wake.CurrentCount == 0)
        {
            try { _wake.Release(); } catch (SemaphoreFullException) { }
        }
    }

    // Call at most once per 200ms (and on RTP epoch change), outside frame queues.
    public void ObserveVideo(IPAddress peer, uint ssrc, ulong epoch)
    {
        lock (_gate) {
            if (_ssrc != ssrc || _epoch != epoch || _peer?.Equals(peer) != true) {
                _state = new(2); _pending = null; _pendingCommands.Clear(); _lastPhone = 0; _phoneV2 = false; _phoneState.Clear();
            }
            _peer = peer; _ssrc = ssrc; _epoch = epoch; _lastMedia = Stopwatch.GetTimestamp();
        }
    }

    public void ObserveStats(long packetGaps, long kfRequests)
    {
        lock (_gate) {
            _packetGaps = packetGaps;
            _kfRequests = kfRequests;
        }
    }

    private bool Matches(IPAddress peer, ZoomMessage message, ulong epoch) =>
        _peer?.Equals(peer) == true && _ssrc == message.Ssrc && _epoch == epoch &&
        Stopwatch.GetElapsedTime(_lastMedia).TotalMilliseconds < 1500;

    public ZoomMessage Snapshot()
    {
        lock (_gate) return _lastPhone != 0 && Stopwatch.GetElapsedTime(_lastPhone).TotalMilliseconds < 1500 &&
            _lastMedia != 0 && Stopwatch.GetElapsedTime(_lastMedia).TotalMilliseconds < 1500 ? _state : new(2);
    }

    public ControlFrameV2 SnapshotV2()
    {
        lock (_gate) {
            var active = _lastPhone != 0 && Stopwatch.GetElapsedTime(_lastPhone).TotalMilliseconds < 1500 &&
                _lastMedia != 0 && Stopwatch.GetElapsedTime(_lastMedia).TotalMilliseconds < 1500;
            var zoom = active ? _state : new ZoomMessage(2);
            var health = active ? (IReadOnlyDictionary<string, string>)_phoneState : new Dictionary<string, string>();
            var fields = ControlFrameV2.BuildStatusFields(zoom, health, active && _phoneV2, _packetGaps, _kfRequests);
            return new ControlFrameV2(ControlFrameV2.TypeStatus, zoom.Ssrc, fields);
        }
    }

    private static Dictionary<string, string> ExtractV2State(Dictionary<string, string> fields)
    {
        var copy = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (var key in ForwardedV2Keys)
        {
            if (fields.TryGetValue(key, out var val)) copy[key] = val;
        }
        return copy;
    }

    private static bool ValidHelloZoom(ZoomMessage hello) =>
        hello.Nonce != 0 && hello.Request == 0 &&
        (hello.Status == 1 || (hello.Minimum > 0 && hello.Maximum > hello.Minimum &&
            hello.Requested >= hello.Minimum && hello.Requested <= hello.Maximum));

    private static bool ValidReplyZoom(ZoomMessage reply, ZoomMessage hello, uint expectedRequest) =>
        reply.Ssrc == hello.Ssrc && reply.Nonce == hello.Nonce &&
        reply.Request == expectedRequest && reply.Minimum == hello.Minimum && reply.Maximum == hello.Maximum &&
        (reply.Status == 1 || (reply.Requested >= hello.Minimum && reply.Requested <= hello.Maximum));

    private async Task NetworkLoop()
    {
        while (!_stop.IsCancellationRequested) {
            try {
                using var client = await _listener.AcceptTcpClientAsync(_stop.Token);
                client.NoDelay = true;
                var stream = client.GetStream();
                var magic = await ControlFrameV2.ReadMagicAsync(stream, _stop.Token);
                var peer = ((IPEndPoint)client.Client.RemoteEndPoint!).Address;
                if (magic == ControlFrameV2.ZoomMagic) {
                    var hello = await ZoomMessage.ReadAfterMagic(stream, _stop.Token);
                    if (hello.Type != 1 || !ValidHelloZoom(hello)) continue;
                    ulong epoch;
                    for (var attempt = 0; ; attempt++) {
                        lock (_gate) { epoch = _epoch; if (Matches(peer, hello, epoch)) break; }
                        if (attempt >= 10) throw new InvalidDataException("Zoom has no matching active video");
                        await Task.Delay(100, _stop.Token);
                    }
                    lock (_gate) {
                        _state = hello with { Type = 2 }; _pending = null; _pendingCommands.Clear(); _sequence = 0;
                        _phoneV2 = false; _phoneState.Clear();
                        _lastPhone = Stopwatch.GetTimestamp();
                    }
                    while (!_stop.IsCancellationRequested) {
                        ZoomMessage request;
                        lock (_gate) {
                            if (!Matches(peer, hello, epoch)) break;
                            request = _pending is not null && Stopwatch.GetElapsedTime(_pendingAt).TotalMilliseconds < 500
                                ? _pending : hello with { Type = 5, Request = 0 };
                            _pending = null;
                        }
                        await ZoomMessage.Write(stream, request, _stop.Token);
                        var reply = await ZoomMessage.Read(stream, _stop.Token);
                        if (reply.Type != (request.Type == 3 ? 4u : 2u) || !ValidReplyZoom(reply, hello, request.Request)) break;
                        lock (_gate) {
                            if (!Matches(peer, hello, epoch)) break;
                            _state = reply with { Type = 2 }; _lastPhone = Stopwatch.GetTimestamp();
                        }
                        await _wake.WaitAsync(100, _stop.Token);
                    }
                } else if (magic == ControlFrameV2.Magic) {
                    var helloFrame = await ControlFrameV2.ReadAfterMagicAsync(stream, _stop.Token);
                    if (helloFrame.Type != ControlFrameV2.TypeHello || !ControlFrameV2.TryExtractZoom(helloFrame, out var hello) || !ValidHelloZoom(hello))
                        continue;
                    ulong epoch;
                    for (var attempt = 0; ; attempt++) {
                        lock (_gate) { epoch = _epoch; if (Matches(peer, hello, epoch)) break; }
                        if (attempt >= 10) throw new InvalidDataException("Control v2 has no matching active video");
                        await Task.Delay(100, _stop.Token);
                    }
                    lock (_gate) {
                        _state = hello with { Type = 2 }; _pending = null; _pendingCommands.Clear(); _sequence = 0;
                        _phoneV2 = true; _phoneState = ExtractV2State(helloFrame.Fields);
                        _lastPhone = Stopwatch.GetTimestamp();
                    }
                    while (!_stop.IsCancellationRequested) {
                        ZoomMessage? zoomCmd = null;
                        PendingCommand? genericCmd = null;
                        int tally;
                        bool crewUi;
                        string cue;
                        uint idSeq;
                        string idName;
                        lock (_gate) {
                            if (!Matches(peer, hello, epoch)) break;
                            _pendingCommands.RemoveAll(c => Stopwatch.GetElapsedTime(c.At).TotalMilliseconds >= 1500);
                            if (_pending is not null && Stopwatch.GetElapsedTime(_pendingAt).TotalMilliseconds < 500) {
                                zoomCmd = _pending;
                                _pending = null;
                            } else if (_pendingCommands.Count > 0) {
                                genericCmd = _pendingCommands[0];
                                _pendingCommands.RemoveAt(0);
                            } else {
                                _pending = null;
                            }
                            tally = _lastTally != 0 && Stopwatch.GetElapsedTime(_lastTally).TotalMilliseconds < 1000 ? _tally : -1;
                            crewUi = tally >= 0 && _crewUi;
                            cue = crewUi && _cueNonce == hello.Nonce ? _cue : "";
                            idSeq = _identifySeq;
                            idName = _identifyName;
                        }
                        var isCommand = zoomCmd is not null || genericCmd is not null;
                        var reqId = zoomCmd?.Request ?? genericCmd?.Request ?? 0u;
                        var outFields = new Dictionary<string, string>(StringComparer.Ordinal) {
                            ["nonce"] = hello.Nonce.ToString(CultureInfo.InvariantCulture),
                            ["req"] = reqId.ToString(CultureInfo.InvariantCulture),
                            ["tally"] = tally.ToString(CultureInfo.InvariantCulture),
                            ["idseq"] = idSeq.ToString(CultureInfo.InvariantCulture)
                        };
                        if (!string.IsNullOrEmpty(idName)) outFields["idname"] = idName;
                        if (crewUi) outFields["crew_ui"] = "1";
                        if (cue.Length != 0) outFields["cue"] = cue;
                        if (zoomCmd is not null) {
                            outFields["zreq"] = zoomCmd.Requested.ToString("0.####", CultureInfo.InvariantCulture);
                        } else if (genericCmd is PendingCommand cmd) {
                            outFields["cmd"] = cmd.Cmd;
                            outFields["val"] = cmd.Val;
                        }

                        var outFrame = new ControlFrameV2(isCommand ? ControlFrameV2.TypeCommand : ControlFrameV2.TypePoll, hello.Ssrc, outFields);
                        await ControlFrameV2.WriteAsync(stream, outFrame, _stop.Token);
                        var replyFrame = await ControlFrameV2.ReadMagicAsync(stream, _stop.Token) == ControlFrameV2.Magic
                            ? await ControlFrameV2.ReadAfterMagicAsync(stream, _stop.Token)
                            : throw new InvalidDataException("Expected CSC2 reply");
                        var expectedType = isCommand ? ControlFrameV2.TypeAck : ControlFrameV2.TypeStatus;
                        if (replyFrame.Type != expectedType || !ControlFrameV2.TryExtractZoom(replyFrame, out var reply) ||
                            !ValidReplyZoom(reply, hello, reqId)) break;
                        bool morePending;
                        lock (_gate) {
                            if (!Matches(peer, hello, epoch)) break;
                            _state = reply with { Type = 2 };
                            _phoneState = ExtractV2State(replyFrame.Fields);
                            _lastPhone = Stopwatch.GetTimestamp();
                            morePending = _pending is not null || _pendingCommands.Count > 0;
                        }
                        if (!morePending) await _wake.WaitAsync(100, _stop.Token);
                    }
                }
            } catch (Exception e) when (e is IOException or SocketException or OperationCanceledException or ObjectDisposedException or InvalidDataException) { }
            finally { lock (_gate) { _state = new(2); _pending = null; _pendingCommands.Clear(); _lastPhone = 0; _phoneV2 = false; _phoneState.Clear(); } }
        }
    }

    public bool Queue(ZoomMessage command)
    {
        lock (_gate) {
            var state = Snapshot();
            if (command.Type != 3 || state.Status is 1 or 4 || command.Ssrc != state.Ssrc || command.Nonce != state.Nonce ||
                command.Requested < state.Minimum || command.Requested > state.Maximum || !float.IsFinite(command.Requested) ||
                _sequence == uint.MaxValue) return false;
            // Receiver assigns monotonically increasing per-connection IDs; UI never replays IDs.
            _pending = command with { Request = ++_sequence }; _pendingAt = Stopwatch.GetTimestamp();
            _state = _state with { Status = 3 };
        }
        SignalWake();
        return true;
    }

    public bool QueueCommand(uint ssrc, ulong nonce, string cmd, string val)
    {
        if (string.IsNullOrEmpty(cmd)) return false;
        lock (_gate) {
            var active = _lastPhone != 0 && Stopwatch.GetElapsedTime(_lastPhone).TotalMilliseconds < 1500 &&
                _lastMedia != 0 && Stopwatch.GetElapsedTime(_lastMedia).TotalMilliseconds < 1500;
            if (!active || !_phoneV2 || ssrc != _state.Ssrc || nonce == 0 || nonce != _state.Nonce ||
                _sequence == uint.MaxValue) return false;
            var cleanCmd = ControlFrameV2.SanitizeValue(cmd, 32);
            var cleanVal = ControlFrameV2.SanitizeValue(val, 64);
            var entry = new PendingCommand(cleanCmd, cleanVal, ++_sequence, Stopwatch.GetTimestamp());
            var existingIdx = _pendingCommands.FindIndex(c => c.Cmd == cleanCmd);
            if (existingIdx >= 0) {
                _pendingCommands[existingIdx] = entry;
            } else {
                if (_pendingCommands.Count >= 16) _pendingCommands.RemoveAt(0);
                _pendingCommands.Add(entry);
            }
        }
        SignalWake();
        return true;
    }

    private void ApplyControlInputs(ControlFrameV2 request)
    {
        bool wake = false;
        lock (_gate) {
            if (request.Fields.TryGetValue("tally", out var tallyRaw) &&
                int.TryParse(tallyRaw, NumberStyles.Integer, CultureInfo.InvariantCulture, out var tally)) {
                var clamped = Math.Clamp(tally, -1, 2);
                if (_tally != clamped) { _tally = clamped; wake = true; }
                _lastTally = Stopwatch.GetTimestamp();
            }
            var crewUi = request.Fields.GetValueOrDefault("crew_ui") == "1";
            ulong cueNonce = 0;
            var cue = crewUi && ulong.TryParse(request.Fields.GetValueOrDefault("cue_nonce"),
                NumberStyles.None, CultureInfo.InvariantCulture, out cueNonce) && cueNonce == _state.Nonce
                ? ControlFrameV2.SanitizeValue(request.Fields.GetValueOrDefault("cue"), 80) : "";
            if (crewUi != _crewUi || cueNonce != _cueNonce || cue != _cue) wake = true;
            _crewUi = crewUi;
            _cueNonce = cueNonce;
            _cue = cue;
            if (request.Fields.TryGetValue("idseq", out var idSeqRaw) &&
                uint.TryParse(idSeqRaw, NumberStyles.Integer, CultureInfo.InvariantCulture, out var idSeq) &&
                idSeq > _identifySeq) {
                _identifySeq = idSeq;
                _identifyName = request.Fields.TryGetValue("idname", out var rawName)
                    ? ControlFrameV2.SanitizeValue(rawName, 48) : "";
                wake = true;
            }
        }
        if (wake) SignalWake();
        if (request.Type == ControlFrameV2.TypeCommand &&
            request.Fields.TryGetValue("nonce", out var nonceRaw) &&
            ulong.TryParse(nonceRaw, NumberStyles.Integer, CultureInfo.InvariantCulture, out var nonce)) {
            if (request.Fields.TryGetValue("zreq", out var zreqRaw) &&
                float.TryParse(zreqRaw, NumberStyles.Float, CultureInfo.InvariantCulture, out var zreq)) {
                Queue(new ZoomMessage(3, request.Ssrc, 0, nonce, Requested: zreq));
            } else if (request.Fields.TryGetValue("cmd", out var cmd) && !string.IsNullOrEmpty(cmd)) {
                request.Fields.TryGetValue("val", out var val);
                QueueCommand(request.Ssrc, nonce, cmd, val ?? "");
            }
        }
    }

    private async Task PipeLoop(string name)
    {
        while (!_stop.IsCancellationRequested) {
            try {
                using var pipe = new NamedPipeServerStream(name, PipeDirection.InOut, 1, PipeTransmissionMode.Byte,
                    PipeOptions.Asynchronous | PipeOptions.CurrentUserOnly, 4096, 4096);
                await pipe.WaitForConnectionAsync(_stop.Token);
                while (!_stop.IsCancellationRequested) {
                    var magic = await ControlFrameV2.ReadMagicAsync(pipe, _stop.Token);
                    if (magic == ControlFrameV2.ZoomMagic) {
                        var request = await ZoomMessage.ReadAfterMagic(pipe, _stop.Token);
                        if (request.Type == 3) Queue(request);
                        else if (request.Type != 5) break;
                        await ZoomMessage.Write(pipe, Snapshot(), _stop.Token);
                    } else if (magic == ControlFrameV2.Magic) {
                        var request = await ControlFrameV2.ReadAfterMagicAsync(pipe, _stop.Token);
                        if (request.Type is not (ControlFrameV2.TypeCommand or ControlFrameV2.TypePoll)) break;
                        ApplyControlInputs(request);
                        await ControlFrameV2.WriteAsync(pipe, SnapshotV2(), _stop.Token);
                    } else {
                        break;
                    }
                }
            } catch (Exception e) when (e is IOException or OperationCanceledException or ObjectDisposedException or InvalidDataException) { }
            finally {
                lock (_gate) {
                    _tally = -1; _lastTally = 0; _crewUi = false; _cueNonce = 0; _cue = "";
                }
                SignalWake();
            }
            if (!_stop.IsCancellationRequested) await Task.Delay(100);
        }
    }

    public void Dispose()
    {
        _stop.Cancel(); _listener.Stop();
        Task.WhenAll(_network, _ipc).GetAwaiter().GetResult();
        _wake.Dispose();
        _stop.Dispose();
    }
}
