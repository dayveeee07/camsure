package com.camsure.profiler.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MicrophoneStreamPolicyTest {

    @Test
    fun wifiAndUsbPoliciesMatchTransportBudgets() {
        val wifi = AudioTransportPolicy.forTransport(isUsb = false)
        assertEquals(24, wifi.queueCapacity)
        assertEquals(250_000_000L, wifi.maxQueuedAgeNs)
        assertEquals(64 * 1024, wifi.sendBufferBytes)
        assertEquals(AudioTransportPolicy.DSCP_EF_TRAFFIC_CLASS, wifi.trafficClass)
        assertTrue(wifi.staggeredRedundancy)
        assertEquals(5_000_000_000L, wifi.maxConsecutiveSendErrorNs)

        val usb = AudioTransportPolicy.forTransport(isUsb = true)
        assertEquals(15, usb.queueCapacity)
        assertEquals(100_000_000L, usb.maxQueuedAgeNs)
        assertEquals(64 * 1024, usb.sendBufferBytes)
        assertNull(usb.trafficClass)
        assertFalse(usb.staggeredRedundancy)
        assertEquals(0L, usb.maxConsecutiveSendErrorNs)
    }

    @Test
    fun staggeredRedundancyRepeatsPreviousPacketAndDropsCacheOnMute() {
        val redundancy = StaggeredAudioRedundancy()
        val p1 = byteArrayOf(1)
        val p2 = byteArrayOf(2)
        val p3 = byteArrayOf(3)
        val p4 = byteArrayOf(4)

        assertNull(redundancy.onSend(p1, muted = false, enabled = true))
        assertSame(p1, redundancy.onSend(p2, muted = false, enabled = true))
        // Muting immediately drops cached unmuted audio and emits no repeat.
        assertNull(redundancy.onSend(p3, muted = true, enabled = true))
        // Unmuting after mute does not repeat the muted packet or stale p2.
        assertNull(redundancy.onSend(p4, muted = false, enabled = true))
        // USB disables redundancy entirely.
        assertNull(redundancy.onSend(p1, muted = false, enabled = false))
    }

    @Test
    fun transientSendErrorBudgetSurvivesWifiBlipsAndFailsAfterFiveSecondsOrOnUsb() {
        val wifiBudget = TransientSendErrorBudget(5_000_000_000L)
        assertFalse(wifiBudget.onFailure(1_000_000_000L))
        assertFalse(wifiBudget.onFailure(5_999_999_999L))
        wifiBudget.onSuccess()
        // After recovery, the 5-second budget resets cleanly.
        assertFalse(wifiBudget.onFailure(7_000_000_000L))
        assertFalse(wifiBudget.onFailure(11_999_999_999L))
        assertTrue(wifiBudget.onFailure(12_000_000_000L))

        val usbBudget = TransientSendErrorBudget(0L)
        assertTrue(usbBudget.onFailure(1_000_000_000L))
    }
}
