using System.Net;
using System.Net.Sockets;
using System.Text;

// Discovery supplies endpoints only. The media socket retains its explicit bind/peer.
internal sealed class UsbReceiverDiscovery : IDisposable
{
    internal const int Port = 5003;
    private readonly Socket listener;
    private readonly Socket reply;
    private readonly Thread worker;
    private volatile bool stopping;

    internal static string? Response(string query, int mediaPort, string name)
    {
        var parts = query.Split('|');
        if (parts.Length != 2 || parts[0] != "CSUSB1?" || parts[1].Length != 32 ||
            !parts[1].All(Uri.IsHexDigit)) return null;
        return $"CSUSB1!|{parts[1]}|{mediaPort}|{Convert.ToBase64String(Encoding.UTF8.GetBytes(name))}";
    }

    internal UsbReceiverDiscovery(UsbNetworkSelection link, IPAddress peer, int mediaPort)
    {
        listener = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp);
        reply = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp);
        try {
            listener.ExclusiveAddressUse = false;
            listener.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
            listener.SetSocketOption(SocketOptionLevel.IP, SocketOptionName.PacketInformation, true);
            listener.Bind(new IPEndPoint(IPAddress.Any, Port));
            listener.ReceiveTimeout = 250;
            reply.Bind(new IPEndPoint(link.Address, 0));
        } catch { listener.Dispose(); reply.Dispose(); throw; }
        worker = new Thread(() => {
            var data = new byte[256];
            while (!stopping) {
                try {
                    EndPoint remote = new IPEndPoint(IPAddress.Any, 0);
                    var flags = SocketFlags.None;
                    var length = listener.ReceiveMessageFrom(data, 0, data.Length, ref flags, ref remote, out var info);
                    var adapter = System.Net.NetworkInformation.NetworkInterface.GetAllNetworkInterfaces()
                        .SingleOrDefault(a => a.Id == link.AdapterId);
                    if (!link.IsPresent() || adapter?.GetIPProperties().GetIPv4Properties()?.Index != info.Interface ||
                        !UsbNetworkSelection.AcceptPeer(peer, remote)) continue;
                    var response = Response(Encoding.ASCII.GetString(data, 0, length), mediaPort,
                        Environment.MachineName + " · Camera " + mediaPort);
                    if (response is not null) reply.SendTo(Encoding.UTF8.GetBytes(response), remote);
                } catch (SocketException e) when (e.SocketErrorCode is SocketError.TimedOut or SocketError.WouldBlock) { }
                catch (Exception e) { if (!stopping) Console.Error.WriteLine("USB discovery stopped: " + e.Message); break; }
            }
        }) { IsBackground = true, Name = "camsure-usb-discovery" };
        worker.Start();
    }

    public void Dispose() { stopping = true; listener.Dispose(); worker.Join(); reply.Dispose(); }
}
