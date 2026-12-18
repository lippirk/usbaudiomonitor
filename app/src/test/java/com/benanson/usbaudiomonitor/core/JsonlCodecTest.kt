package com.benanson.usbaudiomonitor.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset

class JsonlCodecTest {

    @Test
    fun keyCodes_classifyAndNameAllExpectedCodes() {
        assertTrue(KeyCodes.isHeadsetOrMediaKey(KeyCodes.KEYCODE_HEADSETHOOK))
        assertTrue(KeyCodes.isHeadsetOrMediaKey(KeyCodes.KEYCODE_MEDIA_PLAY_PAUSE))
        assertTrue(KeyCodes.isHeadsetOrMediaKey(KeyCodes.KEYCODE_MEDIA_STOP))
        assertTrue(KeyCodes.isHeadsetOrMediaKey(KeyCodes.KEYCODE_MEDIA_NEXT))
        assertTrue(KeyCodes.isHeadsetOrMediaKey(KeyCodes.KEYCODE_MEDIA_PREVIOUS))
        assertTrue(KeyCodes.isHeadsetOrMediaKey(KeyCodes.KEYCODE_MEDIA_PLAY))
        assertTrue(KeyCodes.isHeadsetOrMediaKey(KeyCodes.KEYCODE_MEDIA_PAUSE))
        assertTrue(KeyCodes.isHeadsetOrMediaKey(KeyCodes.KEYCODE_VOICE_ASSIST))
        assertFalse(KeyCodes.isHeadsetOrMediaKey(KeyCodes.KEYCODE_VOLUME_UP))

        assertTrue(KeyCodes.isVolumeKey(KeyCodes.KEYCODE_VOLUME_UP))
        assertTrue(KeyCodes.isVolumeKey(KeyCodes.KEYCODE_VOLUME_DOWN))
        assertFalse(KeyCodes.isVolumeKey(KeyCodes.KEYCODE_HEADSETHOOK))

        assertTrue(KeyCodes.isMonitoredKey(KeyCodes.KEYCODE_VOLUME_UP))
        assertTrue(KeyCodes.isMonitoredKey(KeyCodes.KEYCODE_HEADSETHOOK))
        assertFalse(KeyCodes.isMonitoredKey(3))

        assertEquals("KEYCODE_VOLUME_UP", KeyCodes.nameOf(KeyCodes.KEYCODE_VOLUME_UP))
        assertEquals("KEYCODE_VOLUME_DOWN", KeyCodes.nameOf(KeyCodes.KEYCODE_VOLUME_DOWN))
        assertEquals("KEYCODE_HEADSETHOOK", KeyCodes.nameOf(KeyCodes.KEYCODE_HEADSETHOOK))
        assertEquals("KEYCODE_MEDIA_PLAY_PAUSE", KeyCodes.nameOf(KeyCodes.KEYCODE_MEDIA_PLAY_PAUSE))
        assertEquals("KEYCODE_MEDIA_STOP", KeyCodes.nameOf(KeyCodes.KEYCODE_MEDIA_STOP))
        assertEquals("KEYCODE_MEDIA_NEXT", KeyCodes.nameOf(KeyCodes.KEYCODE_MEDIA_NEXT))
        assertEquals("KEYCODE_MEDIA_PREVIOUS", KeyCodes.nameOf(KeyCodes.KEYCODE_MEDIA_PREVIOUS))
        assertEquals("KEYCODE_MEDIA_PLAY", KeyCodes.nameOf(KeyCodes.KEYCODE_MEDIA_PLAY))
        assertEquals("KEYCODE_MEDIA_PAUSE", KeyCodes.nameOf(KeyCodes.KEYCODE_MEDIA_PAUSE))
        assertEquals("KEYCODE_VOICE_ASSIST", KeyCodes.nameOf(KeyCodes.KEYCODE_VOICE_ASSIST))
        assertEquals("KEYCODE_999", KeyCodes.nameOf(999))
    }

    @Test
    fun escapeJsonString_escapesAllRfc8259ControlAndSpecialChars() {
        val raw = "a\"b\\c\bd\u000Ce\nf\rg\th\u0000i\u0007j\u001Fk l\u2192m"
        val escaped = JsonlCodec.escapeJsonString(raw)

        assertEquals(
            "a\\\"b\\\\c\\bd\\fe\\nf\\rg\\th\\u0000i\\u0007j\\u001fk l\u2192m",
            escaped
        )
        assertFalse(escaped.contains('\n'))
        assertFalse(escaped.contains('\r'))
    }

