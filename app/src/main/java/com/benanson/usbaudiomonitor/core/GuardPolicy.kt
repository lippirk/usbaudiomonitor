package com.benanson.usbaudiomonitor.core

import java.util.Locale

/**
 * Pure deterministic key-filtering policy engine for evaluating whether an
 * incoming key event should be swallowed by the accessibility guard.
 */
object GuardPolicy {

    private val BLUETOOTH_INDICATORS = listOf(
        "bluetooth",
        "avrcp",
        "airpods",
        "buds",
        "wh-1000",
        "bose",
        "bt "
    )

    /**
     * Returns true when [deviceName] contains Bluetooth/AVRCP indicators and either
     * no non-zero USB [vendorId] is present or `"avrcp"` is explicitly in the name.
     */
    fun isLikelyBluetoothDevice(deviceName: String?, vendorId: String?): Boolean {
        if (deviceName.isNullOrBlank()) return false

        val normalized = deviceName.lowercase(Locale.ROOT)
        if ("avrcp" in normalized) return true

        val matchesBluetoothName = BLUETOOTH_INDICATORS.any { it in normalized } ||
            normalized == "bt" ||
            normalized.endsWith(" bt")

        return matchesBluetoothName && !hasNonZeroVendorId(vendorId)
    }

    /**
     * Evaluates a [KeyInputSnapshot] against [config] and returns a [GuardDecision]
     * indicating whether to block the key event and the reason code.
     */
    fun evaluate(snapshot: KeyInputSnapshot, config: GuardConfig): GuardDecision {
        if (!config.blockUsbHeadsetKeys) {
            return GuardDecision(block = false, reason = "guard_disabled")
        }

        if (config.allowBuiltInButtons && !snapshot.isExternal) {
            return GuardDecision(block = false, reason = "built_in_device")
        }

        if (config.usbOnlyMode && isLikelyBluetoothDevice(snapshot.deviceName, snapshot.vendorId)) {
            return GuardDecision(block = false, reason = "bluetooth_device_ignored")
        }

        val isHeadsetMedia = KeyCodes.isHeadsetOrMediaKey(snapshot.keyCode)
        val isVolume = KeyCodes.isVolumeKey(snapshot.keyCode)

        if (!isHeadsetMedia && !isVolume) {
            return GuardDecision(block = false, reason = "non_media_key")
        }

        if (isVolume && !config.blockVolumeKeys) {
            return GuardDecision(block = false, reason = "volume_keys_allowed")
        }

        val maxDuration = config.maxBlockPressDurationMs
        if (maxDuration != null) {
            val pressDuration = snapshot.pressDurationMs
                ?: return GuardDecision(block = false, reason = "awaiting_press_duration")
            return if (pressDuration <= maxDuration) {
                GuardDecision(block = true, reason = "micro_bounce_blocked")
            } else {
                GuardDecision(block = false, reason = "press_exceeds_bounce_threshold")
            }
        }

        return if (isVolume) {
            GuardDecision(block = true, reason = "usb_volume_key_blocked")
        } else {
            GuardDecision(block = true, reason = "usb_headset_key_blocked")
        }
    }

    private fun hasNonZeroVendorId(vendorId: String?): Boolean {
        if (vendorId.isNullOrBlank()) return false
        val normalized = vendorId.trim().lowercase(Locale.ROOT).removePrefix("0x")
        if (normalized.isEmpty()) return false
        val parsed = normalized.toIntOrNull(16)
        return if (parsed != null) {
            parsed != 0
        } else {
            normalized.any { it != '0' }
        }
    }
}
