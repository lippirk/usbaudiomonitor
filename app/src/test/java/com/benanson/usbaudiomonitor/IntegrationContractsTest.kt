package com.benanson.usbaudiomonitor

import com.benanson.usbaudiomonitor.core.EventCorrelator
import com.benanson.usbaudiomonitor.core.EventType
import com.benanson.usbaudiomonitor.core.FaultClass
import com.benanson.usbaudiomonitor.core.GuardConfig
import com.benanson.usbaudiomonitor.core.GuardPolicy
import com.benanson.usbaudiomonitor.core.JsonlCodec
import com.benanson.usbaudiomonitor.core.KeyAction
import com.benanson.usbaudiomonitor.core.KeyCodes
import com.benanson.usbaudiomonitor.core.KeyInputSnapshot
import com.benanson.usbaudiomonitor.core.MonitorEvent
import com.benanson.usbaudiomonitor.data.EventLogStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.ZoneOffset

class IntegrationContractsTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("usb-audio-monitor-contracts").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun c001_trrsPhantomMediaButtonBurstsDiagnosedAndAttributedToUsbInputDevice() {
        // Given: EventLogStore with rapid KEY_EVENT presses (85ms apart, 18ms duration)
        // from external "USB-C to 3.5mm Adapter" followed 150ms later by PLAYBACK_STOPPED,
        // with zero USB_DETACHED or AUDIO_DEVICE_REMOVED events.
        val logFile = File(tempDir, "c001-events.jsonl")
        val writerStore = EventLogStore(logFile)

        val adapterName = "USB-C to 3.5mm Adapter"
        val baseTimeMs = 1_700_000_000_000L

        writerStore.append(
            MonitorEvent(
                timestampMs = baseTimeMs,
                type = EventType.KEY_EVENT,
                deviceName = adapterName,
                vendorId = "0x18d1",
                productId = "0x5034",
                keyCode = KeyCodes.KEYCODE_HEADSETHOOK,
                keyCodeName = KeyCodes.nameOf(KeyCodes.KEYCODE_HEADSETHOOK),
                keyAction = KeyAction.DOWN,
                downTimeMs = baseTimeMs,
                eventTimeMs = baseTimeMs,
                isExternal = true
            )
        )
        writerStore.append(
            MonitorEvent(
                timestampMs = baseTimeMs + 18L,
                type = EventType.KEY_EVENT,
                deviceName = adapterName,
                vendorId = "0x18d1",
                productId = "0x5034",
                keyCode = KeyCodes.KEYCODE_HEADSETHOOK,
                keyCodeName = KeyCodes.nameOf(KeyCodes.KEYCODE_HEADSETHOOK),
                keyAction = KeyAction.UP,
                downTimeMs = baseTimeMs,
                eventTimeMs = baseTimeMs + 18L,
                pressDurationMs = 18L,
                isExternal = true
            )
        )
        writerStore.append(
            MonitorEvent(
                timestampMs = baseTimeMs + 85L,
                type = EventType.KEY_EVENT,
                deviceName = adapterName,
                vendorId = "0x18d1",
                productId = "0x5034",
                keyCode = KeyCodes.KEYCODE_MEDIA_NEXT,
                keyCodeName = KeyCodes.nameOf(KeyCodes.KEYCODE_MEDIA_NEXT),
                keyAction = KeyAction.DOWN,
                downTimeMs = baseTimeMs + 85L,
                eventTimeMs = baseTimeMs + 85L,
                isExternal = true
            )
        )
        writerStore.append(
            MonitorEvent(
                timestampMs = baseTimeMs + 103L,
                type = EventType.KEY_EVENT,
                deviceName = adapterName,
                vendorId = "0x18d1",
                productId = "0x5034",
                keyCode = KeyCodes.KEYCODE_MEDIA_NEXT,
                keyCodeName = KeyCodes.nameOf(KeyCodes.KEYCODE_MEDIA_NEXT),
                keyAction = KeyAction.UP,
                downTimeMs = baseTimeMs + 85L,
                eventTimeMs = baseTimeMs + 103L,
                pressDurationMs = 18L,
                isExternal = true
            )
        )
        writerStore.append(
            MonitorEvent(
                timestampMs = baseTimeMs + 253L,
                type = EventType.PLAYBACK_STOPPED
            )
        )

