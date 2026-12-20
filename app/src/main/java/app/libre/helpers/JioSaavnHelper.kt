package app.libre.helpers

import android.widget.ImageView
import androidx.core.view.isVisible
import app.libre.api.RetrofitInstance
import app.libre.api.obj.Streams
import app.libre.databinding.CustomExoPlayerViewTemplateBinding
import app.libre.enums.ShareObjectType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

object JioSaavnHelper {

    private val BARE_JIOSAAVN_PID_REGEX = Regex("^[A-Za-z0-9_-]{8}$")
    private val permaUrlCache = ConcurrentHashMap<String, String>()
    private val jioSaavnApi by lazy {
        RetrofitInstance.buildRetrofitInstance<app.libre.api.JioSaavnApi>("https://www.jiosaavn.com/")
    }

    fun isJioSaavn(videoId: String?, isOffline: Boolean = false): Boolean {
        if (videoId == null || isOffline) return false
        val trimmed = videoId.trim()
        return trimmed.startsWith("jsa_") ||
            trimmed.startsWith("jsa:") ||
            trimmed.contains("jiosaavn.com") ||
            (!trimmed.startsWith("/") && BARE_JIOSAAVN_PID_REGEX.matches(trimmed))
    }

    /**
     * Caches the authentic JioSaavn `perma_url` (e.g. `https://www.jiosaavn.com/song/slug/CFoRbiJgc3Q`)
     * keyed by both its internal PID and web token so share links use the real URL.
     */
    internal fun clearPermaUrlCacheForTesting() {
        permaUrlCache.clear()
    }

    fun cachePermaUrl(id: String?, permaUrl: String?) {
        val cleanUrl = permaUrl?.trim()?.takeIf { it.startsWith("http") && it.contains("jiosaavn.com") } ?: return
        id?.trim()?.takeIf { it.isNotEmpty() }?.let { permaUrlCache[it] = cleanUrl }
        cleanUrl.substringAfterLast('/').takeIf { it.isNotBlank() }?.let { token ->
            permaUrlCache[token] = cleanUrl
        }
    }

    /**
     * Strips internal `jsa_*` / `jsa:` prefixes without splitting underscores inside the PID
     * (e.g. `x2z_VPDG` stays `x2z_VPDG`, while `x2z_VPDG_CFoRbiJgc3Q` extracts `CFoRbiJgc3Q`).
     */
    fun extractShareToken(rawId: String): String {
        val clean = rawId.trim()
            .removePrefix("jsa_song_")
            .removePrefix("jsa_album_")
            .removePrefix("jsa_playlist_")
            .removePrefix("jsa_artist_")
            .removePrefix("jsa:")
            .removePrefix("jsa_")
        if (BARE_JIOSAAVN_PID_REGEX.matches(clean)) return clean
        val trailing = clean.substringAfterLast('_', "")
        return if (trailing.length >= 10) trailing else clean
    }

    /**
     * Builds a clean JioSaavn share URL, preferring a cached `perma_url` and falling back
     * to a properly formatted URL with the full untruncated token.
     */
    fun buildShareUrl(
        rawId: String,
        shareObjectType: ShareObjectType = ShareObjectType.VIDEO
    ): String {
        val trimmed = rawId.trim()
        if (trimmed.startsWith("http") && trimmed.contains("jiosaavn.com")) {
            return trimmed
        }
        val clean = trimmed
            .removePrefix("jsa_song_")
            .removePrefix("jsa_album_")
            .removePrefix("jsa_playlist_")
            .removePrefix("jsa_artist_")
            .removePrefix("jsa:")
            .removePrefix("jsa_")
        val token = extractShareToken(trimmed)
        permaUrlCache[clean]?.let { return it }
        permaUrlCache[token]?.let { return it }

        return when {
            trimmed.startsWith("jsa_album_") -> "https://www.jiosaavn.com/album/album/$token"
            trimmed.startsWith("jsa_playlist_") -> "https://www.jiosaavn.com/featured/playlist/$token"
            shareObjectType == ShareObjectType.CHANNEL -> "https://www.jiosaavn.com/artist/artist/$token"
            else -> "https://www.jiosaavn.com/song/track/$token"
        }
    }

    /**
     * Resolves the authentic JioSaavn `perma_url` via `song.getDetails` if only an 8-char PID is known.
     */
    suspend fun resolveShareUrl(
        rawId: String,
        shareObjectType: ShareObjectType = ShareObjectType.VIDEO
    ): String {
        val initial = buildShareUrl(rawId, shareObjectType)
        if (shareObjectType != ShareObjectType.VIDEO ||
            !initial.startsWith("https://www.jiosaavn.com/song/track/")
        ) {
            return initial
        }
        val token = extractShareToken(rawId)
        if (!BARE_JIOSAAVN_PID_REGEX.matches(token)) return initial

        return withContext(Dispatchers.IO) {
            runCatching {
                val resp = jioSaavnApi.getSongDetails(pids = token)
                val body = resp.string()
                val match = Regex(""""perma_url"\s*:\s*"([^"]+)"""").find(body)
                val permaUrl = match?.groupValues?.get(1)?.replace("\\/", "/")
                if (!permaUrl.isNullOrBlank()) {
                    cachePermaUrl(token, permaUrl)
                    permaUrl
                } else {
                    initial
                }
            }.getOrDefault(initial)
        }
    }

    fun setupAudioOnlyThumbnail(playerBackgroundBinding: CustomExoPlayerViewTemplateBinding, streams: Streams) {
        if (streams.videoStreams.isEmpty()) {
            playerBackgroundBinding.exoArtwork.scaleType = ImageView.ScaleType.CENTER_CROP
            playerBackgroundBinding.exoArtwork.isVisible = true
            playerBackgroundBinding.exoShutter.isVisible = false
            ImageHelper.loadImage(streams.thumbnailUrl, playerBackgroundBinding.exoArtwork)
        } else {
            playerBackgroundBinding.exoArtwork.isVisible = false
            playerBackgroundBinding.exoShutter.isVisible = true
        }
    }

    fun resetPlayerDefaults(playerBackgroundBinding: CustomExoPlayerViewTemplateBinding) {
        playerBackgroundBinding.exoArtwork.isVisible = false
        playerBackgroundBinding.exoShutter.isVisible = true
    }

}