    @Test
    fun encodeAndDecodeEvent_roundTripsAllFieldsLosslessly() {
        val event = MonitorEvent(
            timestampMs = 1_734_476_177_123L,
            type = EventType.KEY_EVENT,
            deviceName = "USB-C \"Hi-Res\" \\ Adapter\nLine2",
            vendorId = "0x18d1",
            productId = "0x5034",
            audioDeviceType = "TYPE_USB_HEADSET",
            keyCode = KeyCodes.KEYCODE_HEADSETHOOK,
            keyCodeName = "KEYCODE_HEADSETHOOK",
            keyAction = KeyAction.UP,
            scanCode = 226,
            downTimeMs = 99_982L,
            eventTimeMs = 100_000L,
            pressDurationMs = 18L,
            repeatCount = 0,
            isExternal = true,
            blocked = true,
            blockReason = "Blocked external USB headset key\t(guard=ON)",
            details = "Bell:\u0007 slash:/ quote:\" backslash:\\"
        )

        val json = JsonlCodec.encodeEvent(event)
        assertFalse(json.contains('\n'))
        assertFalse(json.contains('\r'))

        val decoded = JsonlCodec.decodeEvent(json)
        assertEquals(event, decoded)
    }

    @Test
    fun encodeAndDecodeEvent_minimalFieldsOmitNullsAndRoundTrip() {
        val minimal = MonitorEvent(
            timestampMs = -1L,
            type = EventType.USER_MARKER
        )
        val json = JsonlCodec.encodeEvent(minimal)

        assertFalse(json.contains("\"deviceName\""))
        assertFalse(json.contains("\"details\""))
        assertTrue(json.contains("\"blocked\":false"))

        val decoded = JsonlCodec.decodeEvent(json)
        assertEquals(minimal, decoded)
        assertNull(decoded.deviceName)
        assertFalse(decoded.blocked)
    }

    @Test
    fun decodeEvent_supportsUnicodeEscapesWhitespaceExplicitNullsAndUnknownFields() {
        val json = """
          {
            "timestampMs" : 42000 ,
            "type" : "USB_DETACHED" ,
            "deviceName" : "DAC \u2192 3.5mm \/ \u0041\u0062\u0007",
            "vendorId" : null,
            "blocked" : null,
            "unknownObj" : { "nested" : [1, 2.5e-2, true, false, null] }
          }
        """.trimIndent()

        val decoded = JsonlCodec.decodeEvent(json)
        assertEquals(42_000L, decoded.timestampMs)
        assertEquals(EventType.USB_DETACHED, decoded.type)
        assertEquals("DAC \u2192 3.5mm / Ab\u0007", decoded.deviceName)
        assertNull(decoded.vendorId)
        assertFalse(decoded.blocked)
    }

