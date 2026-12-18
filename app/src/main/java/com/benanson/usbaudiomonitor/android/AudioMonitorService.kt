package com.benanson.usbaudiomonitor.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.benanson.usbaudiomonitor.R
import com.benanson.usbaudiomonitor.core.EventType
import com.benanson.usbaudiomonitor.core.MonitorEvent
import com.benanson.usbaudiomonitor.data.EventLogStore

class AudioMonitorService : Service() {

    companion object {
        const val ACTION_START = "com.benanson.usbaudiomonitor.action.START"
        const val ACTION_STOP = "com.benanson.usbaudiomonitor.action.STOP"
        const val NOTIFICATION_CHANNEL_ID = "usb_audio_monitor_channel"
        const val NOTIFICATION_ID = 1001

        private const val MAIN_ACTIVITY_CLASS =
            "com.benanson.usbaudiomonitor.android.MainActivity"

        fun start(context: Context) {
            val appCtx = context.applicationContext ?: context
            val intent = Intent(appCtx, AudioMonitorService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(appCtx, intent)
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext ?: context
            val intent = Intent(appCtx, AudioMonitorService::class.java).apply {
                action = ACTION_STOP
            }
            appCtx.stopService(intent)
        }

        internal fun resolvePlaybackTransition(previousCount: Int, newCount: Int): EventType? =
            when {
                previousCount == 0 && newCount > 0 -> EventType.PLAYBACK_STARTED
                previousCount > 0 && newCount == 0 -> EventType.PLAYBACK_STOPPED
                else -> null
            }

        internal fun buildAudioDeviceDetails(device: AudioDeviceInfo): String {
            val rates = device.sampleRates?.takeIf { it.isNotEmpty() }?.joinToString(",") ?: "any"
            val direction = MonitorRuntime.audioDirectionLabel(device)
            return "id=${device.id}, dir=$direction, sampleRates=$rates"
        }

        @Suppress("DEPRECATION")
        internal fun extractUsbDevice(intent: Intent?): UsbDevice? {
            if (intent == null) return null
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            } else {
                intent.getParcelableExtra(UsbManager.EXTRA_DEVICE) as? UsbDevice
            }
        }
    }

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val playbackLock = Any()

    private var isMonitoringActive = false
    private var receiverRegistered = false
    private var audioDeviceCallbackRegistered = false
    private var audioPlaybackCallbackRegistered = false
    private var logListenerRegistered = false
    private var lastPlaybackCount = 0

