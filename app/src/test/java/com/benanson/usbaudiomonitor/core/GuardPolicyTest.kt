package com.benanson.usbaudiomonitor.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardPolicyTest {

    private fun usbSnapshot(
        keyCode: Int = KeyCodes.KEYCODE_HEADSETHOOK,
        action: KeyAction = KeyAction.UP,
        pressDurationMs: Long? = 18L,
        deviceName: String? = "USB-C to 3.5mm Adapter",
        vendorId: String? = "0x18d1",
        productId: String? = "0x5034",
        isExternal: Boolean = true
    ): KeyInputSnapshot = KeyInputSnapshot(
        keyCode = keyCode,
        action = action,
        pressDurationMs = pressDurationMs,
        deviceName = deviceName,
        vendorId = vendorId,
        productId = productId,
        isExternal = isExternal
    )

    @Test
    fun evaluate_whenGuardDisabled_allowsAllKeysWithGuardDisabledReason() {
        val disabledConfig = GuardConfig(
            blockUsbHeadsetKeys = false,
            allowBuiltInButtons = false,
            blockVolumeKeys = true,
            usbOnlyMode = false
        )

        val headsetDecision = GuardPolicy.evaluate(
            usbSnapshot(keyCode = KeyCodes.KEYCODE_HEADSETHOOK),
            disabledConfig
        )
        val volumeDecision = GuardPolicy.evaluate(
            usbSnapshot(keyCode = KeyCodes.KEYCODE_VOLUME_UP),
            disabledConfig
        )
        val builtInDecision = GuardPolicy.evaluate(
            usbSnapshot(keyCode = KeyCodes.KEYCODE_MEDIA_NEXT, isExternal = false),
            disabledConfig
        )

        assertEquals(GuardDecision(block = false, reason = "guard_disabled"), headsetDecision)
        assertEquals(GuardDecision(block = false, reason = "guard_disabled"), volumeDecision)
        assertEquals(GuardDecision(block = false, reason = "guard_disabled"), builtInDecision)
    }

    @Test
    fun evaluate_builtInDevice_respectsAllowBuiltInButtonsFlag() {
        val builtInHeadset = usbSnapshot(
            keyCode = KeyCodes.KEYCODE_HEADSETHOOK,
            deviceName = "gpio-keys",
            vendorId = null,
            productId = null,
            isExternal = false
        )
        val builtInVolume = usbSnapshot(
            keyCode = KeyCodes.KEYCODE_VOLUME_UP,
            deviceName = "gpio-keys",
            vendorId = null,
            productId = null,
            isExternal = false
        )

        val allowBuiltInConfig = GuardConfig(
            blockUsbHeadsetKeys = true,
            allowBuiltInButtons = true,
            blockVolumeKeys = true
        )
        assertEquals(
            GuardDecision(block = false, reason = "built_in_device"),
            GuardPolicy.evaluate(builtInHeadset, allowBuiltInConfig)
        )
        assertEquals(
            GuardDecision(block = false, reason = "built_in_device"),
            GuardPolicy.evaluate(builtInVolume, allowBuiltInConfig)
        )

        val blockBuiltInConfig = GuardConfig(
            blockUsbHeadsetKeys = true,
            allowBuiltInButtons = false,
            blockVolumeKeys = false
        )
        assertEquals(
            GuardDecision(block = true, reason = "usb_headset_key_blocked"),
            GuardPolicy.evaluate(builtInHeadset, blockBuiltInConfig)
        )
        assertEquals(
            GuardDecision(block = false, reason = "volume_keys_allowed"),
            GuardPolicy.evaluate(builtInVolume, blockBuiltInConfig)
        )
    }

    @Test
    fun evaluate_bluetoothDevice_ignoredInUsbOnlyModeAndBlockedWhenUsbOnlyDisabled() {
        val btSnapshot = usbSnapshot(
            keyCode = KeyCodes.KEYCODE_MEDIA_PLAY_PAUSE,
            deviceName = "AirPods Pro",
            vendorId = null,
            isExternal = true
        )

        val usbOnlyConfig = GuardConfig(
            blockUsbHeadsetKeys = true,
            usbOnlyMode = true
        )
        assertEquals(
            GuardDecision(block = false, reason = "bluetooth_device_ignored"),
            GuardPolicy.evaluate(btSnapshot, usbOnlyConfig)
        )

        val blockAllExternalConfig = GuardConfig(
            blockUsbHeadsetKeys = true,
            usbOnlyMode = false
        )
        assertEquals(
            GuardDecision(block = true, reason = "usb_headset_key_blocked"),
            GuardPolicy.evaluate(btSnapshot, blockAllExternalConfig)
        )
    }

    @Test
    fun isLikelyBluetoothDevice_detectsIndicatorsAndRespectsUsbVendorId() {
        assertTrue(GuardPolicy.isLikelyBluetoothDevice("Bluetooth Audio", null))
        assertTrue(GuardPolicy.isLikelyBluetoothDevice("AVRCP Media Controller", null))
        assertTrue(GuardPolicy.isLikelyBluetoothDevice("AVRCP Device", "0x18d1"))
        assertTrue(GuardPolicy.isLikelyBluetoothDevice("My AirPods Max", "0x0000"))
        assertTrue(GuardPolicy.isLikelyBluetoothDevice("Galaxy Buds2 Pro", "0"))
        assertTrue(GuardPolicy.isLikelyBluetoothDevice("Sony WH-1000XM5", ""))
        assertTrue(GuardPolicy.isLikelyBluetoothDevice("Bose QC45", "   "))
        assertTrue(GuardPolicy.isLikelyBluetoothDevice("JBL BT Headset", "0x0"))
        assertTrue(GuardPolicy.isLikelyBluetoothDevice("Sony BT", null))
        assertTrue(GuardPolicy.isLikelyBluetoothDevice("BT", null))

        assertFalse(GuardPolicy.isLikelyBluetoothDevice(null, null))
        assertFalse(GuardPolicy.isLikelyBluetoothDevice("   ", null))
        assertFalse(GuardPolicy.isLikelyBluetoothDevice("USB-C to 3.5mm Adapter", null))
        assertFalse(GuardPolicy.isLikelyBluetoothDevice("USB-C to 3.5mm Adapter", "0x18d1"))
        assertFalse(GuardPolicy.isLikelyBluetoothDevice("Bluetooth USB Receiver", "0x0a12"))
        assertFalse(GuardPolicy.isLikelyBluetoothDevice("Bose USB DAC", "0x05a7"))
        assertFalse(GuardPolicy.isLikelyBluetoothDevice("USB Button Controller", null))
    }

    @Test
    fun evaluate_allHeadsetAndMediaKeysBlockedWhenEnabled() {
        val config = GuardConfig(
            blockUsbHeadsetKeys = true,
            allowBuiltInButtons = true,
            blockVolumeKeys = false,
            usbOnlyMode = true
        )

        for (keyCode in KeyCodes.HEADSET_AND_MEDIA_KEYS) {
            val decision = GuardPolicy.evaluate(usbSnapshot(keyCode = keyCode), config)
            assertEquals(
                "Expected keyCode=${KeyCodes.nameOf(keyCode)} to be blocked",
                GuardDecision(block = true, reason = "usb_headset_key_blocked"),
                decision
            )
        }
    }

    @Test
    fun evaluate_volumeKeysAllowedOrBlockedPerBlockVolumeKeysFlag() {
        val allowVolumeConfig = GuardConfig(
            blockUsbHeadsetKeys = true,
            allowBuiltInButtons = true,
            blockVolumeKeys = false,
            usbOnlyMode = true
        )
        val blockVolumeConfig = allowVolumeConfig.copy(blockVolumeKeys = true)

        for (keyCode in KeyCodes.VOLUME_KEYS) {
            assertEquals(
                GuardDecision(block = false, reason = "volume_keys_allowed"),
                GuardPolicy.evaluate(usbSnapshot(keyCode = keyCode), allowVolumeConfig)
            )
            assertEquals(
                GuardDecision(block = true, reason = "usb_volume_key_blocked"),
                GuardPolicy.evaluate(usbSnapshot(keyCode = keyCode), blockVolumeConfig)
            )
        }
    }

    @Test
    fun evaluate_nonMediaKeysAreAlwaysAllowed() {
        val strictConfig = GuardConfig(
            blockUsbHeadsetKeys = true,
            allowBuiltInButtons = false,
            blockVolumeKeys = true,
            usbOnlyMode = false
        )

        // KEYCODE_A = 29, KEYCODE_HOME = 3, KEYCODE_BACK = 4
        val nonMediaCodes = listOf(29, 3, 4, 66)
        for (keyCode in nonMediaCodes) {
            val decision = GuardPolicy.evaluate(usbSnapshot(keyCode = keyCode), strictConfig)
            assertEquals(
                GuardDecision(block = false, reason = "non_media_key"),
                decision
            )
        }
    }

    @Test
    fun evaluate_microBounceThresholdMode_checksBoundariesAndNullDuration() {
        val threshold = 45L
        val bounceConfig = GuardConfig(
            blockUsbHeadsetKeys = true,
            allowBuiltInButtons = true,
            blockVolumeKeys = true,
            usbOnlyMode = true,
            maxBlockPressDurationMs = threshold
        )

        // Null pressDuration (e.g. ACTION_DOWN before UP) awaits duration
        assertEquals(
            GuardDecision(block = false, reason = "awaiting_press_duration"),
            GuardPolicy.evaluate(
                usbSnapshot(
                    keyCode = KeyCodes.KEYCODE_HEADSETHOOK,
                    action = KeyAction.DOWN,
                    pressDurationMs = null
                ),
                bounceConfig
            )
        )

        // Below threshold -> blocked
        assertEquals(
            GuardDecision(block = true, reason = "micro_bounce_blocked"),
            GuardPolicy.evaluate(
                usbSnapshot(
                    keyCode = KeyCodes.KEYCODE_HEADSETHOOK,
                    pressDurationMs = 0L
                ),
                bounceConfig
            )
        )

        // Exactly at threshold -> blocked (<= threshold)
        assertEquals(
            GuardDecision(block = true, reason = "micro_bounce_blocked"),
            GuardPolicy.evaluate(
                usbSnapshot(
                    keyCode = KeyCodes.KEYCODE_VOLUME_DOWN,
                    pressDurationMs = threshold
                ),
                bounceConfig
            )
        )

        // Just above threshold -> allowed (> threshold)
        assertEquals(
            GuardDecision(block = false, reason = "press_exceeds_bounce_threshold"),
            GuardPolicy.evaluate(
                usbSnapshot(
                    keyCode = KeyCodes.KEYCODE_MEDIA_NEXT,
                    pressDurationMs = threshold + 1L
                ),
                bounceConfig
            )
        )
    }

    @Test
    fun evaluate_contractC003Scenario() {
        val config = GuardConfig(
            blockUsbHeadsetKeys = true,
            allowBuiltInButtons = true,
            blockVolumeKeys = false
        )

        // (a) external USB KEYCODE_HEADSETHOOK -> BLOCK
        val a = GuardPolicy.evaluate(
            usbSnapshot(keyCode = KeyCodes.KEYCODE_HEADSETHOOK, isExternal = true),
            config
        )
        assertTrue(a.block)
        assertEquals("usb_headset_key_blocked", a.reason)

        // (b) external USB KEYCODE_MEDIA_NEXT -> BLOCK
        val b = GuardPolicy.evaluate(
            usbSnapshot(keyCode = KeyCodes.KEYCODE_MEDIA_NEXT, isExternal = true),
            config
        )
        assertTrue(b.block)
        assertEquals("usb_headset_key_blocked", b.reason)

        // (c) built-in phone KEYCODE_VOLUME_UP -> ALLOW
        val c = GuardPolicy.evaluate(
            usbSnapshot(
                keyCode = KeyCodes.KEYCODE_VOLUME_UP,
                deviceName = "gpio-keys",
                vendorId = null,
                isExternal = false
            ),
            config
        )
        assertFalse(c.block)
        assertEquals("built_in_device", c.reason)

        // (d) external USB KEYCODE_VOLUME_UP -> ALLOW
        val d = GuardPolicy.evaluate(
            usbSnapshot(keyCode = KeyCodes.KEYCODE_VOLUME_UP, isExternal = true),
            config
        )
        assertFalse(d.block)
        assertEquals("volume_keys_allowed", d.reason)

        // (e) external USB KEYCODE_HEADSETHOOK when blockUsbHeadsetKeys = false -> ALLOW
        val e = GuardPolicy.evaluate(
            usbSnapshot(keyCode = KeyCodes.KEYCODE_HEADSETHOOK, isExternal = true),
            config.copy(blockUsbHeadsetKeys = false)
        )
        assertFalse(e.block)
        assertEquals("guard_disabled", e.reason)
    }
}