        // When: Reloaded from disk via a new EventLogStore instance and diagnosed.
        val readerStore = EventLogStore(logFile)
        val reloaded = readerStore.getAllEvents()
        val report = EventCorrelator.diagnose(reloaded)

        // Then:
        assertEquals(FaultClass.TRRS_PHANTOM_BUTTONS, report.faultClass)
        assertEquals(0, report.usbDisconnectCount)
        assertTrue(
            "Expected phantomKeyCount >= 2, was ${report.phantomKeyCount}",
            report.phantomKeyCount >= 2
        )
        assertTrue(
            "Expected bounceClusterCount >= 1, was ${report.bounceClusterCount}",
            report.bounceClusterCount >= 1
        )
        assertTrue(
            "Expected shortBouncePressCount >= 1, was ${report.shortBouncePressCount}",
            report.shortBouncePressCount >= 1
        )
        assertTrue(
            "Expected keyCorrelatedStopCount >= 1, was ${report.keyCorrelatedStopCount}",
            report.keyCorrelatedStopCount >= 1
        )
        assertTrue(
            "Expected '$adapterName' in suspiciousDevices: ${report.suspiciousDevices}",
            adapterName in report.suspiciousDevices
        )
    }

    @Test
    fun c002_usbDetachAndBecomingNoisyDiagnosedAsUsbPortDropout() {
        // Given: Session log persisted via EventLogStore containing USB_DETACHED,
        // AUDIO_DEVICE_REMOVED, BECOMING_NOISY (+120ms), PLAYBACK_STOPPED (+180ms),
        // and USB_ATTACHED (+900ms).
        val logFile = File(tempDir, "c002-events.jsonl")
        val writerStore = EventLogStore(logFile)
        val baseTimeMs = 1_700_000_100_000L

        writerStore.append(
            MonitorEvent(
                timestampMs = baseTimeMs,
                type = EventType.USB_DETACHED,
                deviceName = "USB-C to 3.5mm Adapter",
                vendorId = "0x18d1",
                productId = "0x5034"
            )
        )
        writerStore.append(
            MonitorEvent(
                timestampMs = baseTimeMs + 10L,
                type = EventType.AUDIO_DEVICE_REMOVED,
                deviceName = "USB-C to 3.5mm Adapter",
                audioDeviceType = "TYPE_USB_HEADSET"
            )
        )
        writerStore.append(
            MonitorEvent(
                timestampMs = baseTimeMs + 120L,
                type = EventType.BECOMING_NOISY
            )
        )
        writerStore.append(
            MonitorEvent(
                timestampMs = baseTimeMs + 180L,
                type = EventType.PLAYBACK_STOPPED
            )
        )
        writerStore.append(
            MonitorEvent(
                timestampMs = baseTimeMs + 900L,
                type = EventType.USB_ATTACHED,
                deviceName = "USB-C to 3.5mm Adapter",
                vendorId = "0x18d1",
                productId = "0x5034"
            )
        )

        // When: Reloaded and diagnosed via EventCorrelator.diagnose.
        val readerStore = EventLogStore(logFile)
        val report = EventCorrelator.diagnose(readerStore.getAllEvents())

        // Then:
        assertEquals(FaultClass.USB_PORT_DROPOUT, report.faultClass)
        assertTrue(
            "Expected usbDisconnectCount >= 1, was ${report.usbDisconnectCount}",
            report.usbDisconnectCount >= 1
        )
        assertEquals(1, report.usbCorrelatedNoisyCount)
        assertEquals(1, report.usbCorrelatedStopCount)
        assertEquals(0, report.phantomKeyCount)
    }

    @Test
    fun c003_guardPolicyBlocksOnlyExternalUsbHeadsetMediaKeysWhenEnabled() {
        // Given:
        val enabledConfig = GuardConfig(
            blockUsbHeadsetKeys = true,
            allowBuiltInButtons = true,
            blockVolumeKeys = false
        )
        val disabledConfig = enabledConfig.copy(blockUsbHeadsetKeys = false)

        // When:
        val decisionA = GuardPolicy.evaluate(
            KeyInputSnapshot(
                keyCode = KeyCodes.KEYCODE_HEADSETHOOK,
                action = KeyAction.DOWN,
                deviceName = "USB-C to 3.5mm Adapter",
                vendorId = "0x18d1",
                productId = "0x5034",
                isExternal = true
            ),
            enabledConfig
        )
        val decisionB = GuardPolicy.evaluate(
            KeyInputSnapshot(
                keyCode = KeyCodes.KEYCODE_MEDIA_NEXT,
                action = KeyAction.UP,
                pressDurationMs = 18L,
                deviceName = "USB-C to 3.5mm Adapter",
                vendorId = "0x18d1",
                productId = "0x5034",
                isExternal = true
            ),
            enabledConfig
        )
        val decisionC = GuardPolicy.evaluate(
            KeyInputSnapshot(
                keyCode = KeyCodes.KEYCODE_VOLUME_UP,
                action = KeyAction.DOWN,
                deviceName = "gpio-keys",
                isExternal = false
            ),
            enabledConfig
        )
        val decisionD = GuardPolicy.evaluate(
            KeyInputSnapshot(
                keyCode = KeyCodes.KEYCODE_VOLUME_UP,
                action = KeyAction.DOWN,
                deviceName = "USB-C to 3.5mm Adapter",
                vendorId = "0x18d1",
                productId = "0x5034",
                isExternal = true
            ),
            enabledConfig
        )
        val decisionE = GuardPolicy.evaluate(
            KeyInputSnapshot(
                keyCode = KeyCodes.KEYCODE_HEADSETHOOK,
                action = KeyAction.DOWN,
                deviceName = "USB-C to 3.5mm Adapter",
                vendorId = "0x18d1",
                productId = "0x5034",
                isExternal = true
            ),
            disabledConfig
        )

        // Then:
        assertTrue(decisionA.block)
        assertTrue(decisionA.reason.isNotBlank())

        assertTrue(decisionB.block)
        assertTrue(decisionB.reason.isNotBlank())

        assertFalse(decisionC.block)
        assertTrue(decisionC.reason.isNotBlank())

        assertFalse(decisionD.block)
        assertTrue(decisionD.reason.isNotBlank())

        assertFalse(decisionE.block)
        assertTrue(decisionE.reason.isNotBlank())
    }

    @Test
    fun c004_unexplainedPlaybackDropsRecommendEnablingAccessibilityMonitor() {
        // Given: Session log with PLAYBACK_STOPPED and USER_MARKER, zero USB disconnect
        // or KEY_EVENT entries, and accessibilityEnabled = false.
        val baseTimeMs = 1_700_000_200_000L
        val events = listOf(
            MonitorEvent(
                timestampMs = baseTimeMs,
                type = EventType.PLAYBACK_STOPPED
            ),
            MonitorEvent(
                timestampMs = baseTimeMs + 500L,
                type = EventType.USER_MARKER,
                details = "music paused in pocket"
            )
        )

        // When:
        val report = EventCorrelator.diagnose(
            events = events,
            accessibilityEnabled = false
        )

        // Then:
        assertEquals(FaultClass.UNEXPLAINED_PLAYBACK_DROP, report.faultClass)
        assertEquals(0, report.usbDisconnectCount)
        assertEquals(0, report.phantomKeyCount)
        assertTrue(
            "Expected Accessibility recommendation in ${report.recommendations}",
            report.recommendations.any { it.contains("Accessibility", ignoreCase = true) }
        )
    }

    @Test
    fun c005_jsonlPersistenceRoundTripEscapingAndHumanReadableReport() {
        // Given: EventLogStore storing events with quotes, backslashes, newlines,
        // USB VID/PID metadata, and blocked + unblocked key events.
        val logFile = File(tempDir, "c005-events.jsonl")
        val writerStore = EventLogStore(logFile)
        val baseTimeMs = 1_700_000_300_000L

        val originalEvents = listOf(
            MonitorEvent(
                timestampMs = baseTimeMs,
                type = EventType.USB_ATTACHED,
                deviceName = "Adapter \"Pro\" \\ Rev2",
                vendorId = "0x18d1",
                productId = "0x5034",
                details = "Line1\nLine2 with \"quotes\" and \\backslash\\"
            ),
            MonitorEvent(
                timestampMs = baseTimeMs + 100L,
                type = EventType.KEY_EVENT,
                deviceName = "Adapter \"Pro\" \\ Rev2",
                vendorId = "0x18d1",
                productId = "0x5034",
                keyCode = KeyCodes.KEYCODE_HEADSETHOOK,
                keyCodeName = KeyCodes.nameOf(KeyCodes.KEYCODE_HEADSETHOOK),
                keyAction = KeyAction.UP,
                scanCode = 226,
                downTimeMs = baseTimeMs + 82L,
                eventTimeMs = baseTimeMs + 100L,
                pressDurationMs = 18L,
                repeatCount = 0,
                isExternal = true,
                blocked = true,
                blockReason = "usb_headset_key_blocked"
            ),
            MonitorEvent(
                timestampMs = baseTimeMs + 250L,
                type = EventType.KEY_EVENT,
                deviceName = "gpio-keys",
                keyCode = KeyCodes.KEYCODE_VOLUME_UP,
                keyCodeName = KeyCodes.nameOf(KeyCodes.KEYCODE_VOLUME_UP),
                keyAction = KeyAction.DOWN,
                scanCode = 115,
                downTimeMs = baseTimeMs + 250L,
                eventTimeMs = baseTimeMs + 250L,
                repeatCount = 0,
                isExternal = false,
                blocked = false,
                blockReason = "built_in_device"
            ),
            MonitorEvent(
                timestampMs = baseTimeMs + 400L,
                type = EventType.USER_MARKER,
                details = "Pocket glitch\nchecked \"cable\" \\ port"
            )
        )

        originalEvents.forEach { writerStore.append(it) }

        // When: Reloaded from a second EventLogStore instance pointing to the same file
        // and exported via JsonlCodec.formatHumanReport.
        val readerStore = EventLogStore(logFile)
        val reloadedEvents = readerStore.getAllEvents()
        val diagnosis = EventCorrelator.diagnose(reloadedEvents)
        val humanReport = JsonlCodec.formatHumanReport(
            report = diagnosis,
            events = reloadedEvents,
            zoneId = ZoneOffset.UTC
        )

        // Then:
        assertEquals(originalEvents, reloadedEvents)
        assertTrue(humanReport.contains("Fault Class: ${diagnosis.faultClass.name}"))
        assertTrue(humanReport.contains("Total Events: ${originalEvents.size}"))
        assertTrue(humanReport.contains("Phantom Key Events: ${diagnosis.phantomKeyCount}"))
        assertTrue(humanReport.contains("Blocked Key Events: ${diagnosis.blockedKeyCount}"))
        assertTrue(humanReport.contains("[USB_ATTACHED]"))
        assertTrue(humanReport.contains("[KEY_EVENT]"))
        assertTrue(humanReport.contains("[USER_MARKER]"))
        assertTrue(humanReport.contains("[BLOCKED]"))
        assertTrue(humanReport.contains("0x18d1:0x5034"))
        for (event in reloadedEvents) {
            val expectedTimestamp = JsonlCodec.formatTimestamp(event.timestampMs, ZoneOffset.UTC)
            assertTrue(
                "Expected timestamp $expectedTimestamp in report",
                humanReport.contains(expectedTimestamp)
            )
        }
    }
}
