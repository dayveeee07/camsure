using System.Buffers.Binary;
using System.Diagnostics;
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
    public static async Task Write(Stream stream, ZoomMessage m, CancellationToken stop)
    {
        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(stop); timeout.CancelAfter(1000);
        await stream.WriteAsync(m.Encode(), timeout.Token);
    }
}

/// Reliable zoom only: one phone, one source IPC consumer, one pending command.
internal sealed class ZoomControl : IDisposable
{
    private readonly object _gate = new();
    private readonly CancellationTokenSource _stop = new();
    private readonly TcpListener _listener;
    private readonly Task _network, _ipc;
    private IPAddress? _peer;
    private uint? _ssrc;
    private ulong _epoch;
    private long _lastMedia, _lastPhone;
    private ZoomMessage _state = new(2);
    private ZoomMessage? _pending;
    private long _pendingAt;
    private uint _sequence;
    public int Port => ((IPEndPoint)_listener.LocalEndpoint).Port;
    public ZoomControl(IPAddress bind, int port, string pipe)
    {
        _listener = new TcpListener(bind, port);
        _listener.Server.ExclusiveAddressUse = true;
        _listener.Start(1);
        _network = Task.Run(NetworkLoop);
        _ipc = Task.Run(() => PipeLoop(pipe + "-zoom"));
    }
    // Call at most once per 200ms (and on RTP epoch change), outside frame queues.
    public void ObserveVideo(IPAddress peer, uint ssrc, ulong epoch)
    {
        lock (_gate) {
            if (_ssrc != ssrc || _epoch != epoch || _peer?.Equals(peer) != true) {
                _state = new(2); _pending = null; _lastPhone = 0;
            }
            _peer = peer; _ssrc = ssrc; _epoch = epoch; _lastMedia = Stopwatch.GetTimestamp();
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
    private async Task NetworkLoop()
    {
        while (!_stop.IsCancellationRequested) {
            try {
                using var client = await _listener.AcceptTcpClientAsync(_stop.Token);
                client.NoDelay = true;
                var stream = client.GetStream();
                var hello = await ZoomMessage.Read(stream, _stop.Token);
                var peer = ((IPEndPoint)client.Client.RemoteEndPoint!).Address;
                if (hello.Type != 1 || hello.Nonce == 0 || hello.Request != 0 ||
                    (hello.Status != 1 && (hello.Minimum <= 0 || hello.Maximum <= hello.Minimum ||
                    hello.Requested < hello.Minimum || hello.Requested > hello.Maximum))) continue;
                // Phone can connect just before the first media packet reaches the receiver.
                ulong epoch;
                for (var attempt = 0; ; attempt++) {
                    lock (_gate) { epoch = _epoch; if (Matches(peer, hello, epoch)) break; }
                    if (attempt >= 10) throw new InvalidDataException("Zoom has no matching active video");
                    await Task.Delay(100, _stop.Token);
                }
                lock (_gate) {
                    _state = hello with { Type = 2 }; _pending = null; _sequence = 0;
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
                    if (reply.Type != (request.Type == 3 ? 4u : 2u) || reply.Ssrc != hello.Ssrc || reply.Nonce != hello.Nonce ||
                        reply.Request != request.Request || reply.Minimum != hello.Minimum || reply.Maximum != hello.Maximum ||
                        (reply.Status != 1 && (reply.Requested < hello.Minimum || reply.Requested > hello.Maximum))) break;
                    lock (_gate) {
                        if (!Matches(peer, hello, epoch)) break;
                        _state = reply with { Type = 2 }; _lastPhone = Stopwatch.GetTimestamp();
                    }
                    await Task.Delay(100, _stop.Token);
                }
            } catch (Exception e) when (e is IOException or SocketException or OperationCanceledException or ObjectDisposedException) { }
            finally { lock (_gate) { _state = new(2); _pending = null; _lastPhone = 0; } }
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
            return true;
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
                    var request = await ZoomMessage.Read(pipe, _stop.Token);
                    if (request.Type == 3) Queue(request);
                    else if (request.Type != 5) break;
                    await ZoomMessage.Write(pipe, Snapshot(), _stop.Token);
                }
            } catch (Exception e) when (e is IOException or OperationCanceledException or ObjectDisposedException) { }
            if (!_stop.IsCancellationRequested) await Task.Delay(100);
        }
    }
    public void Dispose()
    {
        _stop.Cancel(); _listener.Stop();
        Task.WhenAll(_network, _ipc).GetAwaiter().GetResult();
        _stop.Dispose();
    }
}
