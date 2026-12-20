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

    @Transaction
    suspend fun recordPlay(trackKey: String, playedAtMs: Long) {
        val existing = getByKey(trackKey)
        val nextCount = (existing?.playCount ?: 0) + 1
        val nextPlayedAt = maxOf(existing?.lastPlayedAtMs ?: 0L, playedAtMs)
        upsert(
            LocalPlayStats(
                trackKey = trackKey,
                playCount = nextCount,
                lastPlayedAtMs = nextPlayedAt,
                isFavorite = existing?.isFavorite ?: false
            )
        )
    }

    @Transaction
    suspend fun toggleFavorite(trackKey: String): Boolean {
        val existing = getByKey(trackKey)
        val nextFav = !(existing?.isFavorite ?: false)
        upsert(
            LocalPlayStats(
                trackKey = trackKey,
                playCount = existing?.playCount ?: 0,
                lastPlayedAtMs = existing?.lastPlayedAtMs ?: 0L,
                isFavorite = nextFav
            )
        )
        return nextFav
    }
}
