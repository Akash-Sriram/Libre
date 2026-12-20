package app.libre.api

import app.libre.api.obj.Channel
import app.libre.api.obj.ChannelTabResponse
import app.libre.api.obj.CommentsPage
import app.libre.api.obj.ContentItem
import app.libre.api.obj.Playlist
import app.libre.api.obj.MediaStream
import app.libre.api.obj.SearchResult
import app.libre.api.obj.StreamItem
import app.libre.api.obj.Streams
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.ResponseBody

private val BITRATE_SUFFIX_REGEX = Regex("_[0-9]+\\.(mp4|mp3)")

fun JioSaavnOfficialSong.toStreamItem(): StreamItem {
    val rawThumbnail = image ?: ""
    val thumbnail = rawThumbnail.replace("-150x150.", "-500x500.")
        .replace("-50x50.", "-500x500.")
    val uploaderName = moreInfo?.music ?: music ?: "JioSaavn"
    val finalAlbumId = moreInfo?.albumId ?: albumId ?: albumid ?: "unknown"
    val albumTitle = moreInfo?.album ?: album ?: "Single"
    val token = perma_url?.split("/")?.lastOrNull()?.takeIf { it.isNotBlank() }
    app.libre.helpers.JioSaavnHelper.cachePermaUrl(id, perma_url)
    val finalId = if (token != null) "${id}_$token" else id
    return StreamItem(
        url = "jsa_song_$finalId",
        type = StreamItem.TYPE_STREAM,
        title = title ?: name ?: "Unknown Title",
        thumbnail = thumbnail,
        uploaderName = uploaderName,
        uploaderUrl = "/channel/$finalAlbumId",
        uploaderAvatar = null,
        uploadedDate = year ?: "Unknown Date",
        shortDescription = null,
        duration = moreInfo?.duration?.toLongOrNull() ?: 0L,
        views = -1,
        uploaded = -1,
        uploaderVerified = false,
        isShort = false,
        albumName = albumTitle,
        albumId = if (finalAlbumId != "unknown") "jsa_album_$finalAlbumId" else null,
        source = "jiosaavn"
    )
}

fun JioSaavnOfficialSong.toContentItem(): ContentItem {
    val rawThumbnail = image ?: ""
    val thumbnail = rawThumbnail.replace("-150x150.", "-500x500.")
        .replace("-50x50.", "-500x500.")
    val uploaderName = moreInfo?.music ?: music ?: "JioSaavn"
    val finalAlbumId = moreInfo?.albumId ?: albumId ?: albumid ?: "unknown"
    val albumTitle = moreInfo?.album ?: album ?: "Single"
    val token = perma_url?.split("/")?.lastOrNull()?.takeIf { it.isNotBlank() }
    app.libre.helpers.JioSaavnHelper.cachePermaUrl(id, perma_url)
    val finalId = if (token != null) "${id}_$token" else id
    return ContentItem(
        url = "jsa_song_$finalId",
        type = StreamItem.TYPE_STREAM,
        thumbnail = thumbnail,
        title = title ?: name ?: "Unknown Title",
        uploaderUrl = "/channel/$finalAlbumId",
        uploaderAvatar = null,
        duration = moreInfo?.duration?.toLongOrNull() ?: 0L,
        views = -1,
        isShort = false,
        uploaderVerified = false,
        uploaderName = uploaderName,
        uploaded = year?.toLongOrNull() ?: -1L,
        source = "jiosaavn",
        albumName = albumTitle,
        albumId = if (finalAlbumId != "unknown") "jsa_album_$finalAlbumId" else null
    )
}

