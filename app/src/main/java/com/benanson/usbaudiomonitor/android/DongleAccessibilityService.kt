package com.benanson.usbaudiomonitor.android

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.benanson.usbaudiomonitor.core.EventType
import com.benanson.usbaudiomonitor.core.GuardPolicy
import com.benanson.usbaudiomonitor.core.KeyAction
import com.benanson.usbaudiomonitor.core.KeyCodes
import com.benanson.usbaudiomonitor.core.KeyInputSnapshot
import com.benanson.usbaudiomonitor.core.MonitorEvent
import java.util.Locale

class DongleAccessibilityService : AccessibilityService() {

    @Volatile
    private var disconnectLogged = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        MonitorRuntime.init(this)
        disconnectLogged = false
        MonitorRuntime.isAccessibilityServiceConnected = true
        MonitorRuntime.getLogStore(this).append(
            MonitorEvent(
                timestampMs = System.currentTimeMillis(),
                type = EventType.ACCESSIBILITY_CONNECTED,
                details = "DongleAccessibilityService connected"
            )
        )
    }

    override fun onUnbind(intent: Intent?): Boolean {
        markDisconnected("DongleAccessibilityService unbound")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        markDisconnected("DongleAccessibilityService destroyed")
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // No-op: only raw hardware key events are monitored.
    }

    override fun onInterrupt() {
        // No-op.
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        if (!KeyCodes.isMonitoredKey(keyCode)) {
            return false
        }

        val action = mapKeyAction(event.action) ?: return false
        val keyCodeName = KeyCodes.nameOf(keyCode)
        val scanCode = event.scanCode
        val downTimeMs = event.downTime
        val eventTimeMs = event.eventTime
        val pressDurationMs = computePressDurationMs(action, downTimeMs, eventTimeMs)
        val repeatCount = event.repeatCount
        val device = event.device
        val deviceName = device?.name
        val vendorId = formatOptionalHex16(device?.vendorId)
        val productId = formatOptionalHex16(device?.productId)
        val isExternal = device?.isExternal ?: false

        val snapshot = KeyInputSnapshot(
            keyCode = keyCode,
            keyCodeName = keyCodeName,
            action = action,
            scanCode = scanCode,
            downTimeMs = downTimeMs,
            eventTimeMs = eventTimeMs,
            pressDurationMs = pressDurationMs,
            repeatCount = repeatCount,
            deviceName = deviceName,
            vendorId = vendorId,
            productId = productId,
            isExternal = isExternal
        )

        return evaluateAndRecordSnapshot(this, snapshot)
    }

    internal fun evaluateAndRecordSnapshot(
        context: Context,
        snapshot: KeyInputSnapshot,
        timestampMs: Long = System.currentTimeMillis()
    ): Boolean {
        val decision = GuardPolicy.evaluate(snapshot, MonitorRuntime.getGuardConfig(context))
        MonitorRuntime.getLogStore(context).append(
            MonitorEvent(
                timestampMs = timestampMs,
                type = EventType.KEY_EVENT,
                deviceName = snapshot.deviceName,
                vendorId = snapshot.vendorId,
                productId = snapshot.productId,
                keyCode = snapshot.keyCode,
                keyCodeName = snapshot.keyCodeName,
                keyAction = snapshot.action,
                scanCode = snapshot.scanCode,
                downTimeMs = snapshot.downTimeMs,
                eventTimeMs = snapshot.eventTimeMs,
                pressDurationMs = snapshot.pressDurationMs,
                repeatCount = snapshot.repeatCount,
                isExternal = snapshot.isExternal,
                blocked = decision.block,
                blockReason = decision.reason
            )
        )
        return decision.block
    }

    private fun markDisconnected(details: String) {
        if (disconnectLogged) return
        disconnectLogged = true
        MonitorRuntime.init(this)
        MonitorRuntime.isAccessibilityServiceConnected = false
        MonitorRuntime.getLogStore(this).append(
            MonitorEvent(
                timestampMs = System.currentTimeMillis(),
                type = EventType.ACCESSIBILITY_DISCONNECTED,
                details = details
            )
        )
    }

    internal companion object {
        internal fun mapKeyAction(androidAction: Int): KeyAction? = when (androidAction) {
            KeyEvent.ACTION_DOWN -> KeyAction.DOWN
            KeyEvent.ACTION_UP -> KeyAction.UP
            else -> null
        }

        internal fun computePressDurationMs(
            action: KeyAction,
            downTimeMs: Long,
            eventTimeMs: Long
        ): Long? = if (action == KeyAction.UP && downTimeMs > 0L) {
            (eventTimeMs - downTimeMs).coerceAtLeast(0L)
        } else {
            null
        }

        internal fun formatOptionalHex16(value: Int?): String? =
            value?.takeIf { it != 0 }?.let { String.format(Locale.US, "0x%04x", it) }
    }
}
