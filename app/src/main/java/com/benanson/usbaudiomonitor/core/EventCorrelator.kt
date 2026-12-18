package com.benanson.usbaudiomonitor.core

import kotlin.math.abs

/**
 * Pure deterministic hardware event correlation and root-cause diagnosis engine.
 */
object EventCorrelator {

    const val DEFAULT_CORRELATION_WINDOW_MS: Long = 800L
    const val DEFAULT_KEY_CORRELATION_WINDOW_MS: Long = 600L
    const val DEFAULT_BOUNCE_WINDOW_MS: Long = 250L
    const val DEFAULT_SHORT_PRESS_THRESHOLD_MS: Long = 45L
    private const val DEFAULT_DOWN_UP_PAIR_WINDOW_MS: Long = 1000L

    private data class LogicalKeyPress(
        val timestampMs: Long,
        val keyCode: Int,
        val pressDurationMs: Long?,
        val blocked: Boolean,
        val deviceName: String?,
        val downTimeMs: Long?
    )

    fun diagnose(
        events: List<MonitorEvent>,
        accessibilityEnabled: Boolean = true,
        correlationWindowMs: Long = DEFAULT_CORRELATION_WINDOW_MS,
        keyCorrelationWindowMs: Long = DEFAULT_KEY_CORRELATION_WINDOW_MS,
        bounceWindowMs: Long = DEFAULT_BOUNCE_WINDOW_MS,
        shortPressThresholdMs: Long = DEFAULT_SHORT_PRESS_THRESHOLD_MS
    ): DiagnosisReport {
        val sortedEvents = events.withIndex()
            .sortedWith(compareBy<IndexedValue<MonitorEvent>>({ it.value.timestampMs }, { it.index }))
            .map { it.value }

        val usbDisconnects = sortedEvents.filter {
            it.type == EventType.USB_DETACHED || it.type == EventType.AUDIO_DEVICE_REMOVED
        }
        val usbDisconnectCount = usbDisconnects.size

        val externalHeadsetKeyEvents = sortedEvents.filter { event ->
            event.type == EventType.KEY_EVENT &&
                event.keyCode != null &&
                KeyCodes.isHeadsetOrMediaKey(event.keyCode) &&
                event.isExternal != false
        }

        val logicalPresses = collapseKeyEvents(externalHeadsetKeyEvents)
        val phantomKeyCount = logicalPresses.size
        val blockedKeyCount = logicalPresses.count { it.blocked }
        val shortBouncePressCount = logicalPresses.count {
            it.pressDurationMs != null && it.pressDurationMs <= shortPressThresholdMs
        }
        val bounceClusters = detectBounceClusters(logicalPresses, bounceWindowMs)
        val bounceClusterCount = bounceClusters.size

        val noisyEvents = sortedEvents.filter { it.type == EventType.BECOMING_NOISY }
        val stopEvents = sortedEvents.filter { it.type == EventType.PLAYBACK_STOPPED }

        var usbCorrelatedNoisyCount = 0
        var unexplainedNoisyCount = 0
        for (noisy in noisyEvents) {
            val usbCorrelated = usbDisconnects.any { usb ->
                abs(noisy.timestampMs - usb.timestampMs) <= correlationWindowMs
            }
            if (usbCorrelated) {
                usbCorrelatedNoisyCount++
            } else {
                unexplainedNoisyCount++
            }
        }

        var usbCorrelatedStopCount = 0
        var keyCorrelatedStopCount = 0
        var unexplainedStopCount = 0
        for (stop in stopEvents) {
            val usbCorrelated = usbDisconnects.any { usb ->
                abs(stop.timestampMs - usb.timestampMs) <= correlationWindowMs
            }
            val keyCorrelated = externalHeadsetKeyEvents.any { key ->
                stop.timestampMs >= key.timestampMs &&
                    (stop.timestampMs - key.timestampMs) <= keyCorrelationWindowMs
            }
            if (usbCorrelated) {
                usbCorrelatedStopCount++
            }
            if (keyCorrelated) {
                keyCorrelatedStopCount++
            }
            if (!usbCorrelated && !keyCorrelated) {
                unexplainedStopCount++
            }
        }

        val faultClass = classifyFault(
            usbFaults = usbDisconnectCount,
            keyFaults = phantomKeyCount,
            unexplainedNoisyCount = unexplainedNoisyCount,
            unexplainedStopCount = unexplainedStopCount
        )

        val confidence = computeConfidence(
            faultClass = faultClass,
            totalEvents = sortedEvents.size,
            usbDisconnectCount = usbDisconnectCount,
            usbCorrelatedNoisyCount = usbCorrelatedNoisyCount,
            usbCorrelatedStopCount = usbCorrelatedStopCount,
            phantomKeyCount = phantomKeyCount,
            keyCorrelatedStopCount = keyCorrelatedStopCount,
            bounceClusterCount = bounceClusterCount,
            shortBouncePressCount = shortBouncePressCount,
            unexplainedNoisyCount = unexplainedNoisyCount,
            unexplainedStopCount = unexplainedStopCount,
            accessibilityEnabled = accessibilityEnabled
        )

        val suspiciousDevices = buildSuspiciousDevices(sortedEvents)
        val recommendations = buildRecommendations(
            faultClass = faultClass,
            accessibilityEnabled = accessibilityEnabled,
            usbDisconnectCount = usbDisconnectCount,
            phantomKeyCount = phantomKeyCount,
            blockedKeyCount = blockedKeyCount,
            bounceClusterCount = bounceClusterCount,
            shortBouncePressCount = shortBouncePressCount
        )

        return DiagnosisReport(
            faultClass = faultClass,
            confidence = confidence,
            totalEvents = sortedEvents.size,
            usbDisconnectCount = usbDisconnectCount,
            usbCorrelatedNoisyCount = usbCorrelatedNoisyCount,
            usbCorrelatedStopCount = usbCorrelatedStopCount,
            phantomKeyCount = phantomKeyCount,
            blockedKeyCount = blockedKeyCount,
            keyCorrelatedStopCount = keyCorrelatedStopCount,
            unexplainedNoisyCount = unexplainedNoisyCount,
            unexplainedStopCount = unexplainedStopCount,
            bounceClusterCount = bounceClusterCount,
            bounceClusters = bounceClusters,
            shortBouncePressCount = shortBouncePressCount,
            suspiciousDevices = suspiciousDevices,
            recommendations = recommendations
        )
    }

