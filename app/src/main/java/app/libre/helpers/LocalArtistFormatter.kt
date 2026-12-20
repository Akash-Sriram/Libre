package app.libre.helpers

import java.util.Locale

/**
 * Pure artist credit splitting, variant canonicalization, and track-number formatting helpers.
 */
object LocalArtistFormatter {
    private val ARTIST_TAG_SPLIT_REGEX = Regex(
        """[\u0000,;|\n]+|\\+|\s*/\s*|\s+(?:&|feat\.?|ft\.?|with|and|x)\s+""",
        RegexOption.IGNORE_CASE
    )
    private val TOPIC_SUFFIX_REGEX = Regex("""\s*-\s*Topic\b""", RegexOption.IGNORE_CASE)
    private val COMPACT_KEY_REGEX = Regex("""[^a-z0-9]""")
    private val LEADING_TRACK_CHECK_REGEX = Regex("""^\d{1,3}[\s.\-_]""")

    /** Strips YouTube auto-generated " - Topic" suffix and trims whitespace. */
    fun stripTopicSuffix(raw: String?): String =
        raw?.replace(TOPIC_SUFFIX_REGEX, "")?.trim().orEmpty()

    /**
     * Splits multi-artist credit strings (delimited by `,`, `;`, `/`, `\`, null byte,
     * `&`, `feat.` / `ft.`) into clean individual artist names.
     */
    fun splitArtists(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw
            .split(ARTIST_TAG_SPLIT_REGEX)
            .map { stripTopicSuffix(it) }
            .filter {
                it.isNotEmpty() &&
                    !it.equals("various", ignoreCase = true) &&
                    !it.equals("various artists", ignoreCase = true) &&
                    !it.equals("unknown artist", ignoreCase = true)
            }
    }

    /** Returns a canonical punctuation/whitespace-folded key for matching artist variants like "A.M. Rajah" == "A. M. Rajah". */
    fun canonicalArtistKey(artist: String): String =
        artist.lowercase(Locale.US).replace(COMPACT_KEY_REGEX, "")

    /** Picks the cleaner human-readable variant between two equivalent artist names (prefers spaced initials over unspaced/lowercase). */
    fun pickCanonicalArtistName(currentBest: String, candidate: String): String {
        val bestUpper = currentBest.count { it.isUpperCase() }
        val candUpper = candidate.count { it.isUpperCase() }
        return when {
            candUpper > bestUpper -> candidate
            candUpper == bestUpper && candidate.length > currentBest.length -> candidate
            else -> currentBest
        }
    }

    /**
     * Extracts deduplicated individual artists across one or more credit fields
     * (`artist`, `uploaderName`, `albumArtist`).
     */
    fun extractUniqueArtists(vararg rawCredits: String?): List<String> {
        val byKey = linkedMapOf<String, String>()
        for (raw in rawCredits) {
            for (artist in splitArtists(raw)) {
                val key = canonicalArtistKey(artist).ifEmpty { artist.lowercase(Locale.US) }
                val existing = byKey[key]
                byKey[key] = if (existing == null) artist else pickCanonicalArtistName(existing, artist)
            }
        }
        return byKey.values.toList()
    }

    fun normalizeArtistString(raw: String?): String? {
        val parts = splitArtists(raw)
        if (parts.isEmpty()) return raw?.trim()?.takeIf { it.isNotBlank() }
        return parts.joinToString(", ")
    }

    /**
     * Formats a song title with a 2-digit track number prefix (e.g. "02. Song Title").
     */
    fun formatTitleWithTrackNumber(title: String, trackNumber: Int?): String {
        if (trackNumber == null || trackNumber <= 0) return title
        val cleanTitle = title.trim()
        if (LEADING_TRACK_CHECK_REGEX.containsMatchIn(cleanTitle)) {
            return cleanTitle
        }
        val prefix = String.format(Locale.US, "%02d. ", trackNumber)
        return "$prefix$cleanTitle"
    }
}
