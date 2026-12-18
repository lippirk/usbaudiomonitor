package com.benanson.usbaudiomonitor.android

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.media.AudioDeviceInfo
import android.view.KeyEvent
import com.benanson.usbaudiomonitor.core.EventType
import com.benanson.usbaudiomonitor.core.GuardConfig
import com.benanson.usbaudiomonitor.core.KeyAction
import com.benanson.usbaudiomonitor.core.KeyCodes
import com.benanson.usbaudiomonitor.core.KeyInputSnapshot
import com.benanson.usbaudiomonitor.core.MonitorEvent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class MonitorRuntimeAndServicesTest {

    private lateinit var tempDir: File
    private lateinit var fakeContext: FakeAppContext

    @Before
    fun setUp() {
        MonitorRuntime.resetForTest()
        tempDir = Files.createTempDirectory("monitor-runtime-test").toFile()
        fakeContext = FakeAppContext(tempDir)
    }

    @After
    fun tearDown() {
        MonitorRuntime.resetForTest()
        tempDir.deleteRecursively()
    }

    @Test
    fun constantsMatchContract() {
        assertEquals("usb_audio_monitor_prefs", MonitorRuntime.PREFS_NAME)
        assertEquals("logs", MonitorRuntime.LOGS_DIR_NAME)
        assertEquals("usb_audio_events.jsonl", MonitorRuntime.LOG_FILE_NAME)
        assertEquals("usb_audio_report.txt", MonitorRuntime.EXPORT_FILE_NAME)

        assertEquals("com.benanson.usbaudiomonitor.action.START", AudioMonitorService.ACTION_START)
        assertEquals("com.benanson.usbaudiomonitor.action.STOP", AudioMonitorService.ACTION_STOP)
        assertEquals("usb_audio_monitor_channel", AudioMonitorService.NOTIFICATION_CHANNEL_ID)
        assertEquals(1001, AudioMonitorService.NOTIFICATION_ID)
    }

    @Test
    fun initCreatesLogStoreUnderFilesDirLogsAndDefaultsBlockDisabled() {
        val store = MonitorRuntime.getLogStore(fakeContext)
        val expectedFile = File(File(tempDir, "logs"), "usb_audio_events.jsonl")
        assertEquals(expectedFile.absolutePath, store.logFile.absolutePath)

        val defaultConfig = MonitorRuntime.getGuardConfig(fakeContext)
        assertFalse(defaultConfig.blockUsbHeadsetKeys)
        assertTrue(defaultConfig.allowBuiltInButtons)
        assertFalse(defaultConfig.blockVolumeKeys)
        assertTrue(defaultConfig.usbOnlyMode)
        assertNull(defaultConfig.maxBlockPressDurationMs)

        // Idempotent across repeated calls.
        assertSame(store, MonitorRuntime.getLogStore(fakeContext))
    }

    @Test
    fun concurrentInitReturnsSingleLogStoreInstance() {
        val pool = Executors.newFixedThreadPool(6)
        try {
            val tasks = (1..12).map {
                Callable { MonitorRuntime.getLogStore(fakeContext) }
            }
            val stores = pool.invokeAll(tasks).map { it.get() }
            val first = stores.first()
            assertTrue(stores.all { it === first })
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun updateGuardConfigPersistsAcrossResetAndNotifiesListeners() {
        val notifications = AtomicInteger(0)
        val listener: () -> Unit = { notifications.incrementAndGet() }
        MonitorRuntime.addStateListener(listener)
        MonitorRuntime.addStateListener(listener) // duplicate ignored

        val updated = GuardConfig(
            blockUsbHeadsetKeys = true,
            allowBuiltInButtons = false,
            blockVolumeKeys = true,
            usbOnlyMode = false,
            maxBlockPressDurationMs = 45L
        )
        MonitorRuntime.updateGuardConfig(fakeContext, updated)
        assertEquals(1, notifications.get())
        assertEquals(updated, MonitorRuntime.getGuardConfig(fakeContext))

        // Re-initialize from SharedPreferences only.
        MonitorRuntime.resetForTest()
        assertEquals(updated, MonitorRuntime.getGuardConfig(fakeContext))

        // Verify clearing maxBlockPressDurationMs removes preference cleanly, and 0L is preserved.
        val zeroDuration = updated.copy(maxBlockPressDurationMs = 0L)
        MonitorRuntime.updateGuardConfig(fakeContext, zeroDuration)
        MonitorRuntime.resetForTest()
        assertEquals(0L, MonitorRuntime.getGuardConfig(fakeContext).maxBlockPressDurationMs)

        val clearedDuration = updated.copy(maxBlockPressDurationMs = null)
        MonitorRuntime.updateGuardConfig(fakeContext, clearedDuration)
        MonitorRuntime.resetForTest()
        assertNull(MonitorRuntime.getGuardConfig(fakeContext).maxBlockPressDurationMs)
    }

    @Test
    fun serviceFlagsNotifyListenersAndCanBeRemoved() {
        val notifications = AtomicInteger(0)
        val listener: () -> Unit = { notifications.incrementAndGet() }
        MonitorRuntime.addStateListener(listener)

        MonitorRuntime.isRecordingServiceRunning = true
        MonitorRuntime.isAccessibilityServiceConnected = true
        assertEquals(2, notifications.get())
        assertTrue(MonitorRuntime.isRecordingServiceRunning)
        assertTrue(MonitorRuntime.isAccessibilityServiceConnected)

        MonitorRuntime.removeStateListener(listener)
        MonitorRuntime.isRecordingServiceRunning = false
        MonitorRuntime.isAccessibilityServiceConnected = false
        assertEquals(2, notifications.get())
    }

    @Test
    fun accessibilityEnabledReflectsConnectedFlagAndHandlesMissingSettingsSafely() {
        assertFalse(MonitorRuntime.isAccessibilityEnabledInSettings(fakeContext))
        MonitorRuntime.isAccessibilityServiceConnected = true
        assertTrue(MonitorRuntime.isAccessibilityEnabledInSettings(fakeContext))
    }

    @Test
    fun snapshotConnectedDevicesHandlesNullSystemServicesSafely() {
        val devices = MonitorRuntime.snapshotConnectedDevices(fakeContext)
        assertTrue(devices.isEmpty())
    }

    @Test
    fun audioDeviceTypeNameMapsKnownAndUnknownTypes() {
        assertEquals("TYPE_USB_HEADSET", MonitorRuntime.audioDeviceTypeName(AudioDeviceInfo.TYPE_USB_HEADSET))
        assertEquals("TYPE_USB_DEVICE", MonitorRuntime.audioDeviceTypeName(AudioDeviceInfo.TYPE_USB_DEVICE))
        assertEquals("TYPE_USB_ACCESSORY", MonitorRuntime.audioDeviceTypeName(AudioDeviceInfo.TYPE_USB_ACCESSORY))
        assertEquals("TYPE_WIRED_HEADSET", MonitorRuntime.audioDeviceTypeName(AudioDeviceInfo.TYPE_WIRED_HEADSET))
        assertEquals("TYPE_WIRED_HEADPHONES", MonitorRuntime.audioDeviceTypeName(AudioDeviceInfo.TYPE_WIRED_HEADPHONES))
        assertEquals("TYPE_BLUETOOTH_A2DP", MonitorRuntime.audioDeviceTypeName(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertEquals("TYPE_BLUETOOTH_SCO", MonitorRuntime.audioDeviceTypeName(AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertEquals("TYPE_BUILTIN_SPEAKER", MonitorRuntime.audioDeviceTypeName(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertEquals("TYPE_BUILTIN_EARPIECE", MonitorRuntime.audioDeviceTypeName(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE))
        assertEquals("TYPE_BUILTIN_MIC", MonitorRuntime.audioDeviceTypeName(AudioDeviceInfo.TYPE_BUILTIN_MIC))
        assertEquals("TYPE_BLE_HEADSET", MonitorRuntime.audioDeviceTypeName(AudioDeviceInfo.TYPE_BLE_HEADSET))
        assertEquals("TYPE_UNKNOWN(9999)", MonitorRuntime.audioDeviceTypeName(9999))
    }

    @Test
    fun hexFormattingPadsToFourDigits() {
        assertEquals("0x0000", MonitorRuntime.formatHex16(0))
        assertEquals("0x0042", MonitorRuntime.formatHex16(0x42))
        assertEquals("0x18d1", MonitorRuntime.formatHex16(0x18d1))
        assertEquals("18d1:5034", MonitorRuntime.formatVidPidPair(0x18d1, 0x5034))
    }

    @Test
    fun resolvePlaybackTransitionOnlyFiresOnZeroBoundaryCrossings() {
        assertNull(AudioMonitorService.resolvePlaybackTransition(0, 0))
        assertEquals(EventType.PLAYBACK_STARTED, AudioMonitorService.resolvePlaybackTransition(0, 1))
        assertEquals(EventType.PLAYBACK_STARTED, AudioMonitorService.resolvePlaybackTransition(0, 3))
        assertNull(AudioMonitorService.resolvePlaybackTransition(1, 2))
        assertNull(AudioMonitorService.resolvePlaybackTransition(2, 1))
        assertEquals(EventType.PLAYBACK_STOPPED, AudioMonitorService.resolvePlaybackTransition(1, 0))
        assertEquals(EventType.PLAYBACK_STOPPED, AudioMonitorService.resolvePlaybackTransition(4, 0))
    }

    @Test
    fun extractUsbDeviceHandlesNullIntent() {
        assertNull(AudioMonitorService.extractUsbDevice(null))
    }

    @Test
    fun dongleAccessibilityHelpersMapActionsDurationsAndHexIds() {
        assertEquals(KeyAction.DOWN, DongleAccessibilityService.mapKeyAction(KeyEvent.ACTION_DOWN))
        assertEquals(KeyAction.UP, DongleAccessibilityService.mapKeyAction(KeyEvent.ACTION_UP))
        @Suppress("DEPRECATION")
        val legacyAction = KeyEvent.ACTION_MULTIPLE
        assertNull(DongleAccessibilityService.mapKeyAction(legacyAction))
        assertNull(DongleAccessibilityService.mapKeyAction(99))

        assertNull(DongleAccessibilityService.computePressDurationMs(KeyAction.DOWN, 100L, 120L))
        assertNull(DongleAccessibilityService.computePressDurationMs(KeyAction.UP, 0L, 120L))
        assertEquals(18L, DongleAccessibilityService.computePressDurationMs(KeyAction.UP, 100L, 118L))
        assertEquals(0L, DongleAccessibilityService.computePressDurationMs(KeyAction.UP, 200L, 150L))

        assertNull(DongleAccessibilityService.formatOptionalHex16(null))
        assertNull(DongleAccessibilityService.formatOptionalHex16(0))
        assertEquals("0x000f", DongleAccessibilityService.formatOptionalHex16(0x0f))
        assertEquals("0x18d1", DongleAccessibilityService.formatOptionalHex16(0x18d1))
    }

    @Test
    fun dongleEvaluateAndRecordSnapshotRespectsGuardConfigAndLogsEvents() {
        val service = DongleAccessibilityService()

        val externalHookUp = KeyInputSnapshot(
            keyCode = KeyCodes.KEYCODE_HEADSETHOOK,
            action = KeyAction.UP,
            scanCode = 226,
            downTimeMs = 1_000L,
            eventTimeMs = 1_018L,
            pressDurationMs = 18L,
            repeatCount = 0,
            deviceName = "USB-C to 3.5mm Adapter",
            vendorId = "0x18d1",
            productId = "0x5034",
            isExternal = true
        )

        // Default config: guard disabled -> allowed and logged.
        assertFalse(service.evaluateAndRecordSnapshot(fakeContext, externalHookUp, timestampMs = 5_000L))

        // Guard enabled: external USB headset key -> blocked and logged.
        MonitorRuntime.updateGuardConfig(
            fakeContext,
            GuardConfig(blockUsbHeadsetKeys = true)
        )
        assertTrue(service.evaluateAndRecordSnapshot(fakeContext, externalHookUp, timestampMs = 5_100L))

        // Bounce threshold mode: DOWN awaits duration, short UP blocks, long UP passes.
        MonitorRuntime.updateGuardConfig(
            fakeContext,
            GuardConfig(blockUsbHeadsetKeys = true, maxBlockPressDurationMs = 45L)
        )
        val downSnapshot = externalHookUp.copy(action = KeyAction.DOWN, pressDurationMs = null)
        val longUpSnapshot = externalHookUp.copy(eventTimeMs = 1_120L, pressDurationMs = 120L)

        assertFalse(service.evaluateAndRecordSnapshot(fakeContext, downSnapshot, timestampMs = 5_200L))
        assertTrue(service.evaluateAndRecordSnapshot(fakeContext, externalHookUp, timestampMs = 5_218L))
        assertFalse(service.evaluateAndRecordSnapshot(fakeContext, longUpSnapshot, timestampMs = 5_400L))

        val logged: List<MonitorEvent> = MonitorRuntime.getLogStore(fakeContext).getAllEvents()
        assertEquals(5, logged.size)
        assertEquals(false, logged[0].blocked)
        assertEquals("guard_disabled", logged[0].blockReason)
        assertEquals(true, logged[1].blocked)
        assertEquals("usb_headset_key_blocked", logged[1].blockReason)
        assertEquals(false, logged[2].blocked)
        assertEquals("awaiting_press_duration", logged[2].blockReason)
        assertEquals(true, logged[3].blocked)
        assertEquals("micro_bounce_blocked", logged[3].blockReason)
        assertEquals(false, logged[4].blocked)
        assertEquals("press_exceeds_bounce_threshold", logged[4].blockReason)
        assertEquals("USB-C to 3.5mm Adapter", logged[1].deviceName)
        assertEquals("0x18d1", logged[1].vendorId)
        assertEquals("0x5034", logged[1].productId)
    }

    private class FakeAppContext(
        private val filesRoot: File
    ) : ContextWrapper(null) {

        private val prefsMap = HashMap<String, InMemorySharedPreferences>()

        override fun getApplicationContext(): Context = this

        override fun getFilesDir(): File = filesRoot

        override fun getPackageName(): String = "com.benanson.usbaudiomonitor"

        override fun getSystemService(name: String): Any? = null

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
            val key = name ?: "default"
            return prefsMap.getOrPut(key) { InMemorySharedPreferences() }
        }
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val values = HashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = HashMap(values)

        override fun getString(key: String?, defValue: String?): String? =
            (values[key] as? String) ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (values[key] as? Set<String>)?.toMutableSet() ?: defValues

        override fun getInt(key: String?, defValue: Int): Int =
            (values[key] as? Int) ?: defValue

        override fun getLong(key: String?, defValue: Long): Long =
            (values[key] as? Long) ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float =
            (values[key] as? Float) ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            (values[key] as? Boolean) ?: defValue

        override fun contains(key: String?): Boolean = values.containsKey(key)

        override fun edit(): SharedPreferences.Editor = EditorImpl()

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit

        private inner class EditorImpl : SharedPreferences.Editor {
            private val pending = HashMap<String, Any?>()
            private val removals = HashSet<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putStringSet(
                key: String?,
                values: MutableSet<String>?
            ): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = values?.toSet()
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) {
                    removals.add(key)
                    pending.remove(key)
                }
            }

            override fun clear(): SharedPreferences.Editor = apply {
                clearAll = true
                pending.clear()
                removals.clear()
            }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) values.clear()
                for (key in removals) values.remove(key)
                values.putAll(pending)
            }
        }
    }
}
