package com.camsure.profiler.phase4

import java.net.InetAddress
import java.util.Base64

/** Versioned endpoint discovery; nonce correlation is not authentication. */
object UsbDiscoveryProtocol {
    fun parse(data: ByteArray, nonce: String, peer: InetAddress): Pair<String, Int>? = try {
        val fields = String(data, Charsets.UTF_8).split('|')
        val port = fields.getOrNull(2)?.toIntOrNull()
        if (data.size > 512 || fields.size != 4 || fields[0] != "CSUSB1!" || fields[1] != nonce ||
            !UsbNetworkLink.usable(peer) || port == null || port !in 1..65535 || port == 5003) null
        else {
            val name = String(Base64.getDecoder().decode(fields[3]), Charsets.UTF_8)
                .filter { !it.isISOControl() }.take(100)
            if (name.isBlank()) null else name to port
        }
    } catch (_: IllegalArgumentException) { null }
}