fun JioSaavnOfficialAlbumItem.toContentItem(): ContentItem {
    val rawThumbnail = image ?: ""
    val thumbnail = rawThumbnail.replace("-150x150.", "-500x500.")
        .replace("-50x50.", "-500x500.")
    val albumName = title ?: name ?: "Unknown Album"
    val artistName = artist ?: primaryArtists ?: music ?: "Unknown Artist"
    val token = perma_url?.split("/")?.lastOrNull()?.takeIf { it.isNotBlank() }
    app.libre.helpers.JioSaavnHelper.cachePermaUrl(id, perma_url)
    val finalId = if (token != null) "${id}_$token" else id
    return ContentItem(
        url = "jsa_album_$finalId",
        type = StreamItem.TYPE_PLAYLIST,
        thumbnail = thumbnail,
        title = albumName,
        name = albumName,
        uploaderUrl = null,
        uploaderAvatar = null,
        duration = 0,
        views = -1,
        isShort = false,
        uploaderVerified = false,
        uploaderName = artistName,
        uploaded = year?.toLongOrNull() ?: -1L,
        source = "jiosaavn"
    )
}

fun JioSaavnOfficialPlaylistItem.toContentItem(): ContentItem {
    val rawThumbnail = image ?: ""
    val thumbnail = rawThumbnail.replace("-150x150.", "-500x500.")
        .replace("-50x50.", "-500x500.")
    val playlistName = title ?: name ?: "Unknown Playlist"
    val token = perma_url?.split("/")?.lastOrNull()?.takeIf { it.isNotBlank() }
    app.libre.helpers.JioSaavnHelper.cachePermaUrl(id, perma_url)
    val finalId = if (token != null) "${id}_$token" else id
    return ContentItem(
        url = "jsa_playlist_$finalId",
        type = StreamItem.TYPE_PLAYLIST,
        thumbnail = thumbnail,
        title = playlistName,
        name = playlistName,
        uploaderUrl = null,
        uploaderAvatar = null,
        duration = 0,
        views = followerCount?.toLongOrNull() ?: -1L,
        isShort = false,
        uploaderVerified = false,
        uploaderName = firstname ?: "JioSaavn",
        uploaded = -1L,
        source = "jiosaavn"
    )
}

fun JioSaavnOfficialArtistItem.toContentItem(): ContentItem {
    val rawThumbnail = image ?: ""
    val thumbnail = rawThumbnail.replace("-150x150.", "-500x500.")
        .replace("-50x50.", "-500x500.")
    val artistName = name ?: title ?: "Unknown Artist"
    val token = perma_url?.split("/")?.lastOrNull()?.takeIf { it.isNotBlank() }
    app.libre.helpers.JioSaavnHelper.cachePermaUrl(id, perma_url)
    val finalId = if (token != null) "${id}_$token" else id
    return ContentItem(
        url = "/channel/$finalId",
        type = StreamItem.TYPE_CHANNEL,
        thumbnail = thumbnail,
        title = artistName,
        name = artistName,
        uploaderUrl = "/channel/$finalId",
        uploaderAvatar = null,
        duration = 0,
        views = followerCount?.toLongOrNull() ?: -1L,
        isShort = false,
        uploaderVerified = false,
        uploaderName = role ?: "Artist",
        uploaded = -1L,
        source = "jiosaavn"
    )
}


fun decryptJioSaavnUrl(encryptedUrl: String): String {
    val keyBytes = "38346591".toByteArray(Charsets.UTF_8)
    val secretKey = javax.crypto.spec.SecretKeySpec(keyBytes, "DES")
    val cipher = javax.crypto.Cipher.getInstance("DES/ECB/PKCS5Padding")
    cipher.init(javax.crypto.Cipher.DECRYPT_MODE, secretKey)
    val decodedBytes = android.util.Base64.decode(encryptedUrl, android.util.Base64.DEFAULT)
    val decryptedBytes = cipher.doFinal(decodedBytes)
    return String(decryptedBytes, Charsets.UTF_8).trim()
}

