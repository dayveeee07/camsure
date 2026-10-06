using System.Diagnostics;
using System.IO.Pipes;
using System.Net;
using System.Net.Sockets;

internal static class ZoomControlSelfTest
{
    private static void Require(bool ok, string message) { if (!ok) throw new InvalidOperationException(message); }
    private static async Task Wait(Func<bool> condition, string message)
    {
        for (int i = 0; i < 150; i++) { if (condition()) return; await Task.Delay(20); }
        throw new InvalidOperationException(message);
    }
    internal static async Task FakePhone(int port, uint ssrc, ulong nonce, float min, float max,
        CancellationToken stop, bool rejectSix = false)
    {
        try {
            using var phone = new TcpClient(); await phone.ConnectAsync(IPAddress.Loopback, port, stop);
            phone.NoDelay = true; var stream = phone.GetStream();
            var state = new ZoomMessage(1, ssrc, Nonce: nonce, Minimum: min, Maximum: max, Status: max > min ? 0u : 1u);
            await ZoomMessage.Write(stream, state, stop);
            while (!stop.IsCancellationRequested) {
                var request = await ZoomMessage.Read(stream, stop);
                Require(request.Ssrc == ssrc && request.Nonce == nonce, "Fake phone received wrong session");
                if (request.Type == 3) {
                    if (rejectSix && request.Requested == 6) state = state with { Requested = 6, Status = 2 };
                    else state = state with { Requested = request.Requested, Submitted = request.Requested, Status = 0 };
                }
                await ZoomMessage.Write(stream, state with { Type = request.Type == 3 ? 4u : 2u, Request = request.Request }, stop);
            }
        } catch (Exception e) when (e is IOException or OperationCanceledException or SocketException or ObjectDisposedException) { }
    }
    private static Task Heartbeat(ZoomControl first, ZoomControl second, CancellationToken stop) => Task.Run(async () => {
        while (!stop.IsCancellationRequested) {
            first.ObserveVideo(IPAddress.Loopback, 11, 101);
            second.ObserveVideo(IPAddress.Loopback, 22, 202);
            await Task.Delay(100, stop);
        }
    });
    public static void Run() => RunAsync().GetAwaiter().GetResult();
    private static async Task RunAsync()
    {
        var fixture = new ZoomMessage(1, 0x12345678, Nonce: 0x0102030405060708, Minimum: .5f, Maximum: 8, Status: 0);
        Require(Convert.ToHexString(fixture.Encode()).ToLowerInvariant() ==
            "43535a3100000001123456780000000001020304050607083f000000410000003f8000003f8000007fc0000000000000" +
            "00000000000000000000000000000000", "Cross-platform zoom wire fixture");
        var reserved = fixture.Encode(); reserved[63] = 1;
        foreach (var bytes in new[] { fixture.Encode()[..63], reserved, (fixture with { Requested = float.NaN }).Encode() }) {
            try { ZoomMessage.Decode(bytes); throw new InvalidOperationException("Malformed zoom frame accepted"); }
            catch (InvalidDataException) { }
        }
        var name = "camsure-zoom-test-" + Guid.NewGuid().ToString("N");
        using var first = new ZoomControl(IPAddress.Loopback, 0, name + "a");
        using var second = new ZoomControl(IPAddress.Loopback, 0, name + "b");
        using var stop = new CancellationTokenSource();
        var beat = Heartbeat(first, second, stop.Token);
        first.ObserveVideo(IPAddress.Loopback, 11, 101); second.ObserveVideo(IPAddress.Loopback, 22, 202);
        using var firstPhoneStop = new CancellationTokenSource();
        var phone1 = FakePhone(first.Port, 11, 111, .5f, 8, firstPhoneStop.Token, true);
        var phone2 = FakePhone(second.Port, 22, 222, 1, 4, stop.Token);
        await Wait(() => first.Snapshot().Nonce == 111 && second.Snapshot().Nonce == 222, "Phone hello/capabilities");
        var initial = first.Snapshot();
        Require(!first.Queue(initial with { Type = 3, Nonce = 999, Requested = 2 }), "Stale nonce accepted");
        Require(!first.Queue(initial with { Type = 3, Ssrc = 22, Requested = 2 }), "Other source accepted");
        Require(!first.Queue(initial with { Type = 3, Requested = 9 }), "Out-of-range accepted");
        Require(!first.Queue(initial with { Type = 3, Requested = float.NaN }), "NaN command accepted");
        using (var pipe = new NamedPipeClientStream(".", name + "a-zoom", PipeDirection.InOut, PipeOptions.Asynchronous)) {
            await pipe.ConnectAsync(2000);
            await ZoomMessage.Write(pipe, initial with { Type = 3, Requested = 3.25f }, stop.Token);
            _ = await ZoomMessage.Read(pipe, stop.Token);
            await Wait(() => first.Snapshot().Submitted == 3.25f, "IPC -> TCP -> phone acknowledgement");
        }
        Require(second.Snapshot().Submitted == 1, "Source isolation");
        Require(first.Queue(first.Snapshot() with { Type = 3, Requested = 6 }), "Valid rejection command");
        await Wait(() => first.Snapshot().Status == 2, "Rejected command status");
        Require(first.Snapshot().Submitted == 3.25f, "Rejected request claimed submission");
        firstPhoneStop.Cancel(); await phone1;
        await Wait(() => first.Snapshot().Status == 4, "Disconnect unavailable");
        var restart = FakePhone(first.Port, 11, 333, .5f, 8, stop.Token);
        await Wait(() => first.Snapshot().Nonce == 333, "Control reconnect");
        Require(first.Snapshot().Submitted == 1 && !first.Queue(initial with { Type = 3, Requested = 2 }), "Reconnect replay/nonce rejection");
        // Native IPC client disappearing mid-frame must not hold the server forever.
        using (var partial = new NamedPipeClientStream(".", name + "a-zoom", PipeDirection.InOut, PipeOptions.Asynchronous)) {
            await partial.ConnectAsync(2000); await partial.WriteAsync(new byte[] { 0x43, 0x53 });
        }
        stop.Cancel();
        try { await beat; } catch (OperationCanceledException) { }
        await Task.WhenAll(phone2, restart);
        Console.WriteLine("PASS: zoom wire fixture, malformed/NaN rejection, real TCP + duplex IPC, ACK/rejection, two-source isolation, disconnect/reconnect without replay, stale nonce and partial-frame cleanup.");
    }
    public static int Native(string executable, string? plugin = null, string? data = null) => NativeAsync(executable, plugin, data).GetAwaiter().GetResult();
    private static async Task<int> NativeAsync(string executable, string? plugin, string? data)
    {
        var name = "camsure-zoom-native-" + Guid.NewGuid().ToString("N");
        using var first = new ZoomControl(IPAddress.Loopback, 0, name + "a");
        using var second = new ZoomControl(IPAddress.Loopback, 0, name + "b");
        using var stop = new CancellationTokenSource();
        first.ObserveVideo(IPAddress.Loopback, 11, 101); second.ObserveVideo(IPAddress.Loopback, 22, 202);
        var beat = Heartbeat(first, second, stop.Token);
        var phone1 = FakePhone(first.Port, 11, 111, .5f, 8, stop.Token);
        var phone2 = FakePhone(second.Port, 22, 222, 1, 4, stop.Token);
        await Wait(() => first.Snapshot().Nonce == 111 && second.Snapshot().Nonce == 222, "Native phone connections");
        var info = new ProcessStartInfo(executable) { UseShellExecute = false, CreateNoWindow = true,
            RedirectStandardOutput = true, RedirectStandardError = true };
        if (plugin is not null) {
            info.WorkingDirectory = @"C:\Program Files\obs-studio\bin\64bit";
            info.ArgumentList.Add(plugin); info.ArgumentList.Add(data!); info.ArgumentList.Add("--zoom");
        }
        info.ArgumentList.Add(name + "a"); info.ArgumentList.Add(name + "b");
        using var process = Process.Start(info)!;
        var output = process.StandardOutput.ReadToEndAsync();
        var errors = process.StandardError.ReadToEndAsync();
        using var timeout = new CancellationTokenSource(20000);
        try {
            await process.WaitForExitAsync(timeout.Token);
            Console.Write(await output); Console.Write(await errors);
            Require(process.ExitCode == 0 && first.Snapshot().Submitted == 3.25f && second.Snapshot().Submitted == 1,
                "Native OBS zoom command and independent source state");
            Console.WriteLine("PASS: native OBS zoom integration through actual local IPC and TCP; independent synthetic phone states verified.");
        }
        finally {
            if (!process.HasExited) process.Kill();
            stop.Cancel(); try { await beat; } catch (OperationCanceledException) { }
            await Task.WhenAll(phone1, phone2);
        }
        return 0;
    }
}
