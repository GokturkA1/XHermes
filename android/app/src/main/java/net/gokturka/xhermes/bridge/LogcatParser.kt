package net.gokturka.xhermes.bridge

import org.json.JSONObject

/**
 * Parses Android `logcat -v threadtime` lines into structured XHermes log entries.
 */
object LogcatParser {
    private val THREADTIME_REGEX = Regex(
        """^(\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}\.\d{3})\s+(\d+)\s+(\d+)\s+([VDIWEFA])\s+([^:]+):\s*(.*)$"""
    )

    fun parseLine(line: String): JSONObject? {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("---------")) return null
        val m = THREADTIME_REGEX.matchEntire(trimmed)
        if (m != null) {
            val ts = m.groupValues[1]
            val pid = m.groupValues[2].toIntOrNull() ?: 0
            val lvlChar = m.groupValues[4]
            val tag = m.groupValues[5].trim()
            val msg = m.groupValues[6]
            val level = when (lvlChar) {
                "E", "F", "A" -> "error"
                "W" -> "warn"
                "D", "V" -> "debug"
                else -> "info"
            }
            val category = when {
                tag.contains("FFI", ignoreCase = true) || msg.contains("FFI", ignoreCase = true) -> "ffi"
                tag.contains("ReactNativeJS", ignoreCase = true) -> "js"
                tag.contains("XHermes", ignoreCase = true) -> "xhermes"
                else -> "system"
            }
            return JSONObject().apply {
                put("timestamp", ts)
                put("ts", System.currentTimeMillis())
                put("pid", pid)
                put("level", level)
                put("tag", tag)
                put("category", category)
                put("message", msg)
            }
        }
        return JSONObject().apply {
            put("timestamp", "")
            put("ts", System.currentTimeMillis())
            put("pid", 0)
            put("level", "info")
            put("tag", "logcat")
            put("category", "system")
            put("message", trimmed)
        }
    }
}