    private fun collapseKeyEvents(keyEvents: List<MonitorEvent>): List<LogicalKeyPress> {
        val logicalPresses = ArrayList<LogicalKeyPress>(keyEvents.size)
        val openDownIndices = HashMap<Int, MutableList<Int>>()
        val lastEventIndexForKey = HashMap<Int, Int>()

        for (event in keyEvents) {
            val keyCode = event.keyCode ?: continue
            when (event.keyAction) {
                KeyAction.DOWN -> {
                    val press = LogicalKeyPress(
                        timestampMs = event.timestampMs,
                        keyCode = keyCode,
                        pressDurationMs = event.pressDurationMs,
                        blocked = event.blocked,
                        deviceName = event.deviceName,
                        downTimeMs = event.downTimeMs
                    )
                    logicalPresses.add(press)
                    val idx = logicalPresses.lastIndex
                    openDownIndices.getOrPut(keyCode) { ArrayList() }.add(idx)
                    lastEventIndexForKey[keyCode] = idx
                }

                KeyAction.UP -> {
                    val openIndices = openDownIndices[keyCode]
                    val matchedIdx = findMatchingDownIndex(
                        event = event,
                        keyCode = keyCode,
                        openIndices = openIndices,
                        lastEventIndex = lastEventIndexForKey[keyCode],
                        logicalPresses = logicalPresses
                    )
                    if (matchedIdx != null) {
                        openIndices?.remove(matchedIdx)
                        val down = logicalPresses[matchedIdx]
                        logicalPresses[matchedIdx] = LogicalKeyPress(
                            timestampMs = down.timestampMs,
                            keyCode = keyCode,
                            pressDurationMs = event.pressDurationMs ?: down.pressDurationMs,
                            blocked = down.blocked || event.blocked,
                            deviceName = selectDeviceName(down.deviceName, event.deviceName),
                            downTimeMs = down.downTimeMs ?: event.downTimeMs
                        )
                        lastEventIndexForKey[keyCode] = -1
                    } else {
                        val press = LogicalKeyPress(
                            timestampMs = event.timestampMs,
                            keyCode = keyCode,
                            pressDurationMs = event.pressDurationMs,
                            blocked = event.blocked,
                            deviceName = event.deviceName,
                            downTimeMs = event.downTimeMs
                        )
                        logicalPresses.add(press)
                        lastEventIndexForKey[keyCode] = logicalPresses.lastIndex
                    }
                }

                null -> {
                    val press = LogicalKeyPress(
                        timestampMs = event.timestampMs,
                        keyCode = keyCode,
                        pressDurationMs = event.pressDurationMs,
                        blocked = event.blocked,
                        deviceName = event.deviceName,
                        downTimeMs = event.downTimeMs
                    )
                    logicalPresses.add(press)
                    lastEventIndexForKey[keyCode] = logicalPresses.lastIndex
                }
            }
        }
        return logicalPresses
    }