fun JioSaavnOfficialSong.toStreams(): Streams {
    val rawThumbnail = image ?: ""
    val thumbnail = rawThumbnail.replace("-150x150.", "-500x500.")
        .replace("-50x50.", "-500x500.")
    val uploaderName = moreInfo?.music ?: music ?: "JioSaavn"
    val finalAlbumId = moreInfo?.albumId ?: albumId ?: albumid ?: "unknown"
    val albumName = moreInfo?.album ?: album ?: "Single"
    
    val encryptedUrl = moreInfo?.encryptedMediaUrl ?: throw Exception("Encrypted URL is missing")
    val decryptedUrl = decryptJioSaavnUrl(encryptedUrl)
    
    // Generate different qualities from the template URL
    val stream320 = BITRATE_SUFFIX_REGEX.replace(decryptedUrl, "_320.mp4")
    val stream160 = BITRATE_SUFFIX_REGEX.replace(decryptedUrl, "_160.mp4")
    val stream96 = BITRATE_SUFFIX_REGEX.replace(decryptedUrl, "_96.mp4")
    
    val audioStreams = listOf(
        MediaStream(url = stream320, format = "M4A", quality = "320kbps", mimeType = "audio/mp4", bitrate = 320000, codec = "mp4a.40.2"),
        MediaStream(url = stream160, format = "M4A", quality = "160kbps", mimeType = "audio/mp4", bitrate = 160000, codec = "mp4a.40.2"),
        MediaStream(url = stream96, format = "M4A", quality = "96kbps", mimeType = "audio/mp4", bitrate = 96000, codec = "mp4a.40.2")
    )

    return Streams(
        title = title ?: name ?: "Unknown Title",
        description = "Album: $albumName | Year: ${year ?: ""}",
        uploader = uploaderName,
        uploaderUrl = "/channel/$finalAlbumId",
        uploaderAvatar = null,
        thumbnailUrl = thumbnail,
        duration = moreInfo.duration?.toLongOrNull() ?: 0L,
        audioStreams = audioStreams,
        videoStreams = emptyList(),
        relatedStreams = emptyList(),
        subtitles = emptyList(),
        livestream = false,
        uploaderVerified = false
    )
}

class JioSaavnMediaServiceRepository : MediaServiceRepository {
    override fun getTrendingCategories(): List<TrendingCategory> = emptyList()

    override suspend fun getTrending(region: String, category: TrendingCategory): List<StreamItem> = emptyList()

    private fun parseSongDetails(responseBody: ResponseBody): JioSaavnOfficialSong? {
        val raw = responseBody.string().trim()
        if (raw.isEmpty() || raw.startsWith("[")) {
            // JioSaavn returns "[]" when a track or token is invalid/not found
            return null
        }
        val jsonElement = runCatching { JsonHelper.json.parseToJsonElement(raw) }.getOrNull() ?: return null
        if (jsonElement !is JsonObject) return null
        val status = (jsonElement["status"] as? JsonPrimitive)?.contentOrNull
        if (status == "failure") return null

        for ((_, element) in jsonElement) {
            if (element is JsonObject && element.containsKey("id")) {
                val song = runCatching {
                    JsonHelper.json.decodeFromJsonElement(JioSaavnOfficialSong.serializer(), element)
                }.getOrNull()
                if (song != null && !song.id.isNullOrBlank()) {
                    return song
                }
            }
        }
        return null
    }

    override suspend fun getStreams(videoId: String): Streams {
        val fullId = videoId.removePrefix("jsa_song_").removePrefix("jsa:")
        val lastUnderscore = fullId.lastIndexOf('_')
        // Only split PID_TOKEN when fullId is longer than a bare 8-char PID (PIDs like x2z_VPDG contain '_')
        val hasTokenSplit = lastUnderscore > 0 && fullId.length > 10
        val id = if (hasTokenSplit) fullId.substring(0, lastUnderscore) else fullId
        val token = if (hasTokenSplit && lastUnderscore < fullId.lastIndex) fullId.substring(lastUnderscore + 1) else ""

        var song: JioSaavnOfficialSong? = null
        if (id.isNotEmpty()) {
            try {
                song = parseSongDetails(api.getSongDetails(pids = id))
            } catch (e: Exception) {
                android.util.Log.w("JioSaavn", "Failed to fetch song details by pid: $id", e)
            }
        }
        if (song == null && token.isNotEmpty()) {
            try {
                song = parseSongDetails(api.getSongDetailsByToken(token = token))
            } catch (e: Exception) {
                android.util.Log.w("JioSaavn", "Failed to fetch song details by token: $token", e)
            }
        }
        if (song == null && token.isEmpty() && id.isNotEmpty()) {
            try {
                song = parseSongDetails(api.getSongDetailsByToken(token = id))
            } catch (e: Exception) {
                android.util.Log.w("JioSaavn", "Failed to fetch song details by fallback token: $id", e)
            }
        }

        val resolvedSong = song ?: throw Exception("Song is unavailable on JioSaavn")
        return resolvedSong.toStreams()
    }

