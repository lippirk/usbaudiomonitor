package com.benanson.usbaudiomonitor.core

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

object JsonlCodec {

    private val TIME_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.ROOT)

    private const val HEX_DIGITS = "0123456789abcdef"

    fun escapeJsonString(value: String): String {
        val sb = StringBuilder(value.length + 8)
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    val code = ch.code
                    if (code < 0x20) {
                        sb.append("\\u00")
                        sb.append(HEX_DIGITS[(code ushr 4) and 0x0F])
                        sb.append(HEX_DIGITS[code and 0x0F])
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        return sb.toString()
    }

    fun encodeEvent(event: MonitorEvent): String {
        val sb = StringBuilder(192)
        sb.append('{')
        sb.append("\"timestampMs\":").append(event.timestampMs)
        sb.append(",\"type\":\"").append(event.type.name).append('"')
        appendOptionalString(sb, "deviceName", event.deviceName)
        appendOptionalString(sb, "vendorId", event.vendorId)
        appendOptionalString(sb, "productId", event.productId)
        appendOptionalString(sb, "audioDeviceType", event.audioDeviceType)
        appendOptionalInt(sb, "keyCode", event.keyCode)
        appendOptionalString(sb, "keyCodeName", event.keyCodeName)
        appendOptionalString(sb, "keyAction", event.keyAction?.name)
        appendOptionalInt(sb, "scanCode", event.scanCode)
        appendOptionalLong(sb, "downTimeMs", event.downTimeMs)
        appendOptionalLong(sb, "eventTimeMs", event.eventTimeMs)
        appendOptionalLong(sb, "pressDurationMs", event.pressDurationMs)
        appendOptionalInt(sb, "repeatCount", event.repeatCount)
        appendOptionalBoolean(sb, "isExternal", event.isExternal)
        sb.append(",\"blocked\":").append(event.blocked)
        appendOptionalString(sb, "blockReason", event.blockReason)
        appendOptionalString(sb, "details", event.details)
        sb.append('}')
        return sb.toString()
    }

    fun decodeEvent(line: String): MonitorEvent {
        if (line.isBlank()) {
            throw IllegalArgumentException("JSONL line must not be blank")
        }
        val fields = JsonScanner(line).parseTopLevelObject()

        val timestampMs = requireRequiredLong(fields, "timestampMs")
        val typeName = requireRequiredString(fields, "type")
        val type = parseEnum<EventType>(typeName, "type")

        val keyActionName = optionalString(fields, "keyAction")
        val keyAction = keyActionName?.let { parseEnum<KeyAction>(it, "keyAction") }
        val blocked = optionalBoolean(fields, "blocked") ?: false

        return MonitorEvent(
            timestampMs = timestampMs,
            type = type,
            deviceName = optionalString(fields, "deviceName"),
            vendorId = optionalString(fields, "vendorId"),
            productId = optionalString(fields, "productId"),
            audioDeviceType = optionalString(fields, "audioDeviceType"),
            keyCode = optionalInt(fields, "keyCode"),
            keyCodeName = optionalString(fields, "keyCodeName"),
            keyAction = keyAction,
            scanCode = optionalInt(fields, "scanCode"),
            downTimeMs = optionalLong(fields, "downTimeMs"),
            eventTimeMs = optionalLong(fields, "eventTimeMs"),
            pressDurationMs = optionalLong(fields, "pressDurationMs"),
            repeatCount = optionalInt(fields, "repeatCount"),
            isExternal = optionalBoolean(fields, "isExternal"),
            blocked = blocked,
            blockReason = optionalString(fields, "blockReason"),
            details = optionalString(fields, "details")
        )
    }

    fun encodeAll(events: List<MonitorEvent>): String {
        if (events.isEmpty()) return ""
        return events.joinToString(separator = "\n") { encodeEvent(it) }
    }

    fun decodeAll(jsonl: String): List<MonitorEvent> {
        if (jsonl.isBlank()) return emptyList()
        val result = ArrayList<MonitorEvent>()
        for (rawLine in jsonl.lineSequence()) {
            if (rawLine.isNotBlank()) {
                result.add(decodeEvent(rawLine))
            }
        }
        return result
    }

    fun formatTimestamp(timestampMs: Long, zoneId: ZoneId = ZoneOffset.UTC): String {
        return TIME_FORMATTER.withZone(zoneId).format(Instant.ofEpochMilli(timestampMs))
    }

    fun formatEventLine(event: MonitorEvent, zoneId: ZoneId = ZoneOffset.UTC): String {
        val parts = ArrayList<String>(6)
        parts.add(formatTimestamp(event.timestampMs, zoneId))
        parts.add("[${event.type.name}]")

        val keyLabel = event.keyCodeName ?: event.keyCode?.let { KeyCodes.nameOf(it) }
        if (keyLabel != null || event.keyAction != null || event.pressDurationMs != null) {
            val keySegment = buildString {
                if (keyLabel != null) append(sanitizeSingleLine(keyLabel))
                if (event.keyAction != null) {
                    if (isNotEmpty()) append(' ')
                    append(event.keyAction.name)
                }
                if (event.pressDurationMs != null) {
                    if (isNotEmpty()) append(' ')
                    append("(${event.pressDurationMs}ms)")
                }
            }
            if (keySegment.isNotEmpty()) {
                parts.add(keySegment)
            }
        }

        val deviceSegment = buildString {
            if (!event.deviceName.isNullOrBlank()) {
                append(sanitizeSingleLine(event.deviceName))
            }
            val hasVid = !event.vendorId.isNullOrBlank()
            val hasPid = !event.productId.isNullOrBlank()
            if (hasVid || hasPid) {
                if (isNotEmpty()) append(' ')
                append('(')
                append(sanitizeSingleLine(event.vendorId ?: "?"))
                append(':')
                append(sanitizeSingleLine(event.productId ?: "?"))
                append(')')
            }
            if (!event.audioDeviceType.isNullOrBlank()) {
                if (isNotEmpty()) append(' ')
                append(sanitizeSingleLine(event.audioDeviceType))
            }
        }
        if (deviceSegment.isNotEmpty()) {
            parts.add(deviceSegment)
        }

        if (!event.details.isNullOrBlank()) {
            parts.add(sanitizeSingleLine(event.details))
        }

        if (event.blocked) {
            val reasonSuffix = event.blockReason?.takeIf { it.isNotBlank() }?.let {
                " (${sanitizeSingleLine(it)})"
            }.orEmpty()
            parts.add("[BLOCKED]$reasonSuffix")
        }

        return parts.joinToString(" ")
    }

    fun formatHumanReport(
        report: DiagnosisReport,
        events: List<MonitorEvent>,
        maxEventsInReport: Int = 500,
        zoneId: ZoneId = ZoneOffset.UTC
    ): String {
        val sb = StringBuilder(512)
        val confidencePct = if (report.confidence.isNaN()) {
            0
        } else {
            (report.confidence.coerceIn(0.0, 1.0) * 100.0).roundToInt()
        }

        sb.appendLine("=== USB-C Audio Monitor Diagnostic Report ===")
        sb.appendLine("Fault Class: ${report.faultClass.name}")
        sb.appendLine("Confidence: ${confidencePct}%")
        sb.appendLine()
        sb.appendLine("Summary Counts:")
        sb.appendLine("  Total Events: ${report.totalEvents}")
        sb.appendLine("  USB Disconnects: ${report.usbDisconnectCount}")
        sb.appendLine("  USB-Correlated Noisy: ${report.usbCorrelatedNoisyCount}")
        sb.appendLine("  USB-Correlated Stops: ${report.usbCorrelatedStopCount}")
        sb.appendLine("  Phantom Key Events: ${report.phantomKeyCount}")
        sb.appendLine("  Blocked Key Events: ${report.blockedKeyCount}")
        sb.appendLine("  Key-Correlated Stops: ${report.keyCorrelatedStopCount}")
        sb.appendLine("  Unexplained Noisy: ${report.unexplainedNoisyCount}")
        sb.appendLine("  Unexplained Stops: ${report.unexplainedStopCount}")
        sb.appendLine("  Bounce Clusters: ${report.bounceClusterCount}")
        sb.appendLine("  Short Bounce Presses: ${report.shortBouncePressCount}")
        sb.appendLine()

        sb.appendLine("Suspicious Devices:")
        if (report.suspiciousDevices.isEmpty()) {
            sb.appendLine("  - None")
        } else {
            for (device in report.suspiciousDevices) {
                sb.appendLine("  - ${sanitizeSingleLine(device)}")
            }
        }
        sb.appendLine()

        sb.appendLine("Recommendations:")
        if (report.recommendations.isEmpty()) {
            sb.appendLine("  - None")
        } else {
            for (recommendation in report.recommendations) {
                sb.appendLine("  - ${sanitizeSingleLine(recommendation)}")
            }
        }
        sb.appendLine()

        sb.appendLine("Event Timeline (${events.size} total):")
        if (events.isEmpty()) {
            sb.appendLine("  (no events recorded)")
        } else if (maxEventsInReport <= 0) {
            sb.appendLine("  (${events.size} events omitted)")
        } else {
            val shown = if (events.size > maxEventsInReport) {
                val omitted = events.size - maxEventsInReport
                sb.appendLine("  ... ($omitted earlier events omitted)")
                events.takeLast(maxEventsInReport)
            } else {
                events
            }
            for (event in shown) {
                sb.appendLine("  ${formatEventLine(event, zoneId)}")
            }
        }
        return sb.toString().trimEnd()
    }

    private fun sanitizeSingleLine(text: String): String {
        return text.replace('\r', ' ').replace('\n', ' ').trim()
    }

    private fun appendOptionalString(sb: StringBuilder, key: String, value: String?) {
        if (value != null) {
            sb.append(",\"").append(key).append("\":\"").append(escapeJsonString(value)).append('"')
        }
    }

    private fun appendOptionalInt(sb: StringBuilder, key: String, value: Int?) {
        if (value != null) {
            sb.append(",\"").append(key).append("\":").append(value)
        }
    }

    private fun appendOptionalLong(sb: StringBuilder, key: String, value: Long?) {
        if (value != null) {
            sb.append(",\"").append(key).append("\":").append(value)
        }
    }

    private fun appendOptionalBoolean(sb: StringBuilder, key: String, value: Boolean?) {
        if (value != null) {
            sb.append(",\"").append(key).append("\":").append(value)
        }
    }

    private fun requireRequiredString(fields: Map<String, Any?>, key: String): String {
        val value = fields[key]
            ?: throw IllegalArgumentException("Missing required field '$key'")
        return value as? String
            ?: throw IllegalArgumentException("Field '$key' must be a JSON string")
    }

    private fun requireRequiredLong(fields: Map<String, Any?>, key: String): Long {
        val value = fields[key]
            ?: throw IllegalArgumentException("Missing required field '$key'")
        val num = value as? JsonNumber
            ?: throw IllegalArgumentException("Field '$key' must be a JSON number")
        return num.raw.toLongOrNull()
            ?: throw IllegalArgumentException("Field '$key' is not a valid 64-bit integer: ${num.raw}")
    }

    private fun optionalString(fields: Map<String, Any?>, key: String): String? {
        val value = fields[key] ?: return null
        return value as? String
            ?: throw IllegalArgumentException("Field '$key' must be a JSON string or null")
    }

    private fun optionalInt(fields: Map<String, Any?>, key: String): Int? {
        val value = fields[key] ?: return null
        val num = value as? JsonNumber
            ?: throw IllegalArgumentException("Field '$key' must be a JSON number or null")
        return num.raw.toIntOrNull()
            ?: throw IllegalArgumentException("Field '$key' is not a valid 32-bit integer: ${num.raw}")
    }

    private fun optionalLong(fields: Map<String, Any?>, key: String): Long? {
        val value = fields[key] ?: return null
        val num = value as? JsonNumber
            ?: throw IllegalArgumentException("Field '$key' must be a JSON number or null")
        return num.raw.toLongOrNull()
            ?: throw IllegalArgumentException("Field '$key' is not a valid 64-bit integer: ${num.raw}")
    }

    private fun optionalBoolean(fields: Map<String, Any?>, key: String): Boolean? {
        val value = fields[key] ?: return null
        return value as? Boolean
            ?: throw IllegalArgumentException("Field '$key' must be a JSON boolean or null")
    }

    private inline fun <reified E : Enum<E>> parseEnum(value: String, field: String): E {
        return try {
            enumValueOf<E>(value)
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("Invalid $field value: '$value'")
        }
    }

    private class JsonNumber(val raw: String)

    private class JsonScanner(private val input: String) {
        private var pos = 0

        fun parseTopLevelObject(): Map<String, Any?> {
            skipWhitespace()
            if (peek() != '{') {
                throw IllegalArgumentException("Expected JSON object starting with '{' at index $pos")
            }
            val obj = parseObject()
            skipWhitespace()
            if (pos < input.length) {
                throw IllegalArgumentException("Unexpected trailing character '${input[pos]}' at index $pos")
            }
            return obj
        }

        private fun parseValue(): Any? {
            skipWhitespace()
            val ch = peek() ?: throw IllegalArgumentException("Unexpected end of JSON input at index $pos")
            return when (ch) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected character '$ch' at index $pos")
            }
        }

        private fun parseObject(): Map<String, Any?> {
            expect('{')
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (peek() == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                if (peek() != '"') {
                    throw IllegalArgumentException("Expected string key at index $pos")
                }
                val key = parseString()
                skipWhitespace()
                expect(':')
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                when (val next = peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}' at index $pos, found '${next ?: "EOF"}'")
                }
            }
        }

        private fun parseArray(): List<Any?> {
            expect('[')
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (peek() == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(parseValue())
                skipWhitespace()
                when (val next = peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']' at index $pos, found '${next ?: "EOF"}'")
                }
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < input.length) {
                val ch = input[pos++]
                when {
                    ch == '"' -> return sb.toString()
                    ch == '\\' -> {
                        if (pos >= input.length) {
                            throw IllegalArgumentException("Unterminated escape sequence at index $pos")
                        }
                        when (val esc = input[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> sb.append(parseUnicodeEscape())
                            else -> throw IllegalArgumentException("Invalid escape '\\$esc' at index ${pos - 1}")
                        }
                    }
                    ch.code < 0x20 -> {
                        throw IllegalArgumentException("Unescaped control character (0x${ch.code.toString(16)}) at index ${pos - 1}")
                    }
                    else -> sb.append(ch)
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }

        private fun parseUnicodeEscape(): Char {
            if (pos + 4 > input.length) {
                throw IllegalArgumentException("Incomplete unicode escape at index $pos")
            }
            var code = 0
            for (i in 0 until 4) {
                val hex = input[pos++]
                val digit = hexDigitValue(hex)
                    ?: throw IllegalArgumentException("Invalid hex digit '$hex' in unicode escape at index ${pos - 1}")
                code = (code shl 4) or digit
            }
            return code.toChar()
        }

        private fun hexDigitValue(ch: Char): Int? = when (ch) {
            in '0'..'9' -> ch - '0'
            in 'a'..'f' -> ch - 'a' + 10
            in 'A'..'F' -> ch - 'A' + 10
            else -> null
        }

        private fun parseNumber(): JsonNumber {
            val start = pos
            if (peek() == '-') {
                pos++
            }
            val firstDigit = peek()
                ?: throw IllegalArgumentException("Invalid number at index $start")
            if (firstDigit == '0') {
                pos++
                val afterZero = peek()
                if (afterZero != null && afterZero in '0'..'9') {
                    throw IllegalArgumentException("Leading zero not allowed in JSON number at index $start")
                }
            } else if (firstDigit in '1'..'9') {
                while (peek()?.let { it in '0'..'9' } == true) {
                    pos++
                }
            } else {
                throw IllegalArgumentException("Invalid number at index $start")
            }

            if (peek() == '.') {
                pos++
                if (peek()?.let { it in '0'..'9' } != true) {
                    throw IllegalArgumentException("Expected digit after decimal point at index $pos")
                }
                while (peek()?.let { it in '0'..'9' } == true) {
                    pos++
                }
            }

            if (peek() == 'e' || peek() == 'E') {
                pos++
                if (peek() == '+' || peek() == '-') {
                    pos++
                }
                if (peek()?.let { it in '0'..'9' } != true) {
                    throw IllegalArgumentException("Expected exponent digit at index $pos")
                }
                while (peek()?.let { it in '0'..'9' } == true) {
                    pos++
                }
            }

            return JsonNumber(input.substring(start, pos))
        }

        private fun <T> parseLiteral(literal: String, value: T): T {
            if (!input.startsWith(literal, pos)) {
                throw IllegalArgumentException("Invalid literal at index $pos, expected '$literal'")
            }
            pos += literal.length
            return value
        }

        private fun skipWhitespace() {
            while (pos < input.length) {
                when (input[pos]) {
                    ' ', '\t', '\r', '\n' -> pos++
                    else -> return
                }
            }
        }

        private fun expect(expected: Char) {
            val actual = peek()
            if (actual != expected) {
                throw IllegalArgumentException("Expected '$expected' at index $pos, found '${actual ?: "EOF"}'")
            }
            pos++
        }

        private fun peek(): Char? = if (pos < input.length) input[pos] else null
    }
}