    private fun findMatchingDownIndex(
        event: MonitorEvent,
        keyCode: Int,
        openIndices: List<Int>?,
        lastEventIndex: Int?,
        logicalPresses: List<LogicalKeyPress>
    ): Int? {
        if (openIndices.isNullOrEmpty()) return null

        val upDownTime = event.downTimeMs
        if (upDownTime != null) {
            for (i in openIndices.indices.reversed()) {
                val idx = openIndices[i]
                if (logicalPresses[idx].downTimeMs == upDownTime) {
                    return idx
                }
            }
        }

        if (lastEventIndex != null && lastEventIndex >= 0 && lastEventIndex in openIndices) {
            val down = logicalPresses[lastEventIndex]
            val incompatibleDownTimes = down.downTimeMs != null && upDownTime != null && down.downTimeMs != upDownTime
            if (!incompatibleDownTimes &&
                down.keyCode == keyCode &&
                (event.timestampMs - down.timestampMs) <= DEFAULT_DOWN_UP_PAIR_WINDOW_MS
            ) {
                return lastEventIndex
            }
        }

        return null
    }

    private fun selectDeviceName(primary: String?, fallback: String?): String? {
        return primary?.takeIf { it.isNotBlank() }
            ?: fallback?.takeIf { it.isNotBlank() }
            ?: primary
            ?: fallback
    }

    private fun detectBounceClusters(
        logicalPresses: List<LogicalKeyPress>,
        bounceWindowMs: Long
    ): List<BounceCluster> {
        if (logicalPresses.size < 2) return emptyList()

        val clusters = ArrayList<BounceCluster>()
        var current = ArrayList<LogicalKeyPress>()
        current.add(logicalPresses[0])

        for (i in 1 until logicalPresses.size) {
            val prev = logicalPresses[i - 1]
            val next = logicalPresses[i]
            if ((next.timestampMs - prev.timestampMs) <= bounceWindowMs) {
                current.add(next)
            } else {
                if (current.size >= 2) {
                    clusters.add(toBounceCluster(current))
                }
                current = ArrayList()
                current.add(next)
            }
        }
        if (current.size >= 2) {
            clusters.add(toBounceCluster(current))
        }
        return clusters
    }

