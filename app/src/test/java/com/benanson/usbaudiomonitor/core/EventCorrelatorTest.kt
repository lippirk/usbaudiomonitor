package com.benanson.usbaudiomonitor.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EventCorrelatorTest {

    private fun keyEvent(
        timestampMs: Long,
        keyCode: Int = KeyCodes.KEYCODE_HEADSETHOOK,
        keyAction: KeyAction? = KeyAction.UP,
        pressDurationMs: Long? = 20L,
        downTimeMs: Long? = null,
        isExternal: Boolean? = true,
        blocked: Boolean = false,
        deviceName: String? = "USB-C to 3.5mm Adapter"
    ): MonitorEvent = MonitorEvent(
        timestampMs = timestampMs,
        type = EventType.KEY_EVENT,
        deviceName = deviceName,
        vendorId = "0x18d1",
        productId = "0x5034",
        keyCode = keyCode,
        keyCodeName = KeyCodes.nameOf(keyCode),
        keyAction = keyAction,
        downTimeMs = downTimeMs,
        pressDurationMs = pressDurationMs,
        isExternal = isExternal,
        blocked = blocked
    )

    private fun assertConfidenceInBounds(report: DiagnosisReport) {
        assertTrue(
            "Expected confidence in 0.0..1.0, was ${report.confidence}",
            report.confidence in 0.0..1.0
        )
    }

    @Test
    fun diagnose_emptyAndNormalSessions_returnNoFaults() {
        val emptyReport = EventCorrelator.diagnose(emptyList())
        assertEquals(FaultClass.NO_FAULTS, emptyReport.faultClass)
        assertEquals(0, emptyReport.totalEvents)
        assertEquals(0, emptyReport.usbDisconnectCount)
        assertEquals(0, emptyReport.phantomKeyCount)
        assertTrue(emptyReport.suspiciousDevices.isEmpty())
        assertTrue(emptyReport.recommendations.isNotEmpty())
        assertConfidenceInBounds(emptyReport)

        val healthyEvents = listOf(
            MonitorEvent(100L, EventType.USB_ATTACHED, deviceName = "USB DAC"),
            MonitorEvent(200L, EventType.AUDIO_DEVICE_ADDED, deviceName = "USB DAC"),
            MonitorEvent(300L, EventType.PLAYBACK_STARTED),
            // Built-in buttons and external volume keys must not trigger phantom headset faults
            keyEvent(400L, keyCode = KeyCodes.KEYCODE_HEADSETHOOK, isExternal = false, deviceName = "gpio-keys"),
            keyEvent(500L, keyCode = KeyCodes.KEYCODE_VOLUME_UP, isExternal = true, deviceName = "USB DAC"),
            MonitorEvent(600L, EventType.KEY_EVENT, keyCode = null, isExternal = true, deviceName = "USB DAC")
        )

        val healthyReport = EventCorrelator.diagnose(healthyEvents)
        assertEquals(FaultClass.NO_FAULTS, healthyReport.faultClass)
        assertEquals(6, healthyReport.totalEvents)
        assertEquals(0, healthyReport.phantomKeyCount)
        assertEquals(0, healthyReport.usbDisconnectCount)
        assertEquals(0, healthyReport.unexplainedNoisyCount)
        assertEquals(0, healthyReport.unexplainedStopCount)
        assertTrue(healthyReport.suspiciousDevices.isEmpty())
        assertConfidenceInBounds(healthyReport)
    }

    @Test
    fun diagnose_trrsPhantomButtons_detectsClusterShortPressAndCorrelatedStop() {
        val events = listOf(
            keyEvent(1_000L, keyCode = KeyCodes.KEYCODE_HEADSETHOOK, keyAction = KeyAction.DOWN, pressDurationMs = null, downTimeMs = 1_000L),
            keyEvent(1_018L, keyCode = KeyCodes.KEYCODE_HEADSETHOOK, keyAction = KeyAction.UP, pressDurationMs = 18L, downTimeMs = 1_000L),
            keyEvent(1_085L, keyCode = KeyCodes.KEYCODE_MEDIA_NEXT, keyAction = KeyAction.DOWN, pressDurationMs = null, downTimeMs = 1_085L),
            keyEvent(1_103L, keyCode = KeyCodes.KEYCODE_MEDIA_NEXT, keyAction = KeyAction.UP, pressDurationMs = 18L, downTimeMs = 1_085L, blocked = true),
            MonitorEvent(1_250L, EventType.PLAYBACK_STOPPED)
        )

        val report = EventCorrelator.diagnose(events)

        assertEquals(FaultClass.TRRS_PHANTOM_BUTTONS, report.faultClass)
        assertEquals(0, report.usbDisconnectCount)
        assertEquals(2, report.phantomKeyCount)
        assertEquals(1, report.blockedKeyCount)
        assertEquals(2, report.shortBouncePressCount)
        assertEquals(1, report.bounceClusterCount)
        assertEquals(1, report.keyCorrelatedStopCount)
        assertEquals(0, report.unexplainedStopCount)
        assertEquals(listOf("USB-C to 3.5mm Adapter"), report.suspiciousDevices)

        val cluster = report.bounceClusters.single()
        assertEquals(1_000L, cluster.startTimestampMs)
        assertEquals(1_085L, cluster.endTimestampMs)
        assertEquals(2, cluster.eventCount)
        assertEquals(listOf(KeyCodes.KEYCODE_HEADSETHOOK, KeyCodes.KEYCODE_MEDIA_NEXT), cluster.keyCodes)
        assertEquals("USB-C to 3.5mm Adapter", cluster.deviceName)
        assertConfidenceInBounds(report)
        assertTrue(report.recommendations.any { it.contains("Block USB Headset Buttons") })
    }

    @Test
    fun diagnose_usbPortDropout_correlatesNoisyAndStopWithoutPhantomKeys() {
        val events = listOf(
            MonitorEvent(1_000L, EventType.USB_DETACHED, deviceName = "USB-C DAC", vendorId = "0x18d1", productId = "0x5034"),
            MonitorEvent(1_020L, EventType.AUDIO_DEVICE_REMOVED, deviceName = "USB-C DAC", audioDeviceType = "TYPE_USB_HEADSET"),
            MonitorEvent(1_120L, EventType.BECOMING_NOISY),
            MonitorEvent(1_180L, EventType.PLAYBACK_STOPPED),
            MonitorEvent(1_900L, EventType.USB_ATTACHED, deviceName = "USB-C DAC")
        )

        val report = EventCorrelator.diagnose(events)

        assertEquals(FaultClass.USB_PORT_DROPOUT, report.faultClass)
        assertEquals(2, report.usbDisconnectCount)
        assertEquals(1, report.usbCorrelatedNoisyCount)
        assertEquals(1, report.usbCorrelatedStopCount)
        assertEquals(0, report.unexplainedNoisyCount)
        assertEquals(0, report.unexplainedStopCount)
        assertEquals(0, report.phantomKeyCount)
        assertEquals(listOf("USB-C DAC"), report.suspiciousDevices)
        assertConfidenceInBounds(report)
    }

    @Test
    fun diagnose_unexplainedPlaybackDrop_withAccessibilityDisabled_recommendsEnablingMonitor() {
        val events = listOf(
            MonitorEvent(1_000L, EventType.USER_MARKER, details = "music paused in pocket"),
            MonitorEvent(1_050L, EventType.PLAYBACK_STOPPED),
            MonitorEvent(2_000L, EventType.BECOMING_NOISY)
        )

        val reportDisabled = EventCorrelator.diagnose(events, accessibilityEnabled = false)
        assertEquals(FaultClass.UNEXPLAINED_PLAYBACK_DROP, reportDisabled.faultClass)
        assertEquals(1, reportDisabled.unexplainedStopCount)
        assertEquals(1, reportDisabled.unexplainedNoisyCount)
        assertConfidenceInBounds(reportDisabled)
        assertTrue(
            "Expected accessibility enablement recommendation, got: ${reportDisabled.recommendations}",
            reportDisabled.recommendations.any {
                it.contains("Accessibility", ignoreCase = true) && it.contains("key monitor", ignoreCase = true)
            }
        )

        val reportEnabled = EventCorrelator.diagnose(events, accessibilityEnabled = true)
        assertEquals(FaultClass.UNEXPLAINED_PLAYBACK_DROP, reportEnabled.faultClass)
        assertTrue(reportEnabled.confidence > reportDisabled.confidence)
        assertConfidenceInBounds(reportEnabled)

        val reportDefault = EventCorrelator.diagnose(events)
        assertEquals(reportEnabled, reportDefault)
        assertTrue(reportDefault.confidence > reportDisabled.confidence)
        assertTrue(
            "Default accessibilityEnabled=true should not recommend enabling Accessibility key monitor, got: ${reportDefault.recommendations}",
            reportDefault.recommendations.none {
                it.contains("Enable the Accessibility key monitor", ignoreCase = true)
            }
        )
    }

    @Test
    fun diagnose_mixedHardwareFault_respectsExact25PercentThreshold() {
        // 1 USB disconnect + 3 phantom keys => 25% / 75% -> MIXED_HARDWARE_FAULT
        val exactMixed = listOf(
            MonitorEvent(1_000L, EventType.USB_DETACHED, deviceName = "USB Dongle"),
            keyEvent(2_000L, pressDurationMs = 20L, deviceName = "TRRS Adapter"),
            keyEvent(3_000L, pressDurationMs = 25L, deviceName = "TRRS Adapter"),
            keyEvent(4_000L, pressDurationMs = 30L, deviceName = "TRRS Adapter")
        )
        val mixedReport = EventCorrelator.diagnose(exactMixed)
        assertEquals(FaultClass.MIXED_HARDWARE_FAULT, mixedReport.faultClass)
        assertEquals(listOf("USB Dongle", "TRRS Adapter"), mixedReport.suspiciousDevices)
        assertConfidenceInBounds(mixedReport)

        // 1 USB disconnect + 4 phantom keys => 20% / 80% -> TRRS_PHANTOM_BUTTONS
        val keyDominant = exactMixed + keyEvent(5_000L, pressDurationMs = 35L, deviceName = "TRRS Adapter")
        val keyDominantReport = EventCorrelator.diagnose(keyDominant)
        assertEquals(FaultClass.TRRS_PHANTOM_BUTTONS, keyDominantReport.faultClass)

        // 4 USB disconnects + 1 phantom key => 80% / 20% -> USB_PORT_DROPOUT
        val usbDominant = listOf(
            MonitorEvent(1_000L, EventType.USB_DETACHED, deviceName = "USB Dongle"),
            MonitorEvent(2_000L, EventType.AUDIO_DEVICE_REMOVED, deviceName = "USB Dongle"),
            MonitorEvent(3_000L, EventType.USB_DETACHED, deviceName = "USB Dongle"),
            MonitorEvent(4_000L, EventType.AUDIO_DEVICE_REMOVED, deviceName = "USB Dongle"),
            keyEvent(5_000L, pressDurationMs = 30L, deviceName = "USB Dongle")
        )
        val usbDominantReport = EventCorrelator.diagnose(usbDominant)
        assertEquals(FaultClass.USB_PORT_DROPOUT, usbDominantReport.faultClass)
    }

    @Test
    fun diagnose_usbCorrelationWindow_isInclusiveAt800msAndChecksBeforeAndAfter() {
        val events = listOf(
            MonitorEvent(1_000L, EventType.USB_DETACHED, deviceName = "USB DAC"),
            // Exactly 800ms before USB_DETACHED -> correlated
            MonitorEvent(200L, EventType.BECOMING_NOISY),
            // Exactly 800ms after USB_DETACHED -> correlated
            MonitorEvent(1_800L, EventType.PLAYBACK_STOPPED),
            // 801ms before USB_DETACHED -> unexplained
            MonitorEvent(199L, EventType.PLAYBACK_STOPPED),
            // 801ms after USB_DETACHED -> unexplained
            MonitorEvent(1_801L, EventType.BECOMING_NOISY)
        )

        val report = EventCorrelator.diagnose(events)
        assertEquals(1, report.usbCorrelatedNoisyCount)
        assertEquals(1, report.unexplainedNoisyCount)
        assertEquals(1, report.usbCorrelatedStopCount)
        assertEquals(1, report.unexplainedStopCount)
    }

    @Test
    fun diagnose_keyCorrelationWindow_isInclusiveAt600msAndRequiresStopNotBeforeKey() {
        val events = listOf(
            keyEvent(1_000L, keyAction = KeyAction.UP, pressDurationMs = 30L),
            // 1ms before key -> NOT correlated
            MonitorEvent(999L, EventType.PLAYBACK_STOPPED),
            // Same timestamp (0ms) -> correlated
            MonitorEvent(1_000L, EventType.PLAYBACK_STOPPED),
            // Exactly 600ms after key -> correlated
            MonitorEvent(1_600L, EventType.PLAYBACK_STOPPED),
            // 601ms after key -> NOT correlated
            MonitorEvent(1_601L, EventType.PLAYBACK_STOPPED)
        )

        val report = EventCorrelator.diagnose(events)
        assertEquals(2, report.keyCorrelatedStopCount)
        assertEquals(2, report.unexplainedStopCount)
    }

    @Test
    fun diagnose_bounceClusterWindowAndShortPressThreshold_areInclusiveAt250msAnd45ms() {
        val events = listOf(
            // Cluster 1: 1000 -> 1250 (diff = 250ms inclusive), then 1501 (diff = 251ms -> new cluster)
            keyEvent(1_000L, pressDurationMs = 45L),
            keyEvent(1_250L, pressDurationMs = 46L),
            // Standalone at 1501 (not clustered with 1250 or 2000)
            keyEvent(1_501L, pressDurationMs = null),
            // Cluster 2: 2000 -> 2100 -> 2350
            keyEvent(2_000L, pressDurationMs = 10L),
            keyEvent(2_100L, pressDurationMs = 45L),
            keyEvent(2_350L, pressDurationMs = 80L)
        )

        val report = EventCorrelator.diagnose(events)
        assertEquals(6, report.phantomKeyCount)
        assertEquals(3, report.shortBouncePressCount) // 45L, 10L, 45L (46L and null excluded)
        assertEquals(2, report.bounceClusterCount)
        assertEquals(1_000L, report.bounceClusters[0].startTimestampMs)
        assertEquals(1_250L, report.bounceClusters[0].endTimestampMs)
        assertEquals(2, report.bounceClusters[0].eventCount)
        assertEquals(2_000L, report.bounceClusters[1].startTimestampMs)
        assertEquals(2_350L, report.bounceClusters[1].endTimestampMs)
        assertEquals(3, report.bounceClusters[1].eventCount)
    }

    @Test
    fun diagnose_unsortedInputEvents_areStablySortedByTimestampAndOriginalIndex() {
        val unsorted = listOf(
            MonitorEvent(1_200L, EventType.PLAYBACK_STOPPED),
            keyEvent(1_050L, keyAction = KeyAction.UP, pressDurationMs = 15L, downTimeMs = 1_035L, blocked = true),
            keyEvent(1_035L, keyAction = KeyAction.DOWN, pressDurationMs = null, downTimeMs = 1_035L, blocked = false),
            // Same timestamp pair in DOWN-then-UP input order: stable sort keeps DOWN before UP
            keyEvent(2_000L, keyCode = KeyCodes.KEYCODE_MEDIA_PLAY_PAUSE, keyAction = KeyAction.DOWN, pressDurationMs = null),
            keyEvent(2_000L, keyCode = KeyCodes.KEYCODE_MEDIA_PLAY_PAUSE, keyAction = KeyAction.UP, pressDurationMs = 12L)
        )

        val report = EventCorrelator.diagnose(unsorted)
        assertEquals(2, report.phantomKeyCount)
        assertEquals(1, report.blockedKeyCount)
        assertEquals(2, report.shortBouncePressCount)
        assertEquals(1, report.keyCorrelatedStopCount)
    }

    @Test
    fun diagnose_downUpPairingRules_handleMatchingDownTimeNullFallbackAndStandaloneEvents() {
        val events = listOf(
            // 1. Paired via matching non-null downTimeMs even though >1000ms apart (long press)
            keyEvent(1_000L, keyCode = KeyCodes.KEYCODE_HEADSETHOOK, keyAction = KeyAction.DOWN, pressDurationMs = null, downTimeMs = 900L, deviceName = "Adapter A"),
            keyEvent(2_500L, keyCode = KeyCodes.KEYCODE_HEADSETHOOK, keyAction = KeyAction.UP, pressDurationMs = 1_500L, downTimeMs = 900L, blocked = true, deviceName = "Adapter A"),

            // 2. Non-matching non-null downTimeMs must NOT pair -> 2 logical presses
            keyEvent(4_000L, keyCode = KeyCodes.KEYCODE_MEDIA_NEXT, keyAction = KeyAction.DOWN, pressDurationMs = null, downTimeMs = 4_000L),
            keyEvent(4_050L, keyCode = KeyCodes.KEYCODE_MEDIA_NEXT, keyAction = KeyAction.UP, pressDurationMs = 20L, downTimeMs = 4_030L),

            // 3. Fallback pairing with null downTimeMs at exact 1000ms boundary
            keyEvent(6_000L, keyCode = KeyCodes.KEYCODE_MEDIA_PREVIOUS, keyAction = KeyAction.DOWN, pressDurationMs = null, downTimeMs = null),
            keyEvent(7_000L, keyCode = KeyCodes.KEYCODE_MEDIA_PREVIOUS, keyAction = KeyAction.UP, pressDurationMs = 30L, downTimeMs = null),

            // 4. Null downTimeMs at 1001ms must NOT pair -> 2 logical presses
            keyEvent(9_000L, keyCode = KeyCodes.KEYCODE_MEDIA_STOP, keyAction = KeyAction.DOWN, pressDurationMs = null, downTimeMs = null),
            keyEvent(10_001L, keyCode = KeyCodes.KEYCODE_MEDIA_STOP, keyAction = KeyAction.UP, pressDurationMs = 30L, downTimeMs = null),

            // 5. Intervening press of same key leaves first DOWN standalone; second DOWN pairs with UP -> 2 logical presses
            keyEvent(12_000L, keyCode = KeyCodes.KEYCODE_HEADSETHOOK, keyAction = KeyAction.DOWN, pressDurationMs = null, downTimeMs = null),
            keyEvent(12_100L, keyCode = KeyCodes.KEYCODE_HEADSETHOOK, keyAction = KeyAction.DOWN, pressDurationMs = null, downTimeMs = null),
            keyEvent(12_120L, keyCode = KeyCodes.KEYCODE_HEADSETHOOK, keyAction = KeyAction.UP, pressDurationMs = 20L, downTimeMs = null),

            // 6. Standalone UP with no prior DOWN -> 1 logical press
            keyEvent(14_000L, keyCode = KeyCodes.KEYCODE_VOICE_ASSIST, keyAction = KeyAction.UP, pressDurationMs = 15L, downTimeMs = null),

            // 7. Intervening different keyCode still allows pairing of earlier keyCode -> 2 logical presses total
            keyEvent(16_000L, keyCode = KeyCodes.KEYCODE_MEDIA_PLAY, keyAction = KeyAction.DOWN, pressDurationMs = null, downTimeMs = null),
            keyEvent(16_020L, keyCode = KeyCodes.KEYCODE_MEDIA_PAUSE, keyAction = KeyAction.UP, pressDurationMs = 10L, downTimeMs = null),
            keyEvent(16_040L, keyCode = KeyCodes.KEYCODE_MEDIA_PLAY, keyAction = KeyAction.UP, pressDurationMs = 40L, downTimeMs = null)
        )

        val report = EventCorrelator.diagnose(events)
        // Expected logical presses: 1 + 2 + 1 + 2 + 2 + 1 + 2 = 11
        assertEquals(11, report.phantomKeyCount)
        assertEquals(1, report.blockedKeyCount)
        // Short presses (<= 45ms): 20L (#2 UP), 30L (#3), 30L (#4 UP), 20L (#5), 15L (#6), 10L (#7 pause), 40L (#7 play) = 7
        assertEquals(7, report.shortBouncePressCount)
    }

    @Test
    fun diagnose_isExternalNullIncludedAndDualCorrelatedStopNotMarkedUnexplained() {
        val events = listOf(
            MonitorEvent(1_000L, EventType.USB_DETACHED, deviceName = "  "),
            MonitorEvent(1_050L, EventType.USB_DETACHED, deviceName = "USB-C Audio"),
            keyEvent(1_100L, isExternal = null, pressDurationMs = 20L, deviceName = "USB-C Audio"),
            MonitorEvent(1_200L, EventType.PLAYBACK_STOPPED)
        )

        val report = EventCorrelator.diagnose(events)
        assertEquals(FaultClass.MIXED_HARDWARE_FAULT, report.faultClass)
        assertEquals(2, report.usbDisconnectCount)
        assertEquals(1, report.phantomKeyCount)
        assertEquals(1, report.usbCorrelatedStopCount)
        assertEquals(1, report.keyCorrelatedStopCount)
        assertEquals(0, report.unexplainedStopCount)
        assertEquals(listOf("USB-C Audio"), report.suspiciousDevices)
    }

    @Test
    fun diagnose_confidenceIncreasesWithCorroboratingEvidenceAndStaysWithinBounds() {
        val weakKey = EventCorrelator.diagnose(
            listOf(keyEvent(1_000L, pressDurationMs = 120L))
        )
        val strongKey = EventCorrelator.diagnose(
            listOf(
                keyEvent(1_000L, pressDurationMs = 15L),
                keyEvent(1_050L, pressDurationMs = 15L),
                keyEvent(1_100L, pressDurationMs = 15L),
                MonitorEvent(1_200L, EventType.PLAYBACK_STOPPED)
            )
        )
        assertTrue(strongKey.confidence > weakKey.confidence)
        assertConfidenceInBounds(weakKey)
        assertConfidenceInBounds(strongKey)

        val weakUsb = EventCorrelator.diagnose(
            listOf(MonitorEvent(1_000L, EventType.USB_DETACHED, deviceName = "USB"))
        )
        val strongUsb = EventCorrelator.diagnose(
            listOf(
                MonitorEvent(1_000L, EventType.USB_DETACHED, deviceName = "USB"),
                MonitorEvent(1_020L, EventType.AUDIO_DEVICE_REMOVED, deviceName = "USB"),
                MonitorEvent(1_100L, EventType.BECOMING_NOISY),
                MonitorEvent(1_150L, EventType.PLAYBACK_STOPPED)
            )
        )
        assertTrue(strongUsb.confidence > weakUsb.confidence)
        assertConfidenceInBounds(weakUsb)
        assertConfidenceInBounds(strongUsb)
    }
}
