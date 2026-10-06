package com.camsure.profiler.phase4

import android.os.Handler
import android.os.Looper
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

data class UsbReceiver(val name: String, val link: UsbNetworkLink, val endpoint: FixedReceiverEndpoint) {
    override fun toString() = name
}

/** Short foreground probe on candidate downstream links, never the default route. */
class UsbReceiverDiscovery(private val links: List<UsbNetworkLink>, private val update: (List<UsbReceiver>, String) -> Unit) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val sockets = CopyOnWriteArrayList<DatagramSocket>()
    @Volatile private var closed = false
    fun start() {
        Thread({
            val found = linkedMapOf<String, UsbReceiver>()
            try {
                val nonce = UUID.randomUUID().toString().replace("-", "")
                val query = "CSUSB1?|$nonce".toByteArray(Charsets.US_ASCII)
                val probes = links.take(16).filter { it.isPresent() && it.prefixLength.toInt() in 1..30 }.mapNotNull { link ->
                    try {
                        val socket = DatagramSocket(null)
                        sockets.add(socket)
                        socket.bind(InetSocketAddress(link.address, 0))
                        socket.broadcast = true
                        socket.soTimeout = 50
                        val bytes = link.address.address.copyOf()
                        for (bit in link.prefixLength.toInt() until 32)
                            bytes[bit / 8] = (bytes[bit / 8].toInt() or (1 shl (7 - bit % 8))).toByte()
                        Triple(link, socket, InetAddress.getByAddress(bytes))
                    } catch (_: Exception) { null }
                }
                repeat(3) {
                    if (closed) return@Thread
                    probes.forEach { (_, socket, broadcast) ->
                        try { socket.send(DatagramPacket(query, query.size, broadcast, 5003)) } catch (_: Exception) { }
                    }
                    val deadline = android.os.SystemClock.elapsedRealtime() + 700
                    while (!closed && android.os.SystemClock.elapsedRealtime() < deadline) {
                        if (probes.isEmpty()) break
                        probes.forEach { (link, socket, _) ->
                            try {
                                val packet = DatagramPacket(ByteArray(512), 512)
                                socket.receive(packet)
                                val response = UsbDiscoveryProtocol.parse(packet.data.copyOf(packet.length), nonce, packet.address)
                                if (response != null && link.hasExclusivePeerRoute(packet.address) && found.size < 32) {
                                    found["${link.interfaceIndex}|${packet.address}|${response.second}"] =
                                        UsbReceiver(response.first, link, FixedReceiverEndpoint(packet.address, response.second))
                                }
                            } catch (_: SocketTimeoutException) { } catch (_: Exception) { }
                        }
                    }
                }
                main.post { if (!closed) update(found.values.toList(), if (found.isEmpty())
                    "No USB receiver found. Enable USB tethering, start the USB receiver in OBS, then Find PC. Check the Windows firewall or use Advanced."
                    else "USB receiver found. Select your OBS camera, then Start.") }
            } finally { sockets.forEach { it.close() }; sockets.clear() }
        }, "camsure-usb-discovery").start()
    }
    override fun close() { closed = true; sockets.forEach { it.close() } }
}