    private val systemEventReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val logStore = MonitorRuntime.getLogStore(this@AudioMonitorService)
            when (action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    val device = extractUsbDevice(intent)
                    logUsbBroadcast(logStore, EventType.USB_ATTACHED, device)
                }

                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val device = extractUsbDevice(intent)
                    logUsbBroadcast(logStore, EventType.USB_DETACHED, device)
                }

                AudioManager.ACTION_AUDIO_BECOMING_NOISY -> {
                    logStore.append(
                        MonitorEvent(
                            timestampMs = System.currentTimeMillis(),
                            type = EventType.BECOMING_NOISY,
                            details = "Audio becoming noisy broadcast received"
                        )
                    )
                }
            }
        }
    }

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            val logStore = MonitorRuntime.getLogStore(this@AudioMonitorService)
            for (device in addedDevices.orEmpty()) {
                val typeName = MonitorRuntime.audioDeviceTypeName(device.type)
                val deviceName = device.productName?.toString()?.takeIf { it.isNotBlank() }
                    ?: typeName
                logStore.append(
                    MonitorEvent(
                        timestampMs = System.currentTimeMillis(),
                        type = EventType.AUDIO_DEVICE_ADDED,
                        deviceName = deviceName,
                        audioDeviceType = typeName,
                        details = buildAudioDeviceDetails(device)
                    )
                )
            }
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            val logStore = MonitorRuntime.getLogStore(this@AudioMonitorService)
            for (device in removedDevices.orEmpty()) {
                val typeName = MonitorRuntime.audioDeviceTypeName(device.type)
                val deviceName = device.productName?.toString()?.takeIf { it.isNotBlank() }
                    ?: typeName
                logStore.append(
                    MonitorEvent(
                        timestampMs = System.currentTimeMillis(),
                        type = EventType.AUDIO_DEVICE_REMOVED,
                        deviceName = deviceName,
                        audioDeviceType = typeName,
                        details = buildAudioDeviceDetails(device)
                    )
                )
            }
        }
    }

    private val audioPlaybackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
            val newCount = configs?.size ?: 0
            val transitionEvent = synchronized(playbackLock) {
                val transition = resolvePlaybackTransition(lastPlaybackCount, newCount)
                lastPlaybackCount = newCount
                transition
            } ?: return

            val details = buildString {
                append("activePlaybacks=").append(newCount)
                if (!configs.isNullOrEmpty()) {
                    val usages = configs.joinToString(",") { it.audioAttributes.usage.toString() }
                    append(" usages=[").append(usages).append(']')
                }
            }

            MonitorRuntime.getLogStore(this@AudioMonitorService).append(
                MonitorEvent(
                    timestampMs = System.currentTimeMillis(),
                    type = transitionEvent,
                    details = details
                )
            )
        }
    }

    private val logListener: (List<MonitorEvent>) -> Unit = { events ->
        if (isMonitoringActive) {
            updateNotification(events.size)
        }
    }

    override fun onCreate() {
        super.onCreate()
        MonitorRuntime.init(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        MonitorRuntime.init(this)
        if (intent?.action == ACTION_STOP) {
            stopMonitoring()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val logStore = MonitorRuntime.getLogStore(this)
        startAsForeground(logStore.eventCount())
        startMonitoring(logStore)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopMonitoring()
        super.onDestroy()
    }

    private fun startMonitoring(logStore: EventLogStore) {
        if (isMonitoringActive) return
        isMonitoringActive = true

        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
                addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            }
            ContextCompat.registerReceiver(
                this,
                systemEventReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
            receiverRegistered = true
        }

        val audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (audioManager != null) {
            if (!audioDeviceCallbackRegistered) {
                audioManager.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)
                audioDeviceCallbackRegistered = true
            }
            if (!audioPlaybackCallbackRegistered) {
                synchronized(playbackLock) {
                    lastPlaybackCount = audioManager.activePlaybackConfigurations.size
                }
                audioManager.registerAudioPlaybackCallback(audioPlaybackCallback, mainHandler)
                audioPlaybackCallbackRegistered = true
            }
        }

        if (!logListenerRegistered) {
            logStore.addListener(logListener)
            logListenerRegistered = true
        }

        MonitorRuntime.isRecordingServiceRunning = true
        logStore.append(
            MonitorEvent(
                timestampMs = System.currentTimeMillis(),
                type = EventType.SERVICE_STARTED,
                details = "AudioMonitorService started"
            )
        )
    }

    private fun stopMonitoring() {
        if (receiverRegistered) {
            try {
                unregisterReceiver(systemEventReceiver)
            } catch (_: IllegalArgumentException) {
                // Already unregistered.
            }
            receiverRegistered = false
        }

        val audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (audioManager != null) {
            if (audioDeviceCallbackRegistered) {
                audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
                audioDeviceCallbackRegistered = false
            }
            if (audioPlaybackCallbackRegistered) {
                audioManager.unregisterAudioPlaybackCallback(audioPlaybackCallback)
                audioPlaybackCallbackRegistered = false
            }
        }

        val logStore = MonitorRuntime.getLogStore(this)
        if (logListenerRegistered) {
            logStore.removeListener(logListener)
            logListenerRegistered = false
        }

        if (isMonitoringActive) {
            isMonitoringActive = false
            MonitorRuntime.isRecordingServiceRunning = false
            logStore.append(
                MonitorEvent(
                    timestampMs = System.currentTimeMillis(),
                    type = EventType.SERVICE_STOPPED,
                    details = "AudioMonitorService stopped"
                )
            )
        }
    }

    private fun logUsbBroadcast(
        logStore: EventLogStore,
        eventType: EventType,
        device: UsbDevice?
    ) {
        val deviceName = device?.productName?.takeIf { it.isNotBlank() }
            ?: device?.deviceName?.takeIf { it.isNotBlank() }
        val vendorId = device?.vendorId?.let { MonitorRuntime.formatHex16(it) }
        val productId = device?.productId?.let { MonitorRuntime.formatHex16(it) }
        val details = device?.let {
            buildString {
                append("device=").append(it.deviceName)
                if (!it.manufacturerName.isNullOrBlank()) {
                    append(", manufacturer=").append(it.manufacturerName)
                }
            }
        }
        logStore.append(
            MonitorEvent(
                timestampMs = System.currentTimeMillis(),
                type = eventType,
                deviceName = deviceName,
                vendorId = vendorId,
                productId = productId,
                details = details
            )
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                "USB Audio Monitor",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Monitors USB audio devices, playback drops, and headset keys."
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun startAsForeground(eventCount: Int) {
        val notification = buildNotification(eventCount)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(eventCount: Int) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        try {
            manager.notify(NOTIFICATION_ID, buildNotification(eventCount))
        } catch (_: SecurityException) {
            // Notification permission revoked on Android 13+.
        }
    }

    private fun buildNotification(eventCount: Int): Notification {
        val contentIntent = Intent()
            .setClassName(packageName, MAIN_ACTIVITY_CLASS)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            contentIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_audio_monitor)
            .setContentTitle(getString(R.string.app_name))
            .setContentText("Monitoring active ($eventCount events logged)")
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }
}
