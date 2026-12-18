package com.benanson.usbaudiomonitor.android

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.benanson.usbaudiomonitor.R
import com.benanson.usbaudiomonitor.core.DiagnosisReport
import com.benanson.usbaudiomonitor.core.EventCorrelator
import com.benanson.usbaudiomonitor.core.EventType
import com.benanson.usbaudiomonitor.core.FaultClass
import com.benanson.usbaudiomonitor.core.JsonlCodec
import com.benanson.usbaudiomonitor.core.KeyCodes
import com.benanson.usbaudiomonitor.core.MonitorEvent
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial
import java.io.File
import java.time.ZoneId
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var chipServiceStatus: TextView
    private lateinit var chipAccessibilityStatus: TextView
    private lateinit var btnOpenAccessibility: MaterialButton
    private lateinit var btnToggleRecording: MaterialButton
    private lateinit var btnBookmarkGlitch: MaterialButton
    private lateinit var switchBlockUsbKeys: SwitchMaterial
    private lateinit var btnRefreshDevices: MaterialButton
    private lateinit var tvConnectedHardware: TextView
    private lateinit var tvDiagnosisTitle: TextView
    private lateinit var tvDiagnosisStats: TextView
    private lateinit var tvDiagnosisRecommendations: TextView
    private lateinit var btnExportLog: MaterialButton
    private lateinit var btnCopySummary: MaterialButton
    private lateinit var btnClearLog: MaterialButton
    private lateinit var tvEventCount: TextView
    private lateinit var llEventTimeline: LinearLayout

    private var suppressSwitchListener = false

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (!isGranted) {
            Toast.makeText(
                this,
                "Notification permission denied; recording without status notification.",
                Toast.LENGTH_SHORT
            ).show()
        }
        AudioMonitorService.start(this)
    }

    private val logListener: (List<MonitorEvent>) -> Unit = {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                refreshUi()
            }
        }
    }

    private val stateListener: () -> Unit = {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                refreshUi()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MonitorRuntime.init(this)
        setContentView(R.layout.activity_main)

        bindViews()
        wireActions()
    }

    override fun onStart() {
        super.onStart()
        MonitorRuntime.getLogStore(this).addListener(logListener)
        MonitorRuntime.addStateListener(stateListener)
        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    override fun onStop() {
        MonitorRuntime.getLogStore(this).removeListener(logListener)
        MonitorRuntime.removeStateListener(stateListener)
        super.onStop()
    }

    private fun bindViews() {
        chipServiceStatus = findViewById(R.id.chipServiceStatus)
        chipAccessibilityStatus = findViewById(R.id.chipAccessibilityStatus)
        btnOpenAccessibility = findViewById(R.id.btnOpenAccessibility)
        btnToggleRecording = findViewById(R.id.btnToggleRecording)
        btnBookmarkGlitch = findViewById(R.id.btnBookmarkGlitch)
        switchBlockUsbKeys = findViewById(R.id.switchBlockUsbKeys)
        btnRefreshDevices = findViewById(R.id.btnRefreshDevices)
        tvConnectedHardware = findViewById(R.id.tvConnectedHardware)
        tvDiagnosisTitle = findViewById(R.id.tvDiagnosisTitle)
        tvDiagnosisStats = findViewById(R.id.tvDiagnosisStats)
        tvDiagnosisRecommendations = findViewById(R.id.tvDiagnosisRecommendations)
        btnExportLog = findViewById(R.id.btnExportLog)
        btnCopySummary = findViewById(R.id.btnCopySummary)
        btnClearLog = findViewById(R.id.btnClearLog)
        tvEventCount = findViewById(R.id.tvEventCount)
        llEventTimeline = findViewById(R.id.llEventTimeline)
    }

    private fun wireActions() {
        btnOpenAccessibility.setOnClickListener {
            openAccessibilitySettings()
        }

        btnToggleRecording.setOnClickListener {
            toggleRecordingService()
        }

        btnBookmarkGlitch.setOnClickListener {
            bookmarkGlitch()
        }

        switchBlockUsbKeys.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSwitchListener) return@setOnCheckedChangeListener
            val current = MonitorRuntime.getGuardConfig(this)
            if (current.blockUsbHeadsetKeys != isChecked) {
                MonitorRuntime.updateGuardConfig(
                    this,
                    current.copy(blockUsbHeadsetKeys = isChecked)
                )
            }
        }

        btnRefreshDevices.setOnClickListener {
            refreshUi()
        }

        btnExportLog.setOnClickListener {
            exportAndShareLog()
        }

        btnCopySummary.setOnClickListener {
            copySummaryToClipboard()
        }

        btnClearLog.setOnClickListener {
            clearLogs()
        }
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(
                this,
                "Accessibility Settings screen is unavailable on this device.",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun toggleRecordingService() {
        if (MonitorRuntime.isRecordingServiceRunning) {
            AudioMonitorService.stop(this)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            AudioMonitorService.start(this)
        }
    }

    private fun bookmarkGlitch() {
        MonitorRuntime.getLogStore(this).append(
            MonitorEvent(
                timestampMs = System.currentTimeMillis(),
                type = EventType.USER_MARKER,
                details = "Glitch Just Happened"
            )
        )
        Toast.makeText(this, "Glitch marker logged", Toast.LENGTH_SHORT).show()
    }

    private fun exportAndShareLog() {
        val store = MonitorRuntime.getLogStore(this)
        val accessibilityEnabled = MonitorRuntime.isAccessibilityEnabledInSettings(this)
        val exportFile = File(
            File(filesDir, MonitorRuntime.LOGS_DIR_NAME),
            MonitorRuntime.EXPORT_FILE_NAME
        )
        try {
            val written = store.writeCombinedExportFile(
                targetFile = exportFile,
                accessibilityEnabled = accessibilityEnabled,
                zoneId = ZoneId.systemDefault()
            )
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", written)
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "USB Audio Monitor Diagnostic Report")
                clipData = ClipData.newRawUri("USB Audio Monitor Log", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, "Export / Share Log"))
        } catch (ex: Exception) {
            Toast.makeText(
                this,
                "Failed to export log: ${ex.message ?: "unknown error"}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun copySummaryToClipboard() {
        val store = MonitorRuntime.getLogStore(this)
        val accessibilityEnabled = MonitorRuntime.isAccessibilityEnabledInSettings(this)
        val summary = store.exportHumanReport(
            accessibilityEnabled = accessibilityEnabled,
            zoneId = ZoneId.systemDefault()
        )
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (clipboard == null) {
            Toast.makeText(this, "Clipboard unavailable", Toast.LENGTH_SHORT).show()
            return
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("USB Audio Monitor Summary", summary))
        Toast.makeText(this, "Diagnostic summary copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    private fun clearLogs() {
        MonitorRuntime.getLogStore(this).clear()
        Toast.makeText(this, "Event log cleared", Toast.LENGTH_SHORT).show()
    }

    private fun refreshUi() {
        val store = MonitorRuntime.getLogStore(this)
        val serviceRunning = MonitorRuntime.isRecordingServiceRunning
        val accessibilityEnabled = MonitorRuntime.isAccessibilityEnabledInSettings(this)
        val guardConfig = MonitorRuntime.getGuardConfig(this)
        val connectedDevices = MonitorRuntime.snapshotConnectedDevices(this)
        val allEvents = store.getAllEvents()
        val recentEvents = store.getRecentEvents(MAX_TIMELINE_EVENTS)
        val diagnosis = EventCorrelator.diagnose(
            events = allEvents,
            accessibilityEnabled = accessibilityEnabled
        )

        renderStatusPills(serviceRunning, accessibilityEnabled)
        renderPrimaryControls(serviceRunning, guardConfig.blockUsbHeadsetKeys)
        tvConnectedHardware.text = formatConnectedHardware(connectedDevices)
        renderDiagnosis(diagnosis)
        tvEventCount.text = formatEventCountLabel(allEvents.size, recentEvents.size)
        renderTimeline(recentEvents)
    }

    private fun renderStatusPills(serviceRunning: Boolean, accessibilityEnabled: Boolean) {
        val okColor = ContextCompat.getColor(this, R.color.accent_ok)
        val warnColor = ContextCompat.getColor(this, R.color.accent_warn)
        val mutedColor = ContextCompat.getColor(this, R.color.text_muted)
        val pillBgColor = ContextCompat.getColor(this, R.color.bg_card_alt)
        val borderColor = ContextCompat.getColor(this, R.color.border_subtle)

        chipServiceStatus.text = if (serviceRunning) {
            "Recording Service: Running"
        } else {
            "Recording Service: Stopped"
        }
        chipServiceStatus.setTextColor(if (serviceRunning) okColor else mutedColor)
        chipServiceStatus.background = createPillDrawable(
            fillColor = if (serviceRunning) withAlpha(okColor, 36) else pillBgColor,
            strokeColor = if (serviceRunning) okColor else borderColor,
            radiusDp = 20f
        )

        chipAccessibilityStatus.text = if (accessibilityEnabled) {
            "Key Monitor: Active"
        } else {
            "Key Monitor: Disabled"
        }
        chipAccessibilityStatus.setTextColor(if (accessibilityEnabled) okColor else warnColor)
        chipAccessibilityStatus.background = createPillDrawable(
            fillColor = withAlpha(if (accessibilityEnabled) okColor else warnColor, 36),
            strokeColor = if (accessibilityEnabled) okColor else warnColor,
            radiusDp = 20f
        )
    }

    private fun renderPrimaryControls(serviceRunning: Boolean, blockUsbHeadsetKeys: Boolean) {
        val primaryColor = ContextCompat.getColor(this, R.color.accent_primary)
        val dangerColor = ContextCompat.getColor(this, R.color.accent_danger)
        val darkText = Color.parseColor("#0B1220")
        val lightText = ContextCompat.getColor(this, R.color.text_primary)

        btnToggleRecording.text = if (serviceRunning) "Stop Recording" else "Start Recording"
        btnToggleRecording.backgroundTintList = ColorStateList.valueOf(
            if (serviceRunning) dangerColor else primaryColor
        )
        btnToggleRecording.setTextColor(if (serviceRunning) lightText else darkText)

        suppressSwitchListener = true
        try {
            if (switchBlockUsbKeys.isChecked != blockUsbHeadsetKeys) {
                switchBlockUsbKeys.isChecked = blockUsbHeadsetKeys
            }
        } finally {
            suppressSwitchListener = false
        }
    }

    private fun renderDiagnosis(report: DiagnosisReport) {
        tvDiagnosisTitle.text = formatDiagnosisTitle(report)
        val titleColorRes = when (report.faultClass) {
            FaultClass.NO_FAULTS -> R.color.accent_ok
            FaultClass.UNEXPLAINED_PLAYBACK_DROP -> R.color.accent_warn
            FaultClass.TRRS_PHANTOM_BUTTONS,
            FaultClass.USB_PORT_DROPOUT,
            FaultClass.MIXED_HARDWARE_FAULT -> R.color.accent_danger
        }
        tvDiagnosisTitle.setTextColor(ContextCompat.getColor(this, titleColorRes))
        tvDiagnosisStats.text = formatDiagnosisStats(report)
        tvDiagnosisRecommendations.text = formatDiagnosisRecommendations(report)
    }

    private fun renderTimeline(recentEvents: List<MonitorEvent>) {
        llEventTimeline.removeAllViews()
        if (recentEvents.isEmpty()) {
            val emptyView = TextView(this).apply {
                text = "No events recorded yet. Tap Start Recording and reproduce the audio glitch."
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_muted))
                textSize = 13f
                setPadding(dp(4), dp(8), dp(4), dp(8))
            }
            llEventTimeline.addView(emptyView)
            return
        }

        val inflater = LayoutInflater.from(this)
        val zoneId = ZoneId.systemDefault()
        val rowBgColor = ContextCompat.getColor(this, R.color.bg_card_alt)
        val rowStrokeColor = ContextCompat.getColor(this, R.color.border_subtle)
        val dangerColor = ContextCompat.getColor(this, R.color.accent_danger)

        for (event in recentEvents) {
            val rowView = inflater.inflate(R.layout.item_event_row, llEventTimeline, false)
            rowView.background = createPillDrawable(
                fillColor = rowBgColor,
                strokeColor = if (event.blocked) dangerColor else rowStrokeColor,
                radiusDp = 10f
            )

            val tvEventTime = rowView.findViewById<TextView>(R.id.tvEventTime)
            val tvEventBadge = rowView.findViewById<TextView>(R.id.tvEventBadge)
            val tvEventBlockedTag = rowView.findViewById<TextView>(R.id.tvEventBlockedTag)
            val tvEventTitle = rowView.findViewById<TextView>(R.id.tvEventTitle)
            val tvEventSubtitle = rowView.findViewById<TextView>(R.id.tvEventSubtitle)

            tvEventTime.text = JsonlCodec.formatTimestamp(event.timestampMs, zoneId)
            tvEventBadge.text = event.type.name

            val badgeColor = ContextCompat.getColor(this, badgeColorRes(event.type))
            tvEventBadge.setTextColor(badgeColor)
            tvEventBadge.background = createPillDrawable(
                fillColor = withAlpha(badgeColor, 36),
                strokeColor = withAlpha(badgeColor, 140),
                radiusDp = 6f
            )

            if (event.blocked) {
                tvEventBlockedTag.visibility = View.VISIBLE
                tvEventBlockedTag.background = createPillDrawable(
                    fillColor = withAlpha(dangerColor, 40),
                    strokeColor = dangerColor,
                    radiusDp = 6f
                )
            } else {
                tvEventBlockedTag.visibility = View.GONE
            }

            tvEventTitle.text = buildEventTitle(event)
            val subtitle = buildEventSubtitle(event)
            if (subtitle.isNullOrBlank()) {
                tvEventSubtitle.visibility = View.GONE
            } else {
                tvEventSubtitle.visibility = View.VISIBLE
                tvEventSubtitle.text = subtitle
            }

            llEventTimeline.addView(rowView)
        }
    }

    private fun badgeColorRes(type: EventType): Int = when (type) {
        EventType.USB_DETACHED,
        EventType.AUDIO_DEVICE_REMOVED,
        EventType.BECOMING_NOISY,
        EventType.PLAYBACK_STOPPED -> R.color.accent_danger

        EventType.KEY_EVENT -> R.color.accent_warn

        EventType.USB_ATTACHED,
        EventType.AUDIO_DEVICE_ADDED,
        EventType.PLAYBACK_STARTED,
        EventType.SERVICE_STARTED,
        EventType.ACCESSIBILITY_CONNECTED -> R.color.accent_ok

        EventType.USER_MARKER -> R.color.accent_primary

        EventType.SERVICE_STOPPED,
        EventType.ACCESSIBILITY_DISCONNECTED -> R.color.text_muted
    }

    private fun createPillDrawable(
        fillColor: Int,
        strokeColor: Int,
        radiusDp: Float
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusDp * resources.displayMetrics.density
        setColor(fillColor)
        setStroke(dp(1).coerceAtLeast(1), strokeColor)
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).roundToInt()

    internal companion object {
        const val MAX_TIMELINE_EVENTS = 100

        internal fun formatConnectedHardware(devices: List<ConnectedDeviceInfo>): String {
            if (devices.isEmpty()) {
                return "No USB or audio endpoints reported."
            }
            return devices.joinToString(separator = "\n") { device ->
                "[${device.kind}] ${device.name}\n  ${device.details}"
            }
        }

        internal fun formatDiagnosisTitle(report: DiagnosisReport): String {
            val pct = if (report.confidence.isNaN()) {
                0
            } else {
                (report.confidence.coerceIn(0.0, 1.0) * 100.0).roundToInt()
            }
            val label = when (report.faultClass) {
                FaultClass.NO_FAULTS -> "No Faults Detected"
                FaultClass.TRRS_PHANTOM_BUTTONS -> "TRRS Phantom Buttons"
                FaultClass.USB_PORT_DROPOUT -> "USB Port Dropout"
                FaultClass.UNEXPLAINED_PLAYBACK_DROP -> "Unexplained Playback Drop"
                FaultClass.MIXED_HARDWARE_FAULT -> "Mixed Hardware Fault"
            }
            return "$label ($pct%)"
        }

        internal fun formatDiagnosisStats(report: DiagnosisReport): String {
            val correlatedDrops = report.usbCorrelatedNoisyCount +
                report.usbCorrelatedStopCount +
                report.keyCorrelatedStopCount
            val unexplainedDrops = report.unexplainedNoisyCount + report.unexplainedStopCount
            return buildString {
                append("Phantom keys: ").append(report.phantomKeyCount)
                append("  •  Blocked: ").append(report.blockedKeyCount).append('\n')
                append("USB disconnects: ").append(report.usbDisconnectCount)
                append("  •  Bounce clusters: ").append(report.bounceClusterCount)
                append("  •  Short presses: ").append(report.shortBouncePressCount).append('\n')
                append("Correlated drops: ").append(correlatedDrops)
                append(" (USB noisy=").append(report.usbCorrelatedNoisyCount)
                append(", USB stop=").append(report.usbCorrelatedStopCount)
                append(", key stop=").append(report.keyCorrelatedStopCount)
                append(", unexplained=").append(unexplainedDrops).append(')')
                if (report.suspiciousDevices.isNotEmpty()) {
                    append('\n').append("Suspicious devices: ")
                    append(report.suspiciousDevices.joinToString(", "))
                }
            }
        }

        internal fun formatDiagnosisRecommendations(report: DiagnosisReport): String {
            if (report.recommendations.isEmpty()) {
                return "• No recommendations."
            }
            return report.recommendations.joinToString(separator = "\n") { rec ->
                "• $rec"
            }
        }

        internal fun formatEventCountLabel(totalEvents: Int, shownEvents: Int): String {
            return if (totalEvents > shownEvents) {
                "$totalEvents events (latest $shownEvents)"
            } else if (totalEvents == 1) {
                "1 event"
            } else {
                "$totalEvents events"
            }
        }

        internal fun buildEventTitle(event: MonitorEvent): String {
            return when (event.type) {
                EventType.KEY_EVENT -> {
                    val keyName = event.keyCodeName?.takeIf { it.isNotBlank() }
                        ?: event.keyCode?.let { KeyCodes.nameOf(it) }
                        ?: "KEY"
                    val actionPart = event.keyAction?.let { " ${it.name}" }.orEmpty()
                    val durationPart = event.pressDurationMs?.let { " (${it}ms)" }.orEmpty()
                    val devicePart = event.deviceName?.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
                    "$keyName$actionPart$durationPart$devicePart"
                }

                EventType.USB_ATTACHED,
                EventType.USB_DETACHED -> {
                    event.deviceName?.takeIf { it.isNotBlank() } ?: "USB Device"
                }

                EventType.AUDIO_DEVICE_ADDED,
                EventType.AUDIO_DEVICE_REMOVED -> {
                    val name = event.deviceName?.takeIf { it.isNotBlank() }
                    val audioType = event.audioDeviceType?.takeIf { it.isNotBlank() }
                    when {
                        name != null && audioType != null && name != audioType -> "$name ($audioType)"
                        name != null -> name
                        audioType != null -> audioType
                        else -> "Audio Device"
                    }
                }

                EventType.USER_MARKER -> {
                    event.details?.takeIf { it.isNotBlank() } ?: "User Marker"
                }

                else -> {
                    event.deviceName?.takeIf { it.isNotBlank() }
                        ?: event.details?.takeIf { it.isNotBlank() }
                        ?: event.type.name
                }
            }
        }

        internal fun buildEventSubtitle(event: MonitorEvent): String? {
            val parts = ArrayList<String>(4)
            if (!event.vendorId.isNullOrBlank() || !event.productId.isNullOrBlank()) {
                parts.add("VID:PID ${event.vendorId ?: "?"}:${event.productId ?: "?"}")
            }
            if (event.type == EventType.KEY_EVENT && event.isExternal != null) {
                parts.add(if (event.isExternal) "external" else "built-in")
            }
            if (event.type != EventType.AUDIO_DEVICE_ADDED &&
                event.type != EventType.AUDIO_DEVICE_REMOVED &&
                !event.audioDeviceType.isNullOrBlank()
            ) {
                parts.add(event.audioDeviceType)
            }
            val detailsAlreadyTitle = event.type == EventType.USER_MARKER ||
                (event.type != EventType.KEY_EVENT &&
                    event.type != EventType.USB_ATTACHED &&
                    event.type != EventType.USB_DETACHED &&
                    event.type != EventType.AUDIO_DEVICE_ADDED &&
                    event.type != EventType.AUDIO_DEVICE_REMOVED &&
                    event.deviceName.isNullOrBlank())
            if (!detailsAlreadyTitle && !event.details.isNullOrBlank()) {
                parts.add(event.details)
            }
            if (!event.blockReason.isNullOrBlank()) {
                parts.add("guard=${event.blockReason}")
            }
            return parts.takeIf { it.isNotEmpty() }?.joinToString(" • ")
        }
    }
}
