package com.benanson.usbaudiomonitor.data

import com.benanson.usbaudiomonitor.core.EventType
import com.benanson.usbaudiomonitor.core.JsonlCodec
import com.benanson.usbaudiomonitor.core.KeyAction
import com.benanson.usbaudiomonitor.core.KeyCodes
import com.benanson.usbaudiomonitor.core.MonitorEvent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class EventLogStoreTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("event-log-store-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun sampleEvent(
        timestampMs: Long,
        type: EventType = EventType.USER_MARKER,
        details: String? = null
    ): MonitorEvent = MonitorEvent(
        timestampMs = timestampMs,
        type = type,
        details = details
    )

    @Test
    fun constructor_rejectsNonPositiveMaxInMemoryEvents() {
        val logFile = File(tempDir, "events.jsonl")
        assertThrows(IllegalArgumentException::class.java) {
            EventLogStore(logFile, maxInMemoryEvents = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            EventLogStore(logFile, maxInMemoryEvents = -5)
        }
    }

    @Test
    fun appendAndReload_roundTripsEventsWithSpecialCharsAcrossInstances() {
        val logFile = tempDir.resolve("nested/logs/events.jsonl")
        val store1 = EventLogStore(logFile)

        assertEquals(0, store1.eventCount())
        assertTrue(store1.getAllEvents().isEmpty())

        val events = listOf(
            MonitorEvent(
                timestampMs = 1_000L,
                type = EventType.USB_ATTACHED,
                deviceName = "USB-C \"Hi-Res\" \\ Adapter",
                vendorId = "0x18d1",
                productId = "0x5034",
                audioDeviceType = "TYPE_USB_HEADSET",
                details = "Line1\nLine2\tTab"
            ),
            MonitorEvent(
                timestampMs = 1_085L,
                type = EventType.KEY_EVENT,
                deviceName = "USB-C \"Hi-Res\" \\ Adapter",
                vendorId = "0x18d1",
                productId = "0x5034",
                keyCode = KeyCodes.KEYCODE_HEADSETHOOK,
                keyCodeName = "KEYCODE_HEADSETHOOK",
                keyAction = KeyAction.UP,
                scanCode = 226,
                downTimeMs = 1_067L,
                eventTimeMs = 1_085L,
                pressDurationMs = 18L,
                repeatCount = 0,
                isExternal = true,
                blocked = true,
                blockReason = "Blocked \"phantom\" key\nfrom TRRS"
            ),
            MonitorEvent(
                timestampMs = 1_250L,
                type = EventType.PLAYBACK_STOPPED,
                details = "Stopped after key"
            )
        )

        for (event in events) {
            val returned = store1.append(event)
            assertEquals(event, returned)
        }

        assertTrue(logFile.exists())
        assertEquals(3, store1.eventCount())
        assertEquals(events, store1.getAllEvents())

        val store2 = EventLogStore(logFile)
        assertEquals(3, store2.eventCount())
        assertEquals(events, store2.getAllEvents())

        val reloaded = store2.reload()
        assertEquals(events, reloaded)
    }

    @Test
    fun maxInMemoryEvents_evictsOldestInMemoryWhileKeepingAllLinesOnDisk() {
        val logFile = File(tempDir, "ring.jsonl")
        val boundedStore = EventLogStore(logFile, maxInMemoryEvents = 3)

        val all = (1L..5L).map { idx ->
            sampleEvent(timestampMs = idx * 1_000L, details = "event-$idx")
        }
        all.forEach { boundedStore.append(it) }

        assertEquals(3, boundedStore.eventCount())
        assertEquals(all.subList(2, 5), boundedStore.getAllEvents())
        assertEquals(listOf(all[4], all[3], all[2]), boundedStore.getRecentEvents())

        val reloadedBounded = EventLogStore(logFile, maxInMemoryEvents = 3)
        assertEquals(3, reloadedBounded.eventCount())
        assertEquals(all.subList(2, 5), reloadedBounded.getAllEvents())

        val reloadedFull = EventLogStore(logFile, maxInMemoryEvents = 10)
        assertEquals(5, reloadedFull.eventCount())
        assertEquals(all, reloadedFull.getAllEvents())
    }

    @Test
    fun getRecentEvents_returnsNewestFirstUpToLimitAndHandlesEdgeLimits() {
        val logFile = File(tempDir, "recent.jsonl")
        val store = EventLogStore(logFile)

        assertTrue(store.getRecentEvents().isEmpty())
        assertTrue(store.getRecentEvents(0).isEmpty())

        val e1 = sampleEvent(1_000L, details = "first")
        val e2 = sampleEvent(2_000L, details = "second")
        val e3 = sampleEvent(3_000L, details = "third")
        val e4 = sampleEvent(4_000L, details = "fourth")
        listOf(e1, e2, e3, e4).forEach { store.append(it) }

        assertTrue(store.getRecentEvents(0).isEmpty())
        assertTrue(store.getRecentEvents(-3).isEmpty())
        assertEquals(listOf(e4), store.getRecentEvents(1))
        assertEquals(listOf(e4, e3), store.getRecentEvents(2))
        assertEquals(listOf(e4, e3, e2, e1), store.getRecentEvents(10))
        assertEquals(listOf(e1, e2, e3, e4), store.getAllEvents())
    }

    @Test
    fun clear_truncatesFileEmptiesMemoryAndNotifiesListeners() {
        val logFile = tempDir.resolve("sub/clear.jsonl")
        val store = EventLogStore(logFile)

        // Clearing before any file exists creates parent directories and empty file cleanly
        store.clear()
        assertTrue(logFile.exists())
        assertEquals("", logFile.readText(Charsets.UTF_8))
        assertEquals(0, store.eventCount())

        store.append(sampleEvent(1_000L, details = "one"))
        store.append(sampleEvent(2_000L, details = "two"))
        assertEquals(2, store.eventCount())

        val received = CopyOnWriteArrayList<List<MonitorEvent>>()
        store.addListener { snapshot -> received.add(snapshot) }

        store.clear()

        assertEquals(0, store.eventCount())
        assertTrue(store.getAllEvents().isEmpty())
        assertTrue(store.getRecentEvents().isEmpty())
        assertEquals("", logFile.readText(Charsets.UTF_8))
        assertEquals(1, received.size)
        assertTrue(received.single().isEmpty())

        val reloaded = EventLogStore(logFile)
        assertEquals(0, reloaded.eventCount())
    }

    @Test
    fun reload_skipsBlankAndCorruptedLinesAndHandlesMissingFile() {
        val logFile = File(tempDir, "corrupted.jsonl")
        val storeBeforeFile = EventLogStore(logFile)
        assertTrue(storeBeforeFile.reload().isEmpty())

        val valid1 = MonitorEvent(1_000L, EventType.SERVICE_STARTED, details = "ok-1")
        val valid2 = MonitorEvent(2_000L, EventType.USER_MARKER, details = "ok-2")

        val rawContent = buildString {
            appendLine()
            appendLine("   \t  ")
            appendLine(JsonlCodec.encodeEvent(valid1))
            appendLine("{not valid json")
            appendLine("""{"timestampMs":1500}""")
            appendLine("""{"timestampMs":1600,"type":"UNKNOWN_TYPE"}""")
            appendLine("   ")
            appendLine(JsonlCodec.encodeEvent(valid2))
        }
        logFile.writeText(rawContent, Charsets.UTF_8)

        val hydrated = EventLogStore(logFile)
        assertEquals(2, hydrated.eventCount())
        assertEquals(listOf(valid1, valid2), hydrated.getAllEvents())

        // If file is deleted externally, reload resets in-memory state cleanly
        assertTrue(logFile.delete())
        val afterDelete = hydrated.reload()
        assertTrue(afterDelete.isEmpty())
        assertEquals(0, hydrated.eventCount())
    }

    @Test
    fun listeners_notifyOnChangesAvoidDeadlockAndRespectRemoveListener() {
        val logFile = File(tempDir, "listeners.jsonl")
        val store = EventLogStore(logFile)

        val snapshots = CopyOnWriteArrayList<List<MonitorEvent>>()
        val readCountInsideListener = AtomicInteger(0)

        val listener: (List<MonitorEvent>) -> Unit = { snapshot ->
            snapshots.add(snapshot)
            // Verify reading from store inside listener does not deadlock
            readCountInsideListener.set(store.eventCount())
            assertEquals(snapshot, store.getAllEvents())
        }

        store.addListener(listener)
        store.addListener(listener) // duplicate add should be ignored

        val e1 = sampleEvent(100L, details = "first")
        val e2 = sampleEvent(200L, details = "second")
        store.append(e1)
        store.append(e2)

        assertEquals(2, snapshots.size)
        assertEquals(listOf(e1), snapshots[0])
        assertEquals(listOf(e1, e2), snapshots[1])
        assertEquals(2, readCountInsideListener.get())

        store.removeListener(listener)
        store.append(sampleEvent(300L, details = "third"))

        assertEquals(2, snapshots.size)
        assertEquals(3, store.eventCount())
    }

    @Test
    fun concurrentAppends_areThreadSafeAndPersistAllEventsLosslessly() {
        val logFile = File(tempDir, "concurrent.jsonl")
        val store = EventLogStore(logFile)

        val writerThreads = 8
        val eventsPerThread = 25
        val totalExpected = writerThreads * eventsPerThread

        val listenerInvocations = AtomicInteger(0)
        store.addListener { listenerInvocations.incrementAndGet() }

        val executor = Executors.newFixedThreadPool(writerThreads + 2)
        val startGate = CountDownLatch(1)
        val doneLatch = CountDownLatch(writerThreads + 2)

        try {
            for (t in 0 until writerThreads) {
                executor.submit {
                    try {
                        startGate.await()
                        for (i in 0 until eventsPerThread) {
                            val seq = t * eventsPerThread + i
                            store.append(
                                MonitorEvent(
                                    timestampMs = 10_000L + seq,
                                    type = EventType.USER_MARKER,
                                    details = "t=$t,i=$i"
                                )
                            )
                        }
                    } finally {
                        doneLatch.countDown()
                    }
                }
            }

            // Concurrent readers exercising read locks while writes happen
            repeat(2) {
                executor.submit {
                    try {
                        startGate.await()
                        repeat(50) {
                            val all = store.getAllEvents()
                            val recent = store.getRecentEvents(10)
                            assertTrue(recent.size <= 10)
                            assertTrue(all.size >= recent.size)
                        }
                    } finally {
                        doneLatch.countDown()
                    }
                }
            }

            startGate.countDown()
            assertTrue("Concurrent tasks timed out", doneLatch.await(15, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }

        assertEquals(totalExpected, store.eventCount())
        assertEquals(totalExpected, listenerInvocations.get())

        val persistedDetails = store.getAllEvents().mapNotNull { it.details }.toSet()
        assertEquals(totalExpected, persistedDetails.size)

        val reloaded = EventLogStore(logFile)
        assertEquals(totalExpected, reloaded.eventCount())
        assertEquals(store.getAllEvents(), reloaded.getAllEvents())
    }

    @Test
    fun exportHumanReportAndWriteCombinedExportFile_includeDiagnosisAndRawJsonl() {
        val logFile = File(tempDir, "session.jsonl")
        val store = EventLogStore(logFile)

        // Empty store combined export works without error and defaults to accessibilityEnabled = true
        val emptyExportFile = tempDir.resolve("exports/empty-report.txt")
        val returnedEmptyFile = store.writeCombinedExportFile(emptyExportFile)
        assertEquals(emptyExportFile, returnedEmptyFile)
        val emptyContent = emptyExportFile.readText(Charsets.UTF_8)
        assertTrue(emptyContent.contains("=== USB-C Audio Monitor Diagnostic Report ==="))
        assertTrue(emptyContent.contains("NO_FAULTS"))
        assertTrue(emptyContent.contains("--- RAW JSONL ---"))
        assertFalse(emptyContent.contains("Enable the Accessibility key monitor"))

        val defaultEmptyReport = store.exportHumanReport()
        assertTrue(defaultEmptyReport.contains("Fault Class: NO_FAULTS"))
        assertFalse(defaultEmptyReport.contains("Enable the Accessibility key monitor"))

        val noA11yEmptyReport = store.exportHumanReport(accessibilityEnabled = false)
        assertTrue(noA11yEmptyReport.contains("Fault Class: NO_FAULTS"))
        assertTrue(noA11yEmptyReport.contains("Enable the Accessibility key monitor"))

        val noA11yEmptyExportFile = tempDir.resolve("exports/empty-report-no-a11y.txt")
        store.writeCombinedExportFile(noA11yEmptyExportFile, accessibilityEnabled = false)
        val noA11yEmptyContent = noA11yEmptyExportFile.readText(Charsets.UTF_8)
        assertTrue(noA11yEmptyContent.contains("NO_FAULTS"))
        assertTrue(noA11yEmptyContent.contains("Enable the Accessibility key monitor"))

        val sessionEvents = listOf(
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
                isExternal = true,
                blocked = false
            ),
            MonitorEvent(
                timestampMs = 1_085L,
                type = EventType.KEY_EVENT,
                deviceName = "USB-C to 3.5mm Adapter",
                vendorId = "0x18d1",
                productId = "0x5034",
                keyCode = KeyCodes.KEYCODE_MEDIA_NEXT,
                keyCodeName = "KEYCODE_MEDIA_NEXT",
                keyAction = KeyAction.UP,
                pressDurationMs = 18L,
                isExternal = true,
                blocked = true,
                blockReason = "External USB headset key blocked"
            ),
            MonitorEvent(
                timestampMs = 1_235L,
                type = EventType.PLAYBACK_STOPPED,
                details = "Media paused"
            )
        )
        sessionEvents.forEach { store.append(it) }

        val customZoneReport = store.exportHumanReport(
            accessibilityEnabled = false,
            zoneId = ZoneOffset.ofHours(2)
        )
        assertTrue(customZoneReport.contains("=== USB-C Audio Monitor Diagnostic Report ==="))
        assertTrue(customZoneReport.contains("Fault Class: TRRS_PHANTOM_BUTTONS"))
        assertTrue(customZoneReport.contains("Phantom Key Events: 2"))
        assertTrue(customZoneReport.contains("Blocked Key Events: 1"))
        assertTrue(customZoneReport.contains("USB-C to 3.5mm Adapter"))
        assertTrue(customZoneReport.contains("02:00:01.000 [KEY_EVENT]"))

        val exportTarget = tempDir.resolve("exports/nested/combined-report.txt")
        val writtenFile = store.writeCombinedExportFile(
            targetFile = exportTarget,
            accessibilityEnabled = true,
            zoneId = ZoneOffset.UTC
        )
        assertEquals(exportTarget, writtenFile)
        assertTrue(exportTarget.exists())

        val combinedText = exportTarget.readText(Charsets.UTF_8)
        val marker = "--- RAW JSONL ---"
        assertTrue(combinedText.contains(marker))

        val parts = combinedText.split(marker, limit = 2)
        assertEquals(2, parts.size)

        val reportPart = parts[0]
        val rawJsonlPart = parts[1]

        assertTrue(reportPart.contains("Fault Class: TRRS_PHANTOM_BUTTONS"))
        assertTrue(reportPart.contains("00:00:01.000 [KEY_EVENT]"))
        assertFalse(rawJsonlPart.isBlank())

        val decodedRaw = JsonlCodec.decodeAll(rawJsonlPart)
        assertEquals(sessionEvents, decodedRaw)
    }

    @Test
    fun exportMethods_defaultAccessibilityEnabledToTrueAndForwardFalseOverride() {
        val logFile = File(tempDir, "unexplained-drop.jsonl")
        val store = EventLogStore(logFile)

        store.append(
            MonitorEvent(
                timestampMs = 1_000L,
                type = EventType.PLAYBACK_STOPPED,
                details = "Unexpected stop"
            )
        )
        store.append(
            MonitorEvent(
                timestampMs = 1_200L,
                type = EventType.USER_MARKER,
                details = "music paused in pocket"
            )
        )

        val defaultHumanReport = store.exportHumanReport()
        assertTrue(defaultHumanReport.contains("Fault Class: UNEXPLAINED_PLAYBACK_DROP"))
        assertTrue(defaultHumanReport.contains("00:00:01.000 [PLAYBACK_STOPPED]"))
        assertFalse(defaultHumanReport.contains("Enable the Accessibility key monitor"))

        val disabledA11yHumanReport = store.exportHumanReport(accessibilityEnabled = false)
        assertTrue(disabledA11yHumanReport.contains("Fault Class: UNEXPLAINED_PLAYBACK_DROP"))
        assertTrue(disabledA11yHumanReport.contains("Enable the Accessibility key monitor"))

        val defaultCombinedFile = tempDir.resolve("exports/unexplained-default.txt")
        store.writeCombinedExportFile(defaultCombinedFile)
        val defaultCombinedContent = defaultCombinedFile.readText(Charsets.UTF_8)
        assertTrue(defaultCombinedContent.contains("Fault Class: UNEXPLAINED_PLAYBACK_DROP"))
        assertTrue(defaultCombinedContent.contains("00:00:01.000 [PLAYBACK_STOPPED]"))
        assertFalse(defaultCombinedContent.contains("Enable the Accessibility key monitor"))
        assertTrue(defaultCombinedContent.contains("--- RAW JSONL ---"))

        val disabledA11yCombinedFile = tempDir.resolve("exports/unexplained-no-a11y.txt")
        store.writeCombinedExportFile(disabledA11yCombinedFile, accessibilityEnabled = false)
        val disabledA11yCombinedContent = disabledA11yCombinedFile.readText(Charsets.UTF_8)
        assertTrue(disabledA11yCombinedContent.contains("Fault Class: UNEXPLAINED_PLAYBACK_DROP"))
        assertTrue(disabledA11yCombinedContent.contains("Enable the Accessibility key monitor"))
        assertTrue(disabledA11yCombinedContent.contains("--- RAW JSONL ---"))
    }
}
