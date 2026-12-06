package com.camsure.profiler.phase4

import org.junit.Assert.*
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class WirelessSlotLeaseTest {
    private val identity = WirelessSlotIdentity("0123456789abcdef0123456789abcdef", UUID(1, 2))
    @Test fun realSocketClaimHeartbeatAndRelease() {
        DatagramSocket(0, InetAddress.getLoopbackAddress()).use { server ->
            server.soTimeout = 3_000
            val renewed = CountDownLatch(1); val released = CountDownLatch(1)
            val lost = AtomicBoolean(false)
            val worker = Thread {
                try {
                    while (released.count > 0) {
                        val bytes = ByteArray(97); val packet = DatagramPacket(bytes, bytes.size); server.receive(packet)
                        assertEquals(96, packet.length)
                        val operation = bytes[5].toInt()
                        if (operation == WirelessSlotProtocol.RENEW_WITH_VIDEO) continue // legacy receiver
                        if (operation == 3) renewed.countDown()
                        if (operation == 4) released.countDown()
                        bytes[5] = (operation or 128).toByte(); bytes[6] = if (operation == 4) 0 else 1
                        server.send(DatagramPacket(bytes, 96, packet.socketAddress))
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }
            val endpoint = FixedReceiverEndpoint(InetAddress.getLoopbackAddress(), server.localPort)
            WirelessSlotLease(endpoint, identity, 42) { lost.set(true) }.use { client ->
                client.acquire()
                assertTrue("heartbeat must run off sender/UI", renewed.await(3, TimeUnit.SECONDS))
                assertFalse(lost.get())
            }
            assertTrue("Stop releases reservation", released.await(2, TimeUnit.SECONDS))
            worker.join(1_000)
        }
    }
    @Test fun feedbackFollowsFreshVideoForTheCurrentLease() {
        DatagramSocket(0, InetAddress.getLoopbackAddress()).use { server ->
            server.soTimeout = 5_000
            val statuses = java.util.concurrent.LinkedBlockingQueue<Boolean>()
            val worker = Thread {
                var renewals = 0
                try {
                    while (true) {
                        val bytes = ByteArray(96)
                        val packet = DatagramPacket(bytes, bytes.size)
                        server.receive(packet)
                        val op = bytes[5].toInt()
                        bytes[5] = (op or 128).toByte()
                        bytes[6] = when (op) {
                            4 -> 0
                            WirelessSlotProtocol.RENEW_WITH_VIDEO -> if (++renewals == 2) 5 else 1
                            else -> 1
                        }
                        server.send(DatagramPacket(bytes, bytes.size, packet.socketAddress))
                        if (op == 4) break
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }
            val endpoint = FixedReceiverEndpoint(InetAddress.getLoopbackAddress(), server.localPort)
            WirelessSlotLease(endpoint, identity, 42, onVideoStatus = { if (it != null) statuses.add(it) }) {}.use { client ->
                client.acquire()
                assertEquals(false, statuses.poll(3, TimeUnit.SECONDS))
                assertEquals(true, statuses.poll(3, TimeUnit.SECONDS))
                assertEquals(false, statuses.poll(3, TimeUnit.SECONDS))
            }
            worker.join(1_000)
        }
    }
    @Test fun busySlotRefusesAcquisition() {
        DatagramSocket(0, InetAddress.getLoopbackAddress()).use { server ->
            server.soTimeout = 2_000
            val worker = Thread {
                val bytes = ByteArray(96); val packet = DatagramPacket(bytes, bytes.size); server.receive(packet)
                bytes[5] = 0x82.toByte(); bytes[6] = 2
                server.send(DatagramPacket(bytes, bytes.size, packet.socketAddress))
            }.apply { isDaemon = true; start() }
            val client = WirelessSlotLease(FixedReceiverEndpoint(InetAddress.getLoopbackAddress(), server.localPort), identity, 43) {}
            try { client.acquire(); fail("A second phone must be rejected") }
            catch (expected: IllegalStateException) { assertTrue(expected.message!!.contains("in use")) }
            finally { client.close(); worker.join(1_000) }
        }
    }
}