    @Test
    fun decodeEvent_rejectsMalformedJsonAndInvalidFields() {
        val invalidInputs = listOf(
            "",
            "   \t  ",
            "[]",
            "\"string\"",
            "123",
            "true",
            "{}",
            """{"timestampMs":100}""",
            """{"type":"USER_MARKER"}""",
            """{"timestampMs":null,"type":"USER_MARKER"}""",
            """{"timestampMs":100,"type":null}""",
            """{"timestampMs":"100","type":"USER_MARKER"}""",
            """{"timestampMs":12.5,"type":"USER_MARKER"}""",
            """{"timestampMs":99999999999999999999,"type":"USER_MARKER"}""",
            """{"timestampMs":100,"type":"UNKNOWN_EVENT"}""",
            """{"timestampMs":100,"type":"KEY_EVENT","keyAction":"HOLD"}""",
            """{"timestampMs":100,"type":"KEY_EVENT","keyCode":"79"}""",
            """{"timestampMs":100,"type":"KEY_EVENT","keyCode":999999999999}""",
            """{"timestampMs":100,"type":"KEY_EVENT","blocked":"true"}""",
            """{"timestampMs":100,"type":"KEY_EVENT","isExternal":1}""",
            """{"timestampMs":100,"type":"KEY_EVENT","deviceName":123}""",
            """{"timestampMs":100,"type":"USER_MARKER",}""",
            """{"timestampMs":100 "type":"USER_MARKER"}""",
            """{"timestampMs":100,"type":"USER_MARKER"} trailing""",
            """{1:2}""",
            """{"timestampMs" 100,"type":"USER_MARKER"}""",
            """{"timestampMs":01,"type":"USER_MARKER"}""",
            """{"timestampMs":-,"type":"USER_MARKER"}""",
            """{"timestampMs":1.,"type":"USER_MARKER"}""",
            """{"timestampMs":1e,"type":"USER_MARKER"}""",
            """{"timestampMs":100,"type":"USER_MARKER","blocked":tru}""",
            """{"timestampMs":100,"type":"USER_MARKER","blocked":truefalse}""",
            "{\"timestampMs\":100,\"type\":\"USER_MARKER\",\"details\":\"raw\nnewline\"}",
            """{"timestampMs":100,"type":"USER_MARKER","details":"\x20"}""",
            """{"timestampMs":100,"type":"USER_MARKER","details":"\u12"}""",
            """{"timestampMs":100,"type":"USER_MARKER","details":"\u123G"}""",
            """{"timestampMs":100,"type":"USER_MARKER","details":"unterminated"""
        )

        for (bad in invalidInputs) {
            assertThrows("Expected failure for input: $bad", IllegalArgumentException::class.java) {
                JsonlCodec.decodeEvent(bad)
            }
        }

        val missingTypeEx = assertThrows(IllegalArgumentException::class.java) {
            JsonlCodec.decodeEvent("""{"timestampMs":100}""")
        }
        assertTrue(missingTypeEx.message?.contains("Missing required field 'type'") == true)

        val nullTypeEx = assertThrows(IllegalArgumentException::class.java) {
            JsonlCodec.decodeEvent("""{"timestampMs":100,"type":null}""")
        }
        assertTrue(nullTypeEx.message?.contains("Missing required field 'type'") == true)

        val wrongTypeEx = assertThrows(IllegalArgumentException::class.java) {
            JsonlCodec.decodeEvent("""{"timestampMs":100,"type":123}""")
        }
        assertTrue(wrongTypeEx.message?.contains("must be a JSON string") == true)
    }

    @Test
    fun encodeAllAndDecodeAll_handleEmptyBlankLinesAndOrdering() {
        assertEquals("", JsonlCodec.encodeAll(emptyList()))
        assertEquals(emptyList<MonitorEvent>(), JsonlCodec.decodeAll(""))
        assertEquals(emptyList<MonitorEvent>(), JsonlCodec.decodeAll(" \n \r\n \t "))

        val events = listOf(
            MonitorEvent(timestampMs = 1000L, type = EventType.SERVICE_STARTED),
            MonitorEvent(
                timestampMs = 2000L,
                type = EventType.USER_MARKER,
                details = "Line1\nLine2\t\"quoted\""
            ),
            MonitorEvent(timestampMs = 3000L, type = EventType.PLAYBACK_STOPPED)
        )

        val encoded = JsonlCodec.encodeAll(events)
        val withExtraBlankLines = "\n$encoded\r\n\r\n  \n"
        val decoded = JsonlCodec.decodeAll(withExtraBlankLines)

        assertEquals(events, decoded)
    }

    @Test
    fun formatTimestamp_formatsUtcAndCustomZone() {
        assertEquals("00:00:00.000", JsonlCodec.formatTimestamp(0L, ZoneOffset.UTC))
        assertEquals("01:02:03.456", JsonlCodec.formatTimestamp(3_723_456L, ZoneOffset.UTC))
        assertEquals(
            "03:02:03.456",
            JsonlCodec.formatTimestamp(3_723_456L, ZoneOffset.ofHours(2))
        )
    }

