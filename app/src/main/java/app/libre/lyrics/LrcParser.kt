package app.libre.lyrics

data class SyncedLine(val timeMs: Long, val text: String)

/**
 * Pure parser for standard LRC (`[mm:ss.xx]`) and Apple-style (`start_ms:`) synced lyrics.
 */
object LrcParser {
    private val OFFSET_REGEX = Regex("""\[offset:\s*([+-]?\d+)\]""", RegexOption.IGNORE_CASE)
    private val TIME_TAG_REGEX = Regex("""\[(\d+):(\d+)(?:\.(\d+))?\]""")

    fun hasSyncedTimestamps(text: String): Boolean =
        TIME_TAG_REGEX.containsMatchIn(text) ||
            text.contains("start_ms:") ||
            text.contains("start_ms :")

    fun parse(lrcText: String): List<SyncedLine> {
        val lines = mutableListOf<SyncedLine>()
        if (lrcText.contains("start_ms:") || lrcText.contains("start_ms :")) {
            var currentText = ""
            var currentStartMs: Long? = null
            lrcText.split("\n").forEach { line ->
                val trimmed = line.trim()
                if (trimmed.startsWith("- text:") || trimmed.startsWith("text:")) {
                    currentText = trimmed.substringAfter("text:")
                        .trim()
                        .removeSurrounding("\"")
                        .removeSurrounding("'")
                } else if (trimmed.startsWith("start_ms:") || trimmed.startsWith("start_ms :")) {
                    currentStartMs = trimmed.substringAfter("start_ms:").trim().toLongOrNull()
                }
                val startMs = currentStartMs
                if (startMs != null) {
                    lines.add(SyncedLine(startMs, currentText))
                    currentText = ""
                    currentStartMs = null
                }
            }
        } else {
            val offsetMs = OFFSET_REGEX.find(lrcText)?.groupValues?.get(1)?.toLongOrNull() ?: 0L

            lrcText.split("\n").forEach { rawLine ->
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("[ti:") || line.startsWith("[ar:") ||
                    line.startsWith("[al:") || line.startsWith("[by:") || line.startsWith("[offset:")
                ) {
                    return@forEach
                }

                val matches = TIME_TAG_REGEX.findAll(line).toList()
                if (matches.isNotEmpty()) {
                    val text = line.replace(TIME_TAG_REGEX, "").trim()
                    matches.forEach { match ->
                        val min = match.groupValues[1].toLongOrNull() ?: 0L
                        val sec = match.groupValues[2].toLongOrNull() ?: 0L
                        val msStr = match.groupValues[3]
                        var ms = msStr.toLongOrNull() ?: 0L
                        ms = when (msStr.length) {
                            1 -> ms * 100
                            2 -> ms * 10
                            3 -> ms
                            else -> msStr.take(3).toLongOrNull() ?: 0L
                        }
                        val timeMs = ((min * 60 + sec) * 1000 + ms + offsetMs).coerceAtLeast(0L)
                        lines.add(SyncedLine(timeMs, text))
                    }
                }
            }
        }
        return lines.sortedBy { it.timeMs }
    }
}
