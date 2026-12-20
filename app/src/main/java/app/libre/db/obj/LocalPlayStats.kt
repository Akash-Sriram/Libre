package app.libre.db.obj

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Local per-track playback statistics used to populate Recent and Most Played sections
 * on the Offline hub without network requests.
 */
@Entity(tableName = "localPlayStats")
data class LocalPlayStats(
    @PrimaryKey
    val trackKey: String,
    val playCount: Int = 0,
    val lastPlayedAtMs: Long = 0L,
    val isFavorite: Boolean = false
)
