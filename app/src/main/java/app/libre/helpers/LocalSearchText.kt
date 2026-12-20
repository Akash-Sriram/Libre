package app.libre.helpers

import java.util.Locale
import kotlin.math.abs

/**
 * Pure text normalization, transliteration folding, and fuzzy token matching helpers
 * shared across local indexing, offline filtering, and search suggestions.
 */
object LocalSearchText {
    private val TRACK_NUM_PREFIX_REGEX = Regex("""^\d+[\s._-]+""")
    private val BRACKET_TAG_REGEX = Regex("""\[.*?\]""")
    private val PAREN_FEAT_REGEX = Regex("""\(feat\.?.*?\)""")
    private val PAREN_FT_REGEX = Regex("""\(ft\.?.*?\)""")
    private val PAREN_WITH_REGEX = Regex("""\(with.*?\)""")
    private val PAREN_PROD_REGEX = Regex("""\(prod\.?.*?\)""")
    private val FROM_MOVIE_REGEX = Regex("""(?i)\(from\s+.*?\)|\[from\s+.*?\]|\bfrom\s+["'].*?["']""")
    private val DOMAIN_TLD_REGEX = Regex("""\.(?:com|org|net|dev|in|io|co|me|cc|info)\b""")
    private val MUSIC_SITE_REGEX = Regex("""\b(masstamilan|starmusiq|sensongs|isaimini|tamiltunes|128kbps|320kbps|official|audio|video|lyric|lyrics)\b""")
    private val NON_ALNUM_REGEX = Regex("""[^a-z0-9 ]""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")
    private val DUPLICATE_CHARS_REGEX = Regex("""([a-z])\1+""")

    private val STOPWORDS = hashSetOf(
        "the", "a", "an", "and", "or", "of", "in", "on", "at", "to", "for", "with",
        "by", "from", "feat", "ft", "featuring", "official", "audio", "video", "music",
        "remix", "version", "original", "edit", "mix", "soundtrack", "ost",
        "topic", "channel", "subject"
    )

    fun normalizeTitle(raw: String): String {
        return raw
            .lowercase(Locale.US)
            .replace(TRACK_NUM_PREFIX_REGEX, "")
            .replace(BRACKET_TAG_REGEX, "")
            .replace(PAREN_FEAT_REGEX, "")
            .replace(PAREN_FT_REGEX, "")
            .replace(PAREN_WITH_REGEX, "")
            .replace(PAREN_PROD_REGEX, "")
            .replace(FROM_MOVIE_REGEX, " ")
            .replace(DOMAIN_TLD_REGEX, " ")
            .replace(MUSIC_SITE_REGEX, " ")
            .replace(NON_ALNUM_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    /**
     * Folds transliteration & doubled-vowel variants (e.g. "Thaandavam" -> "tandavam",
     * "thandavam" -> "tandavam") for spelling-tolerant search filtering.
     */
    fun foldSearchText(raw: String): String {
        return raw.lowercase(Locale.US)
            .replace("aa", "a")
            .replace("ee", "i")
            .replace("oo", "u")
            .replace("ou", "o")
            .replace("ow", "o")
            .replace("th", "t")
            .replace("dh", "d")
            .replace("bh", "b")
            .replace("ph", "f")
            .replace("zh", "z")
            .replace("sh", "s")
            .replace(NON_ALNUM_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    /**
     * Checks whether [haystack] contains all terms in [query], either directly or under
     * transliteration folding ([foldSearchText]).
     */
    fun matchesFoldedQuery(haystack: String, query: String): Boolean {
        val q = query.trim().lowercase(Locale.US)
        if (q.isEmpty()) return true
        val h = haystack.lowercase(Locale.US)
        val rawTerms = q.split(MULTI_SPACE_REGEX).filter { it.isNotEmpty() }
        if (rawTerms.all { h.contains(it) }) return true
        val foldedH = foldSearchText(h)
        val foldedTerms = foldSearchText(q).split(MULTI_SPACE_REGEX).filter { it.isNotEmpty() }
        return foldedTerms.isNotEmpty() && foldedTerms.all { foldedH.contains(it) }
    }

    fun extractSignificantTokens(text: String): Set<String> {
        val tokens = text.split(" ")
            .map { it.trim() }
            .filter { it.length >= 2 }
        val filtered = tokens.filterNot { it in STOPWORDS }
        return (if (filtered.isNotEmpty()) filtered else tokens).toSet()
    }

    private fun collapseDuplicateChars(text: String): String =
        text.replace(DUPLICATE_CHARS_REGEX, "$1")

    private fun levenshteinDistance(s1: String, s2: String): Int {
        val dp = IntArray(s2.length + 1) { it }
        for (i in 1..s1.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..s2.length) {
                val temp = dp[j]
                dp[j] = if (s1[i - 1] == s2[j - 1]) prev else minOf(prev, dp[j], dp[j - 1]) + 1
                prev = temp
            }
        }
        return dp[s2.length]
    }

    fun areTokensFuzzyEqual(t1: String, t2: String): Boolean {
        if (t1 == t2) return true
        val c1 = collapseDuplicateChars(t1).replace("thth", "th").replace("chch", "ch").replace("shsh", "sh")
        val c2 = collapseDuplicateChars(t2).replace("thth", "th").replace("chch", "ch").replace("shsh", "sh")
        if (c1 == c2) return true
        val minLen = minOf(t1.length, t2.length)
        if (minLen >= 4 && abs(t1.length - t2.length) <= 1 && levenshteinDistance(t1, t2) <= 1) {
            return true
        }
        if (minLen >= 5 && abs(t1.length - t2.length) <= 2 && levenshteinDistance(t1, t2) <= 2) {
            return true
        }
        return false
    }

    fun countMatchedTokens(tokensA: Set<String>, tokensB: Set<String>): Int =
        tokensA.count { a -> tokensB.any { b -> areTokensFuzzyEqual(a, b) } }

    fun areTokensCompatible(artistA: String, artistB: String): Boolean {
        val tokensA = extractSignificantTokens(artistA)
        val tokensB = extractSignificantTokens(artistB)
        return tokensA.any { a -> tokensB.any { b -> areTokensFuzzyEqual(a, b) } }
    }
}