    @Test
    fun formatEventLine_includesExpectedDetailsAndBlockedTag() {
        val blockedKey = MonitorEvent(
            timestampMs = 3_723_456L,
            type = EventType.KEY_EVENT,
            deviceName = "USB-C Adapter\nMic",
            vendorId = "0x18d1",
            productId = "0x5034",
            keyCode = KeyCodes.KEYCODE_HEADSETHOOK,
            keyAction = KeyAction.UP,
            pressDurationMs = 18L,
            blocked = true,
            blockReason = "Phantom bounce",
            details = "Rapid burst\nseen"
        )
        val line = JsonlCodec.formatEventLine(blockedKey, ZoneOffset.UTC)

        assertFalse(line.contains('\n'))
        assertTrue(line.contains("01:02:03.456"))
        assertTrue(line.contains("[KEY_EVENT]"))
        assertTrue(line.contains("KEYCODE_HEADSETHOOK"))
        assertTrue(line.contains("UP"))
        assertTrue(line.contains("(18ms)"))
        assertTrue(line.contains("USB-C Adapter Mic"))
        assertTrue(line.contains("(0x18d1:0x5034)"))
        assertTrue(line.contains("[BLOCKED]"))
        assertTrue(line.contains("Phantom bounce"))

        val unblockedUsb = MonitorEvent(
            timestampMs = 4_000L,
            type = EventType.AUDIO_DEVICE_REMOVED,
            audioDeviceType = "TYPE_USB_HEADSET",
            blocked = false
        )
        val usbLine = JsonlCodec.formatEventLine(unblockedUsb, ZoneOffset.UTC)
        assertTrue(usbLine.contains("00:00:04.000"))
        assertTrue(usbLine.contains("[AUDIO_DEVICE_REMOVED]"))
        assertTrue(usbLine.contains("TYPE_USB_HEADSET"))
        assertFalse(usbLine.contains("[BLOCKED]"))
    }

    @Test
    fun formatEventLine_handlesPartialKeyAndUsbMetadataFields() {
        val keyCodeOnly = MonitorEvent(
            timestampMs = 1_000L,
            type = EventType.KEY_EVENT,
            keyCode = KeyCodes.KEYCODE_MEDIA_NEXT
        )
        val keyCodeOnlyLine = JsonlCodec.formatEventLine(keyCodeOnly, ZoneOffset.UTC)
        assertEquals("00:00:01.000 [KEY_EVENT] KEYCODE_MEDIA_NEXT", keyCodeOnlyLine)

        val keyCodeNameOnly = MonitorEvent(
            timestampMs = 1_100L,
            type = EventType.KEY_EVENT,
            keyCodeName = "CUSTOM_KEY"
        )
        assertEquals(
            "00:00:01.100 [KEY_EVENT] CUSTOM_KEY",
            JsonlCodec.formatEventLine(keyCodeNameOnly, ZoneOffset.UTC)
        )

        val actionOnly = MonitorEvent(
            timestampMs = 1_200L,
            type = EventType.KEY_EVENT,
            keyAction = KeyAction.DOWN
        )
        assertEquals(
            "00:00:01.200 [KEY_EVENT] DOWN",
            JsonlCodec.formatEventLine(actionOnly, ZoneOffset.UTC)
        )

        val durationOnly = MonitorEvent(
            timestampMs = 1_300L,
            type = EventType.KEY_EVENT,
            pressDurationMs = 24L
        )
        assertEquals(
            "00:00:01.300 [KEY_EVENT] (24ms)",
            JsonlCodec.formatEventLine(durationOnly, ZoneOffset.UTC)
        )

        val keyAndActionNoDuration = MonitorEvent(
            timestampMs = 1_400L,
            type = EventType.KEY_EVENT,
            keyCode = KeyCodes.KEYCODE_VOLUME_UP,
            keyAction = KeyAction.UP
        )
        assertEquals(
            "00:00:01.400 [KEY_EVENT] KEYCODE_VOLUME_UP UP",
            JsonlCodec.formatEventLine(keyAndActionNoDuration, ZoneOffset.UTC)
        )

        val vendorOnly = MonitorEvent(
            timestampMs = 2_000L,
            type = EventType.USB_ATTACHED,
            deviceName = "DAC",
            vendorId = "0x18d1"
        )
        assertEquals(
            "00:00:02.000 [USB_ATTACHED] DAC (0x18d1:?)",
            JsonlCodec.formatEventLine(vendorOnly, ZoneOffset.UTC)
        )

        val productOnly = MonitorEvent(
            timestampMs = 2_100L,
            type = EventType.USB_DETACHED,
            productId = "0x5034"
        )
        assertEquals(
            "00:00:02.100 [USB_DETACHED] (?:0x5034)",
            JsonlCodec.formatEventLine(productOnly, ZoneOffset.UTC)
        )

        val blockedNoReason = MonitorEvent(
            timestampMs = 2_200L,
            type = EventType.KEY_EVENT,
            keyCode = KeyCodes.KEYCODE_HEADSETHOOK,
            blocked = true,
            blockReason = "   "
        )
        assertEquals(
            "00:00:02.200 [KEY_EVENT] KEYCODE_HEADSETHOOK [BLOCKED]",
            JsonlCodec.formatEventLine(blockedNoReason, ZoneOffset.UTC)
        )
    }