    override suspend fun getComments(videoId: String): CommentsPage =
        CommentsPage(emptyList(), false, null, 0)



    override suspend fun getCommentsNextPage(videoId: String, nextPage: String): CommentsPage =
        CommentsPage(emptyList(), false, null, 0)

    override suspend fun getSearchResults(searchQuery: String, filter: String): SearchResult {
        val contentItems = when (filter) {
            "channels", "music_artists", "jiosaavn_artists" -> {
                val response = api.searchArtists(query = searchQuery, limit = 30, page = 1)
                response.results?.map { it.toContentItem() } ?: emptyList()
            }
            "playlists", "music_playlists", "jiosaavn_playlists" -> {
                val response = api.searchPlaylists(query = searchQuery, limit = 30, page = 1)
                response.results?.map { it.toContentItem() } ?: emptyList()
            }
            "music_albums", "jiosaavn_albums" -> {
                val response = api.searchAlbums(query = searchQuery, limit = 30, page = 1)
                response.results?.map { it.toContentItem() } ?: emptyList()
            }
            else -> {
                val response = api.searchSongs(query = searchQuery, limit = 30, page = 1)
                response.results?.map { it.toContentItem() } ?: emptyList()
            }
        }
        return SearchResult(
            items = contentItems,
            nextpage = if (contentItems.isNotEmpty()) "2" else null,
            suggestion = null,
            corrected = false
        )
    }
 
    override suspend fun getSearchResultsNextPage(
        searchQuery: String,
        filter: String,
        nextPage: String
    ): SearchResult {
        val pageNum = nextPage.toIntOrNull() ?: 1
        val contentItems = when (filter) {
            "channels", "music_artists", "jiosaavn_artists" -> {
                val response = api.searchArtists(query = searchQuery, limit = 30, page = pageNum)
                response.results?.map { it.toContentItem() } ?: emptyList()
            }
            "playlists", "music_playlists", "jiosaavn_playlists" -> {
                val response = api.searchPlaylists(query = searchQuery, limit = 30, page = pageNum)
                response.results?.map { it.toContentItem() } ?: emptyList()
            }
            "music_albums", "jiosaavn_albums" -> {
                val response = api.searchAlbums(query = searchQuery, limit = 30, page = pageNum)
                response.results?.map { it.toContentItem() } ?: emptyList()
            }
            else -> {
                val response = api.searchSongs(query = searchQuery, limit = 30, page = pageNum)
                response.results?.map { it.toContentItem() } ?: emptyList()
            }
        }
        return SearchResult(
            items = contentItems,
            nextpage = if (contentItems.isNotEmpty()) (pageNum + 1).toString() else null,
            suggestion = null,
            corrected = false
        )
    }

    override suspend fun getSuggestions(query: String): List<String> {
        val response = api.searchSongs(query = query, limit = 7, page = 1)
        return response.results?.mapNotNull { it.title } ?: emptyList()
    }

    override suspend fun getChannel(channelId: String): Channel =
        Channel(channelId, "JioSaavn", null, null, null, null, 0, false, emptyList(), emptyList())

    override suspend fun getChannelTab(data: String, nextPage: String?): ChannelTabResponse =
        ChannelTabResponse(emptyList(), null)

    override suspend fun getChannelByName(channelName: String): Channel =
        Channel(null, channelName, null, null, null, null, 0, false, emptyList(), emptyList())

    override suspend fun getChannelNextPage(channelId: String, nextPage: String): Channel =
        Channel(channelId, "JioSaavn", null, null, null, null, 0, false, emptyList(), emptyList())

