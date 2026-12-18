package com.benanson.usbaudiomonitor.data

import com.benanson.usbaudiomonitor.core.EventCorrelator
import com.benanson.usbaudiomonitor.core.JsonlCodec
import com.benanson.usbaudiomonitor.core.MonitorEvent
import java.io.File
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Thread-safe, append-only JSONL persistence repository for [MonitorEvent] records.
 */
class EventLogStore(
    val logFile: File,
    private val maxInMemoryEvents: Int = 5_000
) {
    private val lock = ReentrantReadWriteLock()
    private val events = ArrayDeque<MonitorEvent>()
    private val listeners = CopyOnWriteArrayList<(List<MonitorEvent>) -> Unit>()

    init {
        require(maxInMemoryEvents > 0) {
            "maxInMemoryEvents must be positive: $maxInMemoryEvents"
        }
        if (logFile.exists()) {
            reload()
        }
    }

    fun append(event: MonitorEvent): MonitorEvent {
        val encodedLine = JsonlCodec.encodeEvent(event) + "\n"
        val snapshot = lock.write {
            logFile.parentFile?.mkdirs()
            logFile.appendText(encodedLine, Charsets.UTF_8)
            events.addLast(event)
            while (events.size > maxInMemoryEvents) {
                events.removeFirst()
            }
            events.toList()
        }
        notifyListeners(snapshot)
        return event
    }

    fun getAllEvents(): List<MonitorEvent> = lock.read {
        events.toList()
    }

    fun getRecentEvents(limit: Int = 200): List<MonitorEvent> = lock.read {
        if (limit <= 0 || events.isEmpty()) {
            return@read emptyList()
        }
        val count = minOf(limit, events.size)
        val result = ArrayList<MonitorEvent>(count)
        for (i in events.size - 1 downTo events.size - count) {
            result.add(events[i])
        }
        result
    }

    fun eventCount(): Int = lock.read {
        events.size
    }

    fun clear() {
        lock.write {
            logFile.parentFile?.mkdirs()
            logFile.writeText("", Charsets.UTF_8)
            events.clear()
        }
        notifyListeners(emptyList())
    }

    fun reload(): List<MonitorEvent> = lock.write {
        val loaded = ArrayDeque<MonitorEvent>()
        if (logFile.exists()) {
            logFile.bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    if (line.isBlank()) continue
                    val decoded = try {
                        JsonlCodec.decodeEvent(line)
                    } catch (_: IllegalArgumentException) {
                        continue
                    }
                    loaded.addLast(decoded)
                    if (loaded.size > maxInMemoryEvents) {
                        loaded.removeFirst()
                    }
                }
            }
        }
        events.clear()
        events.addAll(loaded)
        events.toList()
    }

    fun addListener(listener: (List<MonitorEvent>) -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: (List<MonitorEvent>) -> Unit) {
        listeners.remove(listener)
    }

    fun exportHumanReport(
        accessibilityEnabled: Boolean = true,
        zoneId: ZoneId = ZoneOffset.UTC
    ): String {
        val snapshot = getAllEvents()
        val report = EventCorrelator.diagnose(
            events = snapshot,
            accessibilityEnabled = accessibilityEnabled
        )
        return JsonlCodec.formatHumanReport(
            report = report,
            events = snapshot,
            zoneId = zoneId
        )
    }

    fun writeCombinedExportFile(
        targetFile: File,
        accessibilityEnabled: Boolean = true,
        zoneId: ZoneId = ZoneOffset.UTC
    ): File {
        val (snapshot, rawJsonl) = lock.read {
            val copy = events.toList()
            val raw = if (logFile.exists()) {
                logFile.readText(Charsets.UTF_8).trimEnd()
            } else {
                JsonlCodec.encodeAll(copy)
            }
            copy to raw
        }
        val report = EventCorrelator.diagnose(
            events = snapshot,
            accessibilityEnabled = accessibilityEnabled
        )
        val humanReport = JsonlCodec.formatHumanReport(
            report = report,
            events = snapshot,
            zoneId = zoneId
        )
        val content = buildString {
            appendLine(humanReport)
            appendLine()
            appendLine("--- RAW JSONL ---")
            if (rawJsonl.isNotEmpty()) {
                appendLine(rawJsonl)
            }
        }
        targetFile.parentFile?.mkdirs()
        targetFile.writeText(content, Charsets.UTF_8)
        return targetFile
    }

    private fun notifyListeners(snapshot: List<MonitorEvent>) {
        for (listener in listeners) {
            listener(snapshot)
        }
    }
}
