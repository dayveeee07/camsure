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
        await RunV2Async();
        Console.WriteLine("PASS: zoom wire fixture, malformed/NaN rejection, real TCP + duplex IPC, ACK/rejection, two-source isolation, disconnect/reconnect without replay, stale nonce and partial-frame cleanup, plus CSC2 tally/identify/telemetry and crew cues.");
    }

    private static async Task FakePhoneV2(int port, uint ssrc, ulong nonce, float min, float max,
        List<(int Tally, uint IdSeq, string IdName, string Cue)> observed,
        List<(string Cmd, string Val)> observedCmds,
        CancellationToken stop)
    {
        try {
            using var phone = new TcpClient(); await phone.ConnectAsync(IPAddress.Loopback, port, stop);
            phone.NoDelay = true; var stream = phone.GetStream();
            var z = new ZoomMessage(1, ssrc, Nonce: nonce, Minimum: min, Maximum: max, Status: 0);
            var health = new Dictionary<string, string> {
                ["bat"] = "87", ["chg"] = "1", ["temp"] = "33.5", ["therm"] = "1",
                ["fps"] = "30.0", ["kbps"] = "7800", ["lens"] = "24 mm",
                ["cwbm"] = "auto,incandescent,daylight", ["wbm"] = "auto", ["crew_v"] = "1"
            };
            await ControlFrameV2.WriteAsync(stream, new ControlFrameV2(ControlFrameV2.TypeHello, ssrc,
                ControlFrameV2.BuildStatusFields(z, health, true, 0, 0)), stop);
            while (!stop.IsCancellationRequested) {
                var magic = await ControlFrameV2.ReadMagicAsync(stream, stop);
                Require(magic == ControlFrameV2.Magic, "FakePhoneV2 expected CSC2");
                var req = await ControlFrameV2.ReadAfterMagicAsync(stream, stop);
                Require(req.Ssrc == ssrc && req.Fields["nonce"] == nonce.ToString(), "FakePhoneV2 session check");
                int tally = req.Fields.TryGetValue("tally", out var t) ? int.Parse(t) : 0;
                uint idSeq = req.Fields.TryGetValue("idseq", out var s) ? uint.Parse(s) : 0;
                string idName = req.Fields.TryGetValue("idname", out var n) ? n : "";
                var cue = req.Fields.GetValueOrDefault("cue", "");
                lock (observed) observed.Add((tally, idSeq, idName, cue));
                if (req.Fields.GetValueOrDefault("crew_ui") == "1" && cue == "7|next|Choir · wide") {
                    health["cue_seen"] = "7";
                    health["cue_reply_to"] = "7";
                    health["cue_reply"] = "ready";
                } else {
                    health.Remove("cue_seen");
                    health.Remove("cue_reply_to");
                    health.Remove("cue_reply");
                }
                if (req.Type == ControlFrameV2.TypeCommand && req.Fields.TryGetValue("zreq", out var zr)) {
                    var val = float.Parse(zr, System.Globalization.CultureInfo.InvariantCulture);
                    z = z with { Requested = val, Submitted = val, Request = uint.Parse(req.Fields["req"]) };
                } else if (req.Type == ControlFrameV2.TypeCommand && req.Fields.TryGetValue("cmd", out var cmd)) {
                    var val = req.Fields.GetValueOrDefault("val", "");
                    lock (observedCmds) observedCmds.Add((cmd, val));
                    if (cmd == "wb_mode") health["wbm"] = val;
                    z = z with { Request = uint.Parse(req.Fields["req"]) };
                } else {
                    z = z with { Request = 0 };
                }
                var replyType = req.Type == ControlFrameV2.TypeCommand ? ControlFrameV2.TypeAck : ControlFrameV2.TypeStatus;
                await ControlFrameV2.WriteAsync(stream, new ControlFrameV2(replyType, ssrc,
                    ControlFrameV2.BuildStatusFields(z, health, true, 0, 0)), stop);
            }
        } catch (Exception e) when (e is IOException or OperationCanceledException or SocketException or ObjectDisposedException) { }
    }

    private static async Task RunV2Async()
    {
        var roundTrip = new ControlFrameV2(ControlFrameV2.TypeStatus, 0x12345678u, new Dictionary<string, string> {
            ["nonce"] = "42", ["bat"] = "91", ["lens"] = "Main 24mm"
        });
        var decoded = ControlFrameV2.Decode(roundTrip.Encode());
        Require(decoded.Type == ControlFrameV2.TypeStatus && decoded.Ssrc == 0x12345678u &&
            decoded.Fields["bat"] == "91" && decoded.Fields["lens"] == "Main 24mm", "CSC2 frame round-trip");

        var name = "camsure-v2-test-" + Guid.NewGuid().ToString("N");
        using var first = new ZoomControl(IPAddress.Loopback, 0, name + "a");
        using var second = new ZoomControl(IPAddress.Loopback, 0, name + "b");
        using var stop = new CancellationTokenSource();
        var beat = Heartbeat(first, second, stop.Token);
        first.ObserveVideo(IPAddress.Loopback, 11, 101); second.ObserveVideo(IPAddress.Loopback, 22, 202);
        first.ObserveStats(3, 2);
        var obs1 = new List<(int Tally, uint IdSeq, string IdName, string Cue)>();
        var obs2 = new List<(int Tally, uint IdSeq, string IdName, string Cue)>();
        var cmds1 = new List<(string Cmd, string Val)>();
        var cmds2 = new List<(string Cmd, string Val)>();
        const ulong firstNonce = 0x800000000000006f;
        var nonceText = firstNonce.ToString(System.Globalization.CultureInfo.InvariantCulture);
        var p1 = FakePhoneV2(first.Port, 11, firstNonce, 1f, 8f, obs1, cmds1, stop.Token);
        var p2 = FakePhoneV2(second.Port, 22, 222, 1f, 4f, obs2, cmds2, stop.Token);
        await Wait(() => first.SnapshotV2().Fields.GetValueOrDefault("v2") == "1" &&
                         second.SnapshotV2().Fields.GetValueOrDefault("v2") == "1", "CSC2 hello");

        using (var pipe = new NamedPipeClientStream(".", name + "a-zoom", PipeDirection.InOut, PipeOptions.Asynchronous)) {
            await pipe.ConnectAsync(2000);
            var cmd = new ControlFrameV2(ControlFrameV2.TypeCommand, 11, new Dictionary<string, string> {
                ["nonce"] = nonceText, ["tally"] = "2", ["idseq"] = "1", ["idname"] = "Pulpit", ["zreq"] = "2.5",
                ["crew_ui"] = "1", ["cue_nonce"] = nonceText, ["cue"] = "7|next|Choir · wide"
            });
            await ControlFrameV2.WriteAsync(pipe, cmd, stop.Token);
            var magic = await ControlFrameV2.ReadMagicAsync(pipe, stop.Token);
            Require(magic == ControlFrameV2.Magic, "Pipe CSC2 reply magic");
            var reply = await ControlFrameV2.ReadAfterMagicAsync(pipe, stop.Token);
            Require(reply.Fields["bat"] == "87" && reply.Fields["gaps"] == "3" && reply.Fields["kfreq"] == "2",
                "Pipe CSC2 health & stats");
            await Wait(() => first.SnapshotV2().Fields.GetValueOrDefault("cue_reply") == "ready", "Phone 1 cue reply");
            var cuePoll = new ControlFrameV2(ControlFrameV2.TypePoll, 0, new Dictionary<string, string> {
                ["tally"] = "2", ["crew_ui"] = "1", ["cue_nonce"] = nonceText, ["cue"] = "7|next|Choir · wide"
            });
            await ControlFrameV2.WriteAsync(pipe, cuePoll, stop.Token);
            Require(await ControlFrameV2.ReadMagicAsync(pipe, stop.Token) == ControlFrameV2.Magic, "Pipe cue reply magic");
            var cueReply = await ControlFrameV2.ReadAfterMagicAsync(pipe, stop.Token);
            Require(cueReply.Fields["cue_seen"] == "7" && cueReply.Fields["cue_reply_to"] == "7" &&
                cueReply.Fields["cue_reply"] == "ready", "Phone 1 reply routed back to OBS with cue ID");

            cuePoll.Fields["cue_nonce"] = "222";
            cuePoll.Fields["cue"] = "8|now|Other session";
            await ControlFrameV2.WriteAsync(pipe, cuePoll, stop.Token);
            Require(await ControlFrameV2.ReadMagicAsync(pipe, stop.Token) == ControlFrameV2.Magic, "Pipe stale cue poll");
            _ = await ControlFrameV2.ReadAfterMagicAsync(pipe, stop.Token);
            await Wait(() => !first.SnapshotV2().Fields.ContainsKey("cue_seen"), "Stale nonce cue withheld");

            var wbCmd = new ControlFrameV2(ControlFrameV2.TypeCommand, 11, new Dictionary<string, string> {
                ["nonce"] = nonceText, ["cmd"] = "wb_mode", ["val"] = "incandescent"
            });
            await ControlFrameV2.WriteAsync(pipe, wbCmd, stop.Token);
            Require(await ControlFrameV2.ReadMagicAsync(pipe, stop.Token) == ControlFrameV2.Magic, "Pipe CSC2 cmd reply magic");
            _ = await ControlFrameV2.ReadAfterMagicAsync(pipe, stop.Token);

            // Multi-command scene-override burst drains FIFO without dropping earlier commands.
            var zoomSmoothCmd = new ControlFrameV2(ControlFrameV2.TypeCommand, 11, new Dictionary<string, string> {
                ["nonce"] = nonceText, ["cmd"] = "zoom_smooth", ["val"] = "2.2500|1200"
            });
            var evCmd = new ControlFrameV2(ControlFrameV2.TypeCommand, 11, new Dictionary<string, string> {
                ["nonce"] = nonceText, ["cmd"] = "ev", ["val"] = "2"
            });
            await ControlFrameV2.WriteAsync(pipe, zoomSmoothCmd, stop.Token);
            Require(await ControlFrameV2.ReadMagicAsync(pipe, stop.Token) == ControlFrameV2.Magic, "Pipe zoom_smooth reply magic");
            _ = await ControlFrameV2.ReadAfterMagicAsync(pipe, stop.Token);
            await ControlFrameV2.WriteAsync(pipe, evCmd, stop.Token);
            Require(await ControlFrameV2.ReadMagicAsync(pipe, stop.Token) == ControlFrameV2.Magic, "Pipe ev reply magic");
            _ = await ControlFrameV2.ReadAfterMagicAsync(pipe, stop.Token);
        }
        await Wait(() => {
            lock (obs1) return obs1.Any(x => x.Tally == 2 && x.IdSeq == 1 && x.IdName == "Pulpit" && x.Cue == "7|next|Choir · wide");
        }, "Phone 1 received Program tally, Identify and cue");
        await Wait(() => {
            lock (obs1) return obs1.LastOrDefault().Tally == -1;
        }, "Phone 1 reports unknown after OBS disconnect");
        await Wait(() => {
            lock (cmds1) return cmds1.Any(c => c.Cmd == "wb_mode" && c.Val == "incandescent") &&
                cmds1.Any(c => c.Cmd == "zoom_smooth" && c.Val == "2.2500|1200") &&
                cmds1.Any(c => c.Cmd == "ev" && c.Val == "2");
        }, "Phone 1 received remote wb_mode and multi-command scene override burst");
        await Wait(() => first.SnapshotV2().Fields.GetValueOrDefault("wbm") == "incandescent", "Updated wbm reflected in SnapshotV2");
        await Wait(() => first.Snapshot().Submitted == 2.5f, "Phone 1 zoom via CSC2");
        lock (obs1) Require(obs1.All(x => x.Cue != "8|now|Other session"), "Stale cue does not reach phone 1");
        lock (obs2) Require(obs2.All(x => x.Tally == -1 && x.IdSeq == 0 && x.Cue.Length == 0), "Phone 2 tally/identify/cue isolation");
        lock (cmds2) Require(cmds2.Count == 0, "Phone 2 command isolation");
        stop.Cancel();
        try { await beat; } catch (OperationCanceledException) { }
        await Task.WhenAll(p1, p2);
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
