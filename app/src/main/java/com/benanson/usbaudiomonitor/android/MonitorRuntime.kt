package com.benanson.usbaudiomonitor.android

import android.content.Context
import android.content.SharedPreferences
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.provider.Settings
import androidx.annotation.VisibleForTesting
import com.benanson.usbaudiomonitor.core.GuardConfig
import com.benanson.usbaudiomonitor.data.EventLogStore
import java.io.File
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

data class ConnectedDeviceInfo(
    val kind: String,
    val name: String,
    val details: String
)

object MonitorRuntime {

    const val PREFS_NAME = "usb_audio_monitor_prefs"
    const val LOGS_DIR_NAME = "logs"
    const val LOG_FILE_NAME = "usb_audio_events.jsonl"
    const val EXPORT_FILE_NAME = "usb_audio_report.txt"

    private const val KEY_BLOCK_USB_HEADSET_KEYS = "block_usb_headset_keys"
    private const val KEY_ALLOW_BUILT_IN_BUTTONS = "allow_built_in_buttons"
    private const val KEY_BLOCK_VOLUME_KEYS = "block_volume_keys"
    private const val KEY_USB_ONLY_MODE = "usb_only_mode"
    private const val KEY_MAX_BLOCK_PRESS_DURATION_MS = "max_block_press_duration_ms"

    private val lock = Any()
    private val stateListeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    private var logStore: EventLogStore? = null

    @Volatile
    private var guardConfig: GuardConfig = GuardConfig()

    @Volatile
    var isRecordingServiceRunning: Boolean = false
        set(value) {
            field = value
            notifyStateChanged()
        }

    @Volatile
    var isAccessibilityServiceConnected: Boolean = false
        set(value) {
            field = value
            notifyStateChanged()
        }