    private fun toBounceCluster(cluster: List<LogicalKeyPress>): BounceCluster {
        return BounceCluster(
            startTimestampMs = cluster.first().timestampMs,
            endTimestampMs = cluster.last().timestampMs,
            eventCount = cluster.size,
            keyCodes = cluster.map { it.keyCode }.distinct(),
            deviceName = cluster.firstNotNullOfOrNull { press ->
                press.deviceName?.takeIf { it.isNotBlank() }
            }
        )
    }

    private fun classifyFault(
        usbFaults: Int,
        keyFaults: Int,
        unexplainedNoisyCount: Int,
        unexplainedStopCount: Int
    ): FaultClass {
        return if (usbFaults > 0 && keyFaults > 0) {
            val totalFaults = (usbFaults + keyFaults).toDouble()
            val usbShare = usbFaults.toDouble() / totalFaults
            val keyShare = keyFaults.toDouble() / totalFaults
            when {
                usbShare >= 0.25 && keyShare >= 0.25 -> FaultClass.MIXED_HARDWARE_FAULT
                keyFaults > usbFaults -> FaultClass.TRRS_PHANTOM_BUTTONS
                else -> FaultClass.USB_PORT_DROPOUT
            }
        } else if (keyFaults > 0) {
            FaultClass.TRRS_PHANTOM_BUTTONS
        } else if (usbFaults > 0) {
            FaultClass.USB_PORT_DROPOUT
        } else if (unexplainedNoisyCount > 0 || unexplainedStopCount > 0) {
            FaultClass.UNEXPLAINED_PLAYBACK_DROP
        } else {
            FaultClass.NO_FAULTS
        }
    }

    private fun computeConfidence(
        faultClass: FaultClass,
        totalEvents: Int,
        usbDisconnectCount: Int,
        usbCorrelatedNoisyCount: Int,
        usbCorrelatedStopCount: Int,
        phantomKeyCount: Int,
        keyCorrelatedStopCount: Int,
        bounceClusterCount: Int,
        shortBouncePressCount: Int,
        unexplainedNoisyCount: Int,
        unexplainedStopCount: Int,
        accessibilityEnabled: Boolean
    ): Double {
        val raw = when (faultClass) {
            FaultClass.NO_FAULTS -> {
                if (totalEvents == 0) 0.50 else 0.90
            }

            FaultClass.TRRS_PHANTOM_BUTTONS -> {
                var score = 0.55
                score += minOf(phantomKeyCount, 3) * 0.05
                if (keyCorrelatedStopCount > 0) score += 0.15
                if (bounceClusterCount > 0) score += 0.10
                if (shortBouncePressCount > 0) score += 0.05
                score
            }

            FaultClass.USB_PORT_DROPOUT -> {
                var score = 0.55
                score += minOf(usbDisconnectCount, 3) * 0.05
                if (usbCorrelatedNoisyCount > 0) score += 0.15
                if (usbCorrelatedStopCount > 0) score += 0.15
                score
            }

            FaultClass.MIXED_HARDWARE_FAULT -> {
                var score = 0.60
                if (usbCorrelatedNoisyCount > 0 || usbCorrelatedStopCount > 0) score += 0.15
                if (keyCorrelatedStopCount > 0) score += 0.10
                if (bounceClusterCount > 0 || shortBouncePressCount > 0) score += 0.10
                score += minOf(usbDisconnectCount + phantomKeyCount, 5) * 0.01
                score
            }

            FaultClass.UNEXPLAINED_PLAYBACK_DROP -> {
                val base = if (accessibilityEnabled) 0.45 else 0.35
                base + minOf(unexplainedNoisyCount + unexplainedStopCount, 4) * 0.08
            }
        }
        return raw.coerceIn(0.0, 1.0)
    }

