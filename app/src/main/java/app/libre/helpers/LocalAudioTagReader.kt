package app.libre.helpers

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import java.io.File
import java.io.FileInputStream
import kotlin.math.pow

data class AudioTechInfo(
    val codec: String,
    val bitrateKbps: Int,
    val sampleRateHz: Int,
    val channelCount: Int,
    val fileSizeBytes: Long,
    val filePath: String
)

/**
 * Lightweight, dependency-free tag & technical metadata reader for local audio files.
 * Reads ReplayGain / R128 loudness tags and audio stream technical properties.
 */
object LocalAudioTagReader {

    fun readAudioTechInfo(filePath: String): AudioTechInfo? {
        val file = File(filePath)
        if (!file.exists() || !file.isFile) return null

        var mime = ""
        var bitrateBps = 0
        var sampleRate = 0
        var channels = 0

        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(filePath)
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val trackMime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (trackMime.startsWith("audio/")) {
                    mime = trackMime
                    if (fmt.containsKey(MediaFormat.KEY_BIT_RATE)) {
                        bitrateBps = fmt.getInteger(MediaFormat.KEY_BIT_RATE)
                    }
                    if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                        sampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    }
                    if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                        channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                    break
                }
            }
        } catch (_: Exception) {
            // Fall through to MediaMetadataRetriever fallback
        } finally {
            runCatching { extractor.release() }
        }

        if (bitrateBps <= 0) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(filePath)
                bitrateBps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0
            } catch (_: Exception) {
            } finally {
                runCatching { retriever.release() }
            }
        }

        val ext = file.extension.uppercase()
        val friendlyCodec = when {
            mime.contains("mp4a", ignoreCase = true) -> "AAC (${ext.ifBlank { "M4A" }})"
            mime.contains("mpeg", ignoreCase = true) -> "MP3"
            mime.contains("flac", ignoreCase = true) -> "FLAC"
            mime.contains("opus", ignoreCase = true) -> "Opus"
            mime.contains("vorbis", ignoreCase = true) -> "Vorbis"
            mime.isNotBlank() -> mime.removePrefix("audio/").uppercase()
            else -> ext.ifBlank { "Audio" }
        }

        return AudioTechInfo(
            codec = friendlyCodec,
            bitrateKbps = if (bitrateBps > 0) bitrateBps / 1000 else 0,
            sampleRateHz = sampleRate,
            channelCount = channels,
            fileSizeBytes = file.length(),
            filePath = file.absolutePath
        )
    }

    private const val MAX_HEADER_BYTES = 262_144 // 256 KB bounded scan
    private val REPLAYGAIN_REGEX = Regex(
        """(?i)(?:REPLAYGAIN_TRACK_GAIN|replaygain_track_gain)\x00*[^0-9+\-\r\n]{0,16}([+-]?\d+(?:\.\d+)?)\s*(?:dB)?"""
    )
    private val R128_REGEX = Regex(
        """(?i)R128_TRACK_GAIN\x00*[^0-9+\-\r\n]{0,8}([+-]?\d+)"""
    )

    fun readReplayGainDb(filePath: String): Float? {
        val file = File(filePath)
        if (!file.exists() || !file.isFile) return null
        val bytes = runCatching {
            FileInputStream(file).use { input ->
                val len = minOf(file.length(), MAX_HEADER_BYTES.toLong()).toInt()
                val buf = ByteArray(len)
                var readTotal = 0
                while (readTotal < len) {
                    val n = input.read(buf, readTotal, len - readTotal)
                    if (n <= 0) break
                    readTotal += n
                }
                if (readTotal == len) buf else buf.copyOf(readTotal)
            }
        }.getOrNull() ?: return null

        val headerText = String(bytes, Charsets.ISO_8859_1)
        REPLAYGAIN_REGEX.find(headerText)?.groupValues?.getOrNull(1)?.toFloatOrNull()?.let { db ->
            return db.coerceIn(-24f, 18f)
        }
        R128_REGEX.find(headerText)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { q78 ->
            // R128_TRACK_GAIN is Q7.8 fixed-point dB relative to -23 LUFS; ReplayGain reference is -18 LUFS (+5 dB)
            val db = (q78 / 256f) + 5f
            return db.coerceIn(-24f, 18f)
        }
        return null
    }

    fun parseReplayGainDb(rawValue: String?): Float? {
        if (rawValue.isNullOrBlank()) return null
        val match = Regex("""([+-]?\d+(?:\.\d+)?)""").find(rawValue) ?: return null
        return match.groupValues[1].toFloatOrNull()?.coerceIn(-24f, 18f)
    }

    fun computeVolumeMultiplier(gainDb: Float?): Float {
        if (gainDb == null) return 1f
        return 10f.pow(gainDb / 20f).coerceIn(0.15f, 1f)
    }
}
