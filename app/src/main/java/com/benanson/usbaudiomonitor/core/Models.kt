package com.benanson.usbaudiomonitor.core

enum class EventType {
    USB_ATTACHED,
    USB_DETACHED,
    AUDIO_DEVICE_ADDED,
    AUDIO_DEVICE_REMOVED,
    BECOMING_NOISY,
    PLAYBACK_STARTED,
    PLAYBACK_STOPPED,
    KEY_EVENT,
    USER_MARKER,
    SERVICE_STARTED,
    SERVICE_STOPPED,
    ACCESSIBILITY_CONNECTED,
    ACCESSIBILITY_DISCONNECTED
}

enum class FaultClass {
    NO_FAULTS,
    TRRS_PHANTOM_BUTTONS,
    USB_PORT_DROPOUT,
    UNEXPLAINED_PLAYBACK_DROP,
    MIXED_HARDWARE_FAULT
}

enum class KeyAction {
    DOWN,
    UP
}

object KeyCodes {
    const val KEYCODE_VOLUME_UP = 24
    const val KEYCODE_VOLUME_DOWN = 25
    const val KEYCODE_HEADSETHOOK = 79
    const val KEYCODE_MEDIA_PLAY_PAUSE = 85
    const val KEYCODE_MEDIA_STOP = 86
    const val KEYCODE_MEDIA_NEXT = 87
    const val KEYCODE_MEDIA_PREVIOUS = 88
    const val KEYCODE_MEDIA_PLAY = 126
    const val KEYCODE_MEDIA_PAUSE = 127
    const val KEYCODE_VOICE_ASSIST = 231

    val HEADSET_AND_MEDIA_KEYS: Set<Int> = setOf(
        KEYCODE_HEADSETHOOK,
        KEYCODE_MEDIA_PLAY_PAUSE,
        KEYCODE_MEDIA_STOP,
        KEYCODE_MEDIA_NEXT,
        KEYCODE_MEDIA_PREVIOUS,
        KEYCODE_MEDIA_PLAY,
        KEYCODE_MEDIA_PAUSE,
        KEYCODE_VOICE_ASSIST
    )

    val VOLUME_KEYS: Set<Int> = setOf(
        KEYCODE_VOLUME_UP,
        KEYCODE_VOLUME_DOWN
    )

    val MONITORED_KEYS: Set<Int> = HEADSET_AND_MEDIA_KEYS + VOLUME_KEYS

    fun isHeadsetOrMediaKey(keyCode: Int): Boolean = keyCode in HEADSET_AND_MEDIA_KEYS

    fun isVolumeKey(keyCode: Int): Boolean = keyCode in VOLUME_KEYS

    fun isMonitoredKey(keyCode: Int): Boolean = keyCode in MONITORED_KEYS

    fun nameOf(keyCode: Int): String = when (keyCode) {
        KEYCODE_VOLUME_UP -> "KEYCODE_VOLUME_UP"
        KEYCODE_VOLUME_DOWN -> "KEYCODE_VOLUME_DOWN"
        KEYCODE_HEADSETHOOK -> "KEYCODE_HEADSETHOOK"
        KEYCODE_MEDIA_PLAY_PAUSE -> "KEYCODE_MEDIA_PLAY_PAUSE"
        KEYCODE_MEDIA_STOP -> "KEYCODE_MEDIA_STOP"
        KEYCODE_MEDIA_NEXT -> "KEYCODE_MEDIA_NEXT"
        KEYCODE_MEDIA_PREVIOUS -> "KEYCODE_MEDIA_PREVIOUS"
        KEYCODE_MEDIA_PLAY -> "KEYCODE_MEDIA_PLAY"
        KEYCODE_MEDIA_PAUSE -> "KEYCODE_MEDIA_PAUSE"
        KEYCODE_VOICE_ASSIST -> "KEYCODE_VOICE_ASSIST"
        else -> "KEYCODE_$keyCode"
    }
}

data class MonitorEvent(
    val timestampMs: Long,
    val type: EventType,
    val deviceName: String? = null,
    val vendorId: String? = null,
    val productId: String? = null,
    val audioDeviceType: String? = null,
    val keyCode: Int? = null,
    val keyCodeName: String? = null,
    val keyAction: KeyAction? = null,
    val scanCode: Int? = null,
    val downTimeMs: Long? = null,
    val eventTimeMs: Long? = null,
    val pressDurationMs: Long? = null,
    val repeatCount: Int? = null,
    val isExternal: Boolean? = null,
    val blocked: Boolean = false,
    val blockReason: String? = null,
    val details: String? = null
)

data class KeyInputSnapshot(
    val keyCode: Int,
    val keyCodeName: String = KeyCodes.nameOf(keyCode),
    val action: KeyAction,
    val scanCode: Int = 0,
    val downTimeMs: Long = 0L,
    val eventTimeMs: Long = 0L,
    val pressDurationMs: Long? = null,
    val repeatCount: Int = 0,
    val deviceName: String? = null,
    val vendorId: String? = null,
    val productId: String? = null,
    val isExternal: Boolean = false
)

data class GuardConfig(
    val blockUsbHeadsetKeys: Boolean = false,
    val allowBuiltInButtons: Boolean = true,
    val blockVolumeKeys: Boolean = false,
    val usbOnlyMode: Boolean = true,
    val maxBlockPressDurationMs: Long? = null
)

data class GuardDecision(
    val block: Boolean,
    val reason: String
)

data class BounceCluster(
    val startTimestampMs: Long,
    val endTimestampMs: Long,
    val eventCount: Int,
    val keyCodes: List<Int>,
    val deviceName: String?
)

data class DiagnosisReport(
    val faultClass: FaultClass,
    val confidence: Double,
    val totalEvents: Int,
    val usbDisconnectCount: Int,
    val usbCorrelatedNoisyCount: Int,
    val usbCorrelatedStopCount: Int,
    val phantomKeyCount: Int,
    val blockedKeyCount: Int,
    val keyCorrelatedStopCount: Int,
    val unexplainedNoisyCount: Int,
    val unexplainedStopCount: Int,
    val bounceClusterCount: Int,
    val bounceClusters: List<BounceCluster>,
    val shortBouncePressCount: Int,
    val suspiciousDevices: List<String>,
    val recommendations: List<String>
)