    @Test
    fun formatHumanReport_includesDiagnosisSummaryDevicesRecommendationsAndTimeline() {
        val events = listOf(
            MonitorEvent(
                timestampMs = 1_000L,
                type = EventType.KEY_EVENT,
                deviceName = "USB-C to 3.5mm Adapter",
                vendorId = "0x18d1",
                productId = "0x5034",
                keyCode = KeyCodes.KEYCODE_HEADSETHOOK,
                keyCodeName = "KEYCODE_HEADSETHOOK",
                keyAction = KeyAction.UP,
                pressDurationMs = 18L,
                blocked = true,
                blockReason = "External USB headset key blocked"
            ),
            MonitorEvent(
                timestampMs = 1_150L,
                type = EventType.PLAYBACK_STOPPED,
                details = "Active playback stopped"
            )
        )
        val report = DiagnosisReport(
            faultClass = FaultClass.TRRS_PHANTOM_BUTTONS,
            confidence = 0.92,
            totalEvents = 2,
            usbDisconnectCount = 0,
            usbCorrelatedNoisyCount = 0,
            usbCorrelatedStopCount = 0,
            phantomKeyCount = 4,
            blockedKeyCount = 1,
            keyCorrelatedStopCount = 1,
            unexplainedNoisyCount = 0,
            unexplainedStopCount = 0,
            bounceClusterCount = 1,
            bounceClusters = listOf(
                BounceCluster(
                    startTimestampMs = 950L,
                    endTimestampMs = 1_000L,
                    eventCount = 4,
                    keyCodes = listOf(KeyCodes.KEYCODE_HEADSETHOOK),
                    deviceName = "USB-C to 3.5mm Adapter"
                )
            ),
            shortBouncePressCount = 2,
            suspiciousDevices = listOf("USB-C to 3.5mm Adapter"),
            recommendations = listOf("Enable Block USB Headset Buttons to swallow phantom TRRS presses.")
        )

        val text = JsonlCodec.formatHumanReport(report, events, zoneId = ZoneOffset.UTC)

        assertTrue(text.contains("=== USB-C Audio Monitor Diagnostic Report ==="))
        assertTrue(text.contains("TRRS_PHANTOM_BUTTONS"))
        assertTrue(text.contains("92%"))
        assertTrue(text.contains("Total Events: 2"))
        assertTrue(text.contains("Phantom Key Events: 4"))
        assertTrue(text.contains("Blocked Key Events: 1"))
        assertTrue(text.contains("Bounce Clusters: 1"))
        assertTrue(text.contains("Short Bounce Presses: 2"))
        assertTrue(text.contains("USB-C to 3.5mm Adapter"))
        assertTrue(text.contains("Enable Block USB Headset Buttons"))
        assertTrue(text.contains("00:00:01.000 [KEY_EVENT]"))
        assertTrue(text.contains("[BLOCKED]"))
        assertTrue(text.contains("00:00:01.150 [PLAYBACK_STOPPED]"))
    }

    @Test
    fun formatHumanReport_handlesTruncationAndEmptyCollections() {
        val emptyReport = DiagnosisReport(
            faultClass = FaultClass.NO_FAULTS,
            confidence = Double.NaN,
            totalEvents = 3,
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
        val events = listOf(
            MonitorEvent(timestampMs = 100L, type = EventType.SERVICE_STARTED),
            MonitorEvent(timestampMs = 200L, type = EventType.USER_MARKER, details = "first"),
            MonitorEvent(timestampMs = 300L, type = EventType.SERVICE_STOPPED, details = "last")
        )

        val truncated = JsonlCodec.formatHumanReport(emptyReport, events, maxEventsInReport = 1)
        assertTrue(truncated.contains("Confidence: 0%"))
        assertTrue(truncated.contains("2 earlier events omitted"))
        assertFalse(truncated.contains("SERVICE_STARTED"))
        assertTrue(truncated.contains("SERVICE_STOPPED"))
        assertTrue(truncated.contains("- None"))

        val omittedAll = JsonlCodec.formatHumanReport(emptyReport, events, maxEventsInReport = 0)
        assertTrue(omittedAll.contains("3 events omitted"))

        val noEvents = JsonlCodec.formatHumanReport(emptyReport, emptyList())
        assertTrue(noEvents.contains("(no events recorded)"))
    }
}