    private fun upscaleThumb(raw: String?): String =
        raw?.replace("-150x150.", "-500x500.")?.replace("-50x50.", "-500x500.").orEmpty()

    private fun albumToPlaylist(album: JioSaavnOfficialAlbumResponse, playlistId: String): Playlist {
        val streamItems = album.songs.orEmpty().map { it.toStreamItem() }
        return Playlist(
            name = album.title ?: album.name ?: "Unknown JioSaavn Album",
            description = "Album | Year: ${album.year ?: "Unknown"}",
            thumbnailUrl = upscaleThumb(album.image),
            bannerUrl = null,
            nextpage = null,
            uploader = album.artist ?: album.primaryArtists ?: "JioSaavn",
            uploaderUrl = "/channel/$playlistId",
            uploaderAvatar = null,
            videos = streamItems.size,
            relatedStreams = streamItems
        )
    }

    private fun listToPlaylist(list: JioSaavnOfficialPlaylistResponse, playlistId: String): Playlist {
        val streamItems = list.list.orEmpty().map { it.toStreamItem() }
        return Playlist(
            name = list.title ?: list.name ?: "Unknown JioSaavn Playlist",
            description = "",
            thumbnailUrl = upscaleThumb(list.image),
            bannerUrl = null,
            nextpage = null,
            uploader = "JioSaavn",
            uploaderUrl = "/channel/$playlistId",
            uploaderAvatar = null,
            videos = streamItems.size,
            relatedStreams = streamItems
        )
    }

    override suspend fun getPlaylist(playlistId: String): Playlist {
        val (cleanId, isAlbum, isPlaylist) = when {
            playlistId.startsWith("jsa_album_") -> Triple(playlistId.substring(10), true, false)
            playlistId.startsWith("jsa_playlist_") -> Triple(playlistId.substring(13), false, true)
            playlistId.startsWith("jsa_") -> Triple(playlistId.substring(4), false, false)
            else -> Triple(playlistId, false, false)
        }

        val underscoreIdx = cleanId.indexOf('_')
        val idPart = if (underscoreIdx != -1) cleanId.substring(0, underscoreIdx) else cleanId
        val tokenPart = if (underscoreIdx != -1) cleanId.substring(underscoreIdx + 1) else ""
        val internalId = idPart.ifEmpty { cleanId }
        val isNumeric = internalId.isNotEmpty() && internalId.all { it.isDigit() }
        val fallbackToken = tokenPart.takeIf { it.isNotEmpty() && it != internalId }

        suspend fun fetchAlbum(): Playlist {
            return try {
                val res = if (isNumeric) api.getAlbumDetails(albumId = internalId)
                else api.getAlbumDetailsByToken(token = internalId)
                albumToPlaylist(res, playlistId)
            } catch (e: Exception) {
                if (fallbackToken != null) albumToPlaylist(api.getAlbumDetailsByToken(token = fallbackToken), playlistId)
                else throw e
            }
        }

        suspend fun fetchList(): Playlist {
            return try {
                val res = if (isNumeric) api.getPlaylistDetails(listId = internalId)
                else api.getPlaylistDetailsByToken(token = internalId)
                listToPlaylist(res, playlistId)
            } catch (e: Exception) {
                if (fallbackToken != null) listToPlaylist(api.getPlaylistDetailsByToken(token = fallbackToken), playlistId)
                else throw e
            }
        }

        return when {
            isAlbum -> fetchAlbum()
            isPlaylist -> fetchList()
            else -> runCatching { fetchAlbum() }
                .getOrElse { fetchList() }
        }
    }

    override suspend fun getPlaylistNextPage(playlistId: String, nextPage: String): Playlist =
        Playlist("JioSaavn Playlist", null, null, null, null, null, null, null, 0, emptyList())

    companion object {
        const val JIOSAAVN_OFFICIAL_URL = "https://www.jiosaavn.com/"

        val api by resettableLazy(RetrofitInstance.apiLazyMgr) {
            RetrofitInstance.buildRetrofitInstance<JioSaavnApi>(JIOSAAVN_OFFICIAL_URL)
        }
    }
}