    private fun buildSuspiciousDevices(sortedEvents: List<MonitorEvent>): List<String> {
        val devices = ArrayList<String>()
        for (event in sortedEvents) {
            val isUsbDisconnect = event.type == EventType.USB_DETACHED ||
                event.type == EventType.AUDIO_DEVICE_REMOVED
            val isExternalHeadsetKey = event.type == EventType.KEY_EVENT &&
                event.keyCode != null &&
                KeyCodes.isHeadsetOrMediaKey(event.keyCode) &&
                event.isExternal != false
            if (isUsbDisconnect || isExternalHeadsetKey) {
                val name = event.deviceName
                if (!name.isNullOrBlank() && name !in devices) {
                    devices.add(name)
                }
            }
        }
        return devices
    }

    private fun buildRecommendations(
        faultClass: FaultClass,
        accessibilityEnabled: Boolean,
        usbDisconnectCount: Int,
        phantomKeyCount: Int,
        blockedKeyCount: Int,
        bounceClusterCount: Int,
        shortBouncePressCount: Int
    ): List<String> {
        val recommendations = ArrayList<String>()
        when (faultClass) {
            FaultClass.TRRS_PHANTOM_BUTTONS -> {
                if (blockedKeyCount < phantomKeyCount) {
                    recommendations.add(
                        "Enable 'Block USB Headset Buttons' to swallow phantom TRRS media key events from the adapter."
                    )
                } else {
                    recommendations.add(
                        "Keep 'Block USB Headset Buttons' enabled; phantom TRRS media key events are currently being blocked."
                    )
                }
                if (bounceClusterCount > 0 || shortBouncePressCount > 0) {
                    recommendations.add(
                        "Rapid contact-bounce bursts ($shortBouncePressCount short presses, $bounceClusterCount clusters) suggest an intermittent 3.5mm TRRS mic/button ring contact."
                    )
                }
                recommendations.add(
                    "Clean or reseat the 3.5mm headphone plug and test with a different headset or USB-C adapter."
                )
            }

            FaultClass.USB_PORT_DROPOUT -> {
                recommendations.add(
                    "Inspect and clean the phone's USB-C port for lint or loose fit; physical USB disconnects are interrupting playback."
                )
                recommendations.add(
                    "Test with another USB-C to 3.5mm adapter to rule out a worn adapter plug or cable."
                )
                if (!accessibilityEnabled) {
                    recommendations.add(
                        "Enable the Accessibility key monitor in Android settings to also capture any headset button events."
                    )
                }
            }

            FaultClass.MIXED_HARDWARE_FAULT -> {
                recommendations.add(
                    "Both USB disconnects ($usbDisconnectCount) and phantom headset key events ($phantomKeyCount) were detected."
                )
                if (blockedKeyCount < phantomKeyCount) {
                    recommendations.add(
                        "Enable 'Block USB Headset Buttons' to suppress phantom media keys while troubleshooting the physical USB-C connection."
                    )
                }
                recommendations.add(
                    "Clean both the USB-C port and 3.5mm TRRS jack, or replace the USB-C audio adapter."
                )
            }

            FaultClass.UNEXPLAINED_PLAYBACK_DROP -> {
                if (!accessibilityEnabled) {
                    recommendations.add(
                        "Enable the Accessibility key monitor in Android Accessibility settings so phantom headset/media key events can be captured."
                    )
                }
                recommendations.add(
                    "Check battery optimization and background restrictions for your media player and this monitor."
                )
                recommendations.add(
                    "Keep recording active and tap 'Glitch Just Happened' immediately after a dropout to mark surrounding events."
                )
            }

            FaultClass.NO_FAULTS -> {
                if (phantomKeyCount == 0 && usbDisconnectCount == 0) {
                    recommendations.add(
                        "No USB disconnects or phantom headset key events were detected in this session."
                    )
                }
                if (!accessibilityEnabled) {
                    recommendations.add(
                        "Enable the Accessibility key monitor in Android Accessibility settings to ensure headset button events are captured."
                    )
                }
            }
        }
        return recommendations
    }
}
