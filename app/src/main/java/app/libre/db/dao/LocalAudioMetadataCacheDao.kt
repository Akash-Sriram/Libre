package app.libre.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import app.libre.db.obj.LocalAudioMetadataCache

@Dao
interface LocalAudioMetadataCacheDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: LocalAudioMetadataCache)

    @Query("SELECT * FROM localAudioMetadataCache WHERE videoId = :videoId LIMIT 1")
    suspend fun getByVideoId(videoId: String): LocalAudioMetadataCache?

    @Query("SELECT * FROM localAudioMetadataCache WHERE localFilePath != ''")
    suspend fun getAll(): List<LocalAudioMetadataCache>

    @Query("SELECT videoId FROM localAudioMetadataCache")
    suspend fun getAllCachedIds(): List<String>

    /** Returns all entries that have a known local file path (used to restore the in-memory map on launch). */
    @Query("SELECT videoId, localFilePath FROM localAudioMetadataCache WHERE localFilePath != ''")
    suspend fun getAllLocalPaths(): List<VideoIdPath>

    /** Upserts just the videoId + localFilePath, leaving existing metadata untouched. */
    @Query("INSERT OR REPLACE INTO localAudioMetadataCache (videoId, localFilePath, title, uploader, thumbnailUrl, duration, cachedAtMs, fileSize, lastModifiedMs, album, addedAtMs) " +
           "VALUES (:videoId, :localFilePath, " +
           "COALESCE((SELECT title FROM localAudioMetadataCache WHERE videoId = :videoId), ''), " +
           "COALESCE((SELECT uploader FROM localAudioMetadataCache WHERE videoId = :videoId), ''), " +
           "COALESCE((SELECT thumbnailUrl FROM localAudioMetadataCache WHERE videoId = :videoId), ''), " +
           "COALESCE((SELECT duration FROM localAudioMetadataCache WHERE videoId = :videoId), 0), " +
           "COALESCE((SELECT cachedAtMs FROM localAudioMetadataCache WHERE videoId = :videoId), strftime('%s','now')*1000), " +
           "COALESCE((SELECT fileSize FROM localAudioMetadataCache WHERE videoId = :videoId), 0), " +
           "COALESCE((SELECT lastModifiedMs FROM localAudioMetadataCache WHERE videoId = :videoId), 0), " +
           "COALESCE((SELECT album FROM localAudioMetadataCache WHERE videoId = :videoId), ''), " +
           "COALESCE((SELECT addedAtMs FROM localAudioMetadataCache WHERE videoId = :videoId), 0))")
    suspend fun upsertPath(videoId: String, localFilePath: String)

    @Query(
        "UPDATE localAudioMetadataCache SET title = :title, uploader = :uploader, album = :album, " +
            "duration = CASE WHEN :duration > 0 THEN :duration ELSE duration END, " +
            "thumbnailUrl = CASE WHEN :thumbnailUrl != '' THEN :thumbnailUrl ELSE thumbnailUrl END, " +
            "fileSize = :fileSize, lastModifiedMs = :lastModifiedMs, cachedAtMs = :cachedAtMs, " +
            "addedAtMs = CASE WHEN addedAtMs > 0 THEN addedAtMs ELSE :lastModifiedMs END " +
            "WHERE videoId = :videoId"
    )
    suspend fun updateIncrementalMetadata(
        videoId: String,
        title: String,
        uploader: String,
        album: String,
        fileSize: Long,
        lastModifiedMs: Long,
        duration: Long = 0L,
        thumbnailUrl: String = "",
        cachedAtMs: Long = System.currentTimeMillis()
    )

    @Query("DELETE FROM localAudioMetadataCache WHERE videoId = :videoId")
    suspend fun deleteByVideoId(videoId: String)

    /** Removes entries whose stored file path no longer exists (stale after file deletion). */
    @Query("SELECT videoId, localFilePath FROM localAudioMetadataCache WHERE localFilePath != ''")
    suspend fun getAllForStalenessCheck(): List<VideoIdPath>

    @Query("DELETE FROM localAudioMetadataCache WHERE videoId = :videoId")
    suspend fun deleteStale(videoId: String)

    /** Removes any cached entries whose local file path does not start with the given directory prefix. */
    @Query("DELETE FROM localAudioMetadataCache WHERE localFilePath NOT LIKE :pathPrefix || '%'")
    suspend fun deletePathsOutsidePrefix(pathPrefix: String)

    /** Removes any cached call recordings or voice memos. */
    @Query("DELETE FROM localAudioMetadataCache WHERE localFilePath LIKE '%/Recordings/%' OR localFilePath LIKE '%/Call/%'")
    suspend fun deleteRecordings()
}

/** Lightweight projection used to restore the in-memory path map without loading full metadata. */
data class VideoIdPath(val videoId: String, val localFilePath: String)

