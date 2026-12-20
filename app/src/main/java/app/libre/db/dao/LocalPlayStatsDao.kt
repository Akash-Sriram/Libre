package app.libre.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import app.libre.db.obj.LocalPlayStats

@Dao
interface LocalPlayStatsDao {
    @Query("SELECT * FROM localPlayStats")
    suspend fun getAll(): List<LocalPlayStats>

    @Query("SELECT * FROM localPlayStats WHERE trackKey = :trackKey LIMIT 1")
    suspend fun getByKey(trackKey: String): LocalPlayStats?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: LocalPlayStats)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<LocalPlayStats>)

    @Transaction
    suspend fun recordPlay(trackKey: String, playedAtMs: Long, listenMs: Long = 0L) {
        val existing = getByKey(trackKey)
        val nextCount = (existing?.playCount ?: 0) + 1
        val nextPlayedAt = maxOf(existing?.lastPlayedAtMs ?: 0L, playedAtMs)
        val firstPlayed = existing?.firstPlayedAtMs?.takeIf { it > 0L } ?: playedAtMs
        upsert(
            (existing ?: LocalPlayStats(trackKey = trackKey)).copy(
                playCount = nextCount,
                lastPlayedAtMs = nextPlayedAt,
                totalListenMs = (existing?.totalListenMs ?: 0L) + listenMs.coerceAtLeast(0L),
                firstPlayedAtMs = firstPlayed
            )
        )
    }

    @Transaction
    suspend fun recordSkip(trackKey: String, skippedAtMs: Long, listenMs: Long = 0L) {
        val existing = getByKey(trackKey)
        upsert(
            (existing ?: LocalPlayStats(trackKey = trackKey)).copy(
                skipCount = (existing?.skipCount ?: 0) + 1,
                lastSkippedAtMs = maxOf(existing?.lastSkippedAtMs ?: 0L, skippedAtMs),
                totalListenMs = (existing?.totalListenMs ?: 0L) + listenMs.coerceAtLeast(0L)
            )
        )
    }

    @Transaction
    suspend fun toggleFavorite(trackKey: String): Boolean {
        val existing = getByKey(trackKey)
        val nextFav = !(existing?.isFavorite ?: false)
        upsert(
            (existing ?: LocalPlayStats(trackKey = trackKey)).copy(isFavorite = nextFav)
        )
        return nextFav
    }
}
