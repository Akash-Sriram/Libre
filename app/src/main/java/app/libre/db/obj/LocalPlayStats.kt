package app.libre.db.obj

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * Local per-track playback statistics used to populate Recent, Most Played, Favorites,
 * and intelligent Rediscover / Mix scoring on the Offline hub without network requests.
 */
@Serializable
@Entity(tableName = "localPlayStats")
data class LocalPlayStats(
    @PrimaryKey
    val trackKey: String,
    val playCount: Int = 0,
    val lastPlayedAtMs: Long = 0L,
    val isFavorite: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val skipCount: Int = 0,
    @ColumnInfo(defaultValue = "0")
    val lastSkippedAtMs: Long = 0L,
    @ColumnInfo(defaultValue = "0")
    val totalListenMs: Long = 0L,
    @ColumnInfo(defaultValue = "0")
    val firstPlayedAtMs: Long = 0L
)
