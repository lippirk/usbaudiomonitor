package com.benanson.usbaudiomonitor.android

import com.benanson.usbaudiomonitor.core.DiagnosisReport
import com.benanson.usbaudiomonitor.core.EventType
import com.benanson.usbaudiomonitor.core.FaultClass
import com.benanson.usbaudiomonitor.core.KeyAction
import com.benanson.usbaudiomonitor.core.KeyCodes
import com.benanson.usbaudiomonitor.core.MonitorEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MainActivityFormattingTest {

    @Test
    fun formatConnectedHardwareHandlesEmptyAndMultipleDevices() {
        assertEquals(
            "No USB or audio endpoints reported.",
            MainActivity.formatConnectedHardware(emptyList())
        )

        val formatted = MainActivity.formatConnectedHardware(
            listOf(
                ConnectedDeviceInfo("USB", "USB-C Adapter", "VID:PID 18d1:5034"),
                ConnectedDeviceInfo("AUDIO", "USB Headset", "type=TYPE_USB_HEADSET id=12 dir=OUT/IN")
            )
        )
        assertTrue(formatted.contains("[USB] USB-C Adapter"))
        assertTrue(formatted.contains("VID:PID 18d1:5034"))
        assertTrue(formatted.contains("[AUDIO] USB Headset"))
        assertTrue(formatted.contains("type=TYPE_USB_HEADSET"))
    }

    @Test
    fun formatDiagnosisTitleMapsFaultClassesAndClampsConfidence() {
        val base = DiagnosisReport(
            faultClass = FaultClass.NO_FAULTS,
            confidence = 0.90,
            totalEvents = 4,
            usbDisconnectCount = 0,
            usbCorrelatedNoisyCount = 0,
            usbCorrelatedStopCount = 0,
            phantomKeyCount = 0,
            blockedKeyCount = 0,
            keyCorrelatedStopCount = 0,
            unexplainedNoisyCount = 0,
            unexplainedStopCount = 0,
            bounceClusterCount = 0,
            bounceClusters = emptyList(),
            shortBouncePressCount = 0,
            suspiciousDevices = emptyList(),
            recommendations = emptyList()
        )

        assertEquals("No Faults Detected (90%)", MainActivity.formatDiagnosisTitle(base))
        assertEquals(
            "TRRS Phantom Buttons (85%)",
            MainActivity.formatDiagnosisTitle(base.copy(faultClass = FaultClass.TRRS_PHANTOM_BUTTONS, confidence = 0.85))
        )
        assertEquals(
            "USB Port Dropout (100%)",
            MainActivity.formatDiagnosisTitle(base.copy(faultClass = FaultClass.USB_PORT_DROPOUT, confidence = 1.4))
        )
        assertEquals(
            "Unexplained Playback Drop (0%)",
            MainActivity.formatDiagnosisTitle(base.copy(faultClass = FaultClass.UNEXPLAINED_PLAYBACK_DROP, confidence = Double.NaN))
        )
        assertEquals(
            "Mixed Hardware Fault (0%)",
            MainActivity.formatDiagnosisTitle(base.copy(faultClass = FaultClass.MIXED_HARDWARE_FAULT, confidence = -0.2))
        )
    }

    @Test
    fun formatDiagnosisStatsAndRecommendationsIncludeAllRequiredCounts() {
        val report = DiagnosisReport(
            faultClass = FaultClass.TRRS_PHANTOM_BUTTONS,
            confidence = 0.85,
            totalEvents = 12,
            usbDisconnectCount = 1,
            usbCorrelatedNoisyCount = 1,
            usbCorrelatedStopCount = 2,
            phantomKeyCount = 5,
            blockedKeyCount = 3,
            keyCorrelatedStopCount = 4,
            unexplainedNoisyCount = 0,
            unexplainedStopCount = 1,
            bounceClusterCount = 2,
            bounceClusters = emptyList(),
            shortBouncePressCount = 4,
            suspiciousDevices = listOf("USB-C to 3.5mm Adapter"),
            recommendations = listOf("First recommendation", "Second recommendation")
        )

        val stats = MainActivity.formatDiagnosisStats(report)
        assertTrue(stats.contains("Phantom keys: 5"))
        assertTrue(stats.contains("Blocked: 3"))
        assertTrue(stats.contains("USB disconnects: 1"))
        assertTrue(stats.contains("Bounce clusters: 2"))
        assertTrue(stats.contains("Short presses: 4"))
        assertTrue(stats.contains("Correlated drops: 7"))
        assertTrue(stats.contains("USB-C to 3.5mm Adapter"))

        val recs = MainActivity.formatDiagnosisRecommendations(report)
        assertEquals("• First recommendation\n• Second recommendation", recs)

        val emptyRecs = MainActivity.formatDiagnosisRecommendations(report.copy(recommendations = emptyList()))
        assertEquals("• No recommendations.", emptyRecs)
    }

    @Test
    fun formatEventCountLabelHandlesZeroSingleAndCappedCounts() {
        assertEquals("0 events", MainActivity.formatEventCountLabel(0, 0))
        assertEquals("1 event", MainActivity.formatEventCountLabel(1, 1))
        assertEquals("42 events", MainActivity.formatEventCountLabel(42, 42))
        assertEquals("150 events (latest 100)", MainActivity.formatEventCountLabel(150, 100))
    }

    @Test
    fun buildEventTitleAndSubtitleCoverKeyUsbAudioAndMarkerEvents() {
        val blockedKey = MonitorEvent(
            timestampMs = 1_000L,
            type = EventType.KEY_EVENT,
            deviceName = "USB-C Adapter",
            vendorId = "0x18d1",
            productId = "0x5034",
            keyCode = KeyCodes.KEYCODE_HEADSETHOOK,
            keyCodeName = "KEYCODE_HEADSETHOOK",
            keyAction = KeyAction.UP,
            pressDurationMs = 18L,
            isExternal = true,
            blocked = true,
            blockReason = "usb_headset_key_blocked"
        )
        assertEquals(
            "KEYCODE_HEADSETHOOK UP (18ms) • USB-C Adapter",
            MainActivity.buildEventTitle(blockedKey)
        )
        assertEquals(
            "VID:PID 0x18d1:0x5034 • external • guard=usb_headset_key_blocked",
            MainActivity.buildEventSubtitle(blockedKey)
        )

        val usbDetach = MonitorEvent(
            timestampMs = 2_000L,
            type = EventType.USB_DETACHED,
            deviceName = "USB-C Adapter",
            vendorId = "0x18d1",
            productId = "0x5034",
            details = "device=/dev/bus/usb/001/002"
        )
        assertEquals("USB-C Adapter", MainActivity.buildEventTitle(usbDetach))
        assertEquals(
            "VID:PID 0x18d1:0x5034 • device=/dev/bus/usb/001/002",
            MainActivity.buildEventSubtitle(usbDetach)
        )

        val audioRemoved = MonitorEvent(
            timestampMs = 3_000L,
            type = EventType.AUDIO_DEVICE_REMOVED,
            deviceName = "Pixel USB-C",
            audioDeviceType = "TYPE_USB_HEADSET",
            details = "id=8, dir=OUT/IN"
        )
        assertEquals("Pixel USB-C (TYPE_USB_HEADSET)", MainActivity.buildEventTitle(audioRemoved))
        assertEquals("id=8, dir=OUT/IN", MainActivity.buildEventSubtitle(audioRemoved))

        val marker = MonitorEvent(
            timestampMs = 4_000L,
            type = EventType.USER_MARKER,
            details = "Glitch Just Happened"
        )
        assertEquals("Glitch Just Happened", MainActivity.buildEventTitle(marker))
        assertNull(MainActivity.buildEventSubtitle(marker))

        val noisy = MonitorEvent(
            timestampMs = 5_000L,
            type = EventType.BECOMING_NOISY,
            details = "Audio becoming noisy broadcast received"
        )
        assertEquals("Audio becoming noisy broadcast received", MainActivity.buildEventTitle(noisy))
        assertNull(MainActivity.buildEventSubtitle(noisy))
    }
}