    fun init(context: Context) {
        if (logStore != null) return
        val appCtx = context.applicationContext ?: context
        synchronized(lock) {
            if (logStore != null) return
            val logsDir = File(appCtx.filesDir, LOGS_DIR_NAME)
            val logFile = File(logsDir, LOG_FILE_NAME)
            val store = EventLogStore(logFile)
            guardConfig = readGuardConfig(appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))
            logStore = store
        }
    }

    fun getLogStore(context: Context): EventLogStore {
        init(context)
        return checkNotNull(logStore) { "MonitorRuntime failed to initialize EventLogStore" }
    }

    fun getGuardConfig(context: Context): GuardConfig {
        init(context)
        return guardConfig
    }

    fun updateGuardConfig(context: Context, config: GuardConfig) {
        init(context)
        val appCtx = context.applicationContext ?: context
        synchronized(lock) {
            guardConfig = config
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            writeGuardConfig(prefs, config)
        }
        notifyStateChanged()
    }

    fun isAccessibilityEnabledInSettings(context: Context): Boolean {
        if (isAccessibilityServiceConnected) return true
        val appCtx = context.applicationContext ?: context
        val enabledServices = try {
            Settings.Secure.getString(
                appCtx.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
        } catch (_: SecurityException) {
            null
        }
        if (enabledServices.isNullOrBlank()) return false

        val simpleName = DongleAccessibilityService::class.java.simpleName
        val className = DongleAccessibilityService::class.java.name
        val pkg = appCtx.packageName
        val fullComponent = "$pkg/$className"
        val shortComponent = "$pkg/.$simpleName"

        return enabledServices.split(':').any { entry ->
            val trimmed = entry.trim()
            trimmed.equals(fullComponent, ignoreCase = true) ||
                trimmed.equals(shortComponent, ignoreCase = true) ||
                trimmed.contains(simpleName)
        }
    }

    fun snapshotConnectedDevices(context: Context): List<ConnectedDeviceInfo> {
        val appCtx = context.applicationContext ?: context
        val result = ArrayList<ConnectedDeviceInfo>()

        val usbManager = appCtx.getSystemService(Context.USB_SERVICE) as? UsbManager
        val usbDevices = try {
            usbManager?.deviceList?.values.orEmpty().sortedBy { it.deviceName }
        } catch (_: SecurityException) {
            emptyList<UsbDevice>()
        }
        for (device in usbDevices) {
            val vidHex = formatHex16(device.vendorId)
            val pidHex = formatHex16(device.productId)
            val vidPidPair = formatVidPidPair(device.vendorId, device.productId)
            val name = device.productName?.takeIf { it.isNotBlank() }
                ?: device.deviceName.takeIf { it.isNotBlank() }
                ?: "USB Device"
            val details = buildString {
                append("VID:PID ").append(vidPidPair)
                append(" (").append(vidHex).append(" / ").append(pidHex).append(')')
                if (!device.manufacturerName.isNullOrBlank()) {
                    append(" • ").append(device.manufacturerName)
                }
                if (device.deviceName.isNotBlank()) {
                    append(" • ").append(device.deviceName)
                }
            }
            result.add(
                ConnectedDeviceInfo(
                    kind = "USB",
                    name = name,
                    details = details
                )
            )
        }

        val audioManager = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val audioDevices = try {
            audioManager?.getDevices(AudioManager.GET_DEVICES_ALL).orEmpty()
        } catch (_: SecurityException) {
            emptyArray()
        }
        for (device in audioDevices) {
            val typeName = audioDeviceTypeName(device.type)
            val direction = audioDirectionLabel(device)
            val name = device.productName?.toString()?.takeIf { it.isNotBlank() } ?: typeName
            val rates = device.sampleRates?.takeIf { it.isNotEmpty() }?.joinToString(",") ?: "any"
            val details = "type=$typeName id=${device.id} dir=$direction rates=$rates"
            result.add(
                ConnectedDeviceInfo(
                    kind = "AUDIO",
                    name = name,
                    details = details
                )
            )
        }

        return result
    }

    fun addStateListener(listener: () -> Unit) {
        stateListeners.addIfAbsent(listener)
    }

    fun removeStateListener(listener: () -> Unit) {
        stateListeners.remove(listener)
    }

    fun notifyStateChanged() {
        for (listener in stateListeners) {
            listener()
        }
    }

    fun audioDeviceTypeName(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_UNKNOWN -> "TYPE_UNKNOWN"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "TYPE_BUILTIN_EARPIECE"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "TYPE_BUILTIN_SPEAKER"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "TYPE_WIRED_HEADSET"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "TYPE_WIRED_HEADPHONES"
        AudioDeviceInfo.TYPE_LINE_ANALOG -> "TYPE_LINE_ANALOG"
        AudioDeviceInfo.TYPE_LINE_DIGITAL -> "TYPE_LINE_DIGITAL"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "TYPE_BLUETOOTH_SCO"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "TYPE_BLUETOOTH_A2DP"
        AudioDeviceInfo.TYPE_HDMI -> "TYPE_HDMI"
        AudioDeviceInfo.TYPE_HDMI_ARC -> "TYPE_HDMI_ARC"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "TYPE_USB_DEVICE"
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> "TYPE_USB_ACCESSORY"
        AudioDeviceInfo.TYPE_DOCK -> "TYPE_DOCK"
        AudioDeviceInfo.TYPE_FM -> "TYPE_FM"
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "TYPE_BUILTIN_MIC"
        AudioDeviceInfo.TYPE_FM_TUNER -> "TYPE_FM_TUNER"
        AudioDeviceInfo.TYPE_TV_TUNER -> "TYPE_TV_TUNER"
        AudioDeviceInfo.TYPE_TELEPHONY -> "TYPE_TELEPHONY"
        AudioDeviceInfo.TYPE_AUX_LINE -> "TYPE_AUX_LINE"
        AudioDeviceInfo.TYPE_IP -> "TYPE_IP"
        AudioDeviceInfo.TYPE_BUS -> "TYPE_BUS"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "TYPE_USB_HEADSET"
        AudioDeviceInfo.TYPE_HEARING_AID -> "TYPE_HEARING_AID"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> "TYPE_BUILTIN_SPEAKER_SAFE"
        AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> "TYPE_REMOTE_SUBMIX"
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "TYPE_BLE_HEADSET"
        AudioDeviceInfo.TYPE_BLE_SPEAKER -> "TYPE_BLE_SPEAKER"
        AudioDeviceInfo.TYPE_HDMI_EARC -> "TYPE_HDMI_EARC"
        AudioDeviceInfo.TYPE_BLE_BROADCAST -> "TYPE_BLE_BROADCAST"
        AudioDeviceInfo.TYPE_DOCK_ANALOG -> "TYPE_DOCK_ANALOG"
        else -> "TYPE_UNKNOWN($type)"
    }

    internal fun formatHex16(value: Int): String =
        String.format(Locale.US, "0x%04x", value and 0xFFFF)

    internal fun formatVidPidPair(vendorId: Int, productId: Int): String =
        String.format(Locale.US, "%04x:%04x", vendorId and 0xFFFF, productId and 0xFFFF)

    internal fun audioDirectionLabel(device: AudioDeviceInfo): String = buildString {
        if (device.isSink) append("OUT")
        if (device.isSource) {
            if (isNotEmpty()) append('/')
            append("IN")
        }
        if (isEmpty()) append("UNKNOWN")
    }

    private fun readGuardConfig(prefs: SharedPreferences): GuardConfig {
        val defaults = GuardConfig()
        val maxDuration = if (prefs.contains(KEY_MAX_BLOCK_PRESS_DURATION_MS)) {
            prefs.getLong(KEY_MAX_BLOCK_PRESS_DURATION_MS, 0L)
        } else {
            null
        }
        return GuardConfig(
            blockUsbHeadsetKeys = prefs.getBoolean(
                KEY_BLOCK_USB_HEADSET_KEYS,
                defaults.blockUsbHeadsetKeys
            ),
            allowBuiltInButtons = prefs.getBoolean(
                KEY_ALLOW_BUILT_IN_BUTTONS,
                defaults.allowBuiltInButtons
            ),
            blockVolumeKeys = prefs.getBoolean(
                KEY_BLOCK_VOLUME_KEYS,
                defaults.blockVolumeKeys
            ),
            usbOnlyMode = prefs.getBoolean(
                KEY_USB_ONLY_MODE,
                defaults.usbOnlyMode
            ),
            maxBlockPressDurationMs = maxDuration
        )
    }

    private fun writeGuardConfig(prefs: SharedPreferences, config: GuardConfig) {
        prefs.edit().apply {
            putBoolean(KEY_BLOCK_USB_HEADSET_KEYS, config.blockUsbHeadsetKeys)
            putBoolean(KEY_ALLOW_BUILT_IN_BUTTONS, config.allowBuiltInButtons)
            putBoolean(KEY_BLOCK_VOLUME_KEYS, config.blockVolumeKeys)
            putBoolean(KEY_USB_ONLY_MODE, config.usbOnlyMode)
            if (config.maxBlockPressDurationMs != null) {
                putLong(KEY_MAX_BLOCK_PRESS_DURATION_MS, config.maxBlockPressDurationMs)
            } else {
                remove(KEY_MAX_BLOCK_PRESS_DURATION_MS)
            }
            apply()
        }
    }

    @VisibleForTesting
    internal fun resetForTest() {
        synchronized(lock) {
            logStore = null
            guardConfig = GuardConfig()
            stateListeners.clear()
        }
        // Reset backing flags without firing listeners cleared above.
        isRecordingServiceRunning = false
        isAccessibilityServiceConnected = false
    }
}
