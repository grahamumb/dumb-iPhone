package com.wisephone.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

// ---------- Entities ----------

@Entity(tableName = "search_history")
data class SearchHistoryEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val query: String,
    val createdAt: Long = System.currentTimeMillis(),
)

/**
 * Cached filter decision. [key] is a bare domain ("example.com") when [scope] is "domain",
 * or domain + path + query ("youtube.com/watch?v=abc") when [scope] is "path".
 */
@Entity(tableName = "filter_decisions")
data class FilterDecisionEntry(
    @PrimaryKey val key: String,
    val allow: Boolean,
    val scope: String,
    val reason: String,
    val createdAt: Long = System.currentTimeMillis(),
)

@Entity(tableName = "block_log")
data class BlockLogEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val url: String,
    val reason: String,
    val source: String,
    val createdAt: Long = System.currentTimeMillis(),
)

enum class AppRequestStatus {
    DENIED,
    COOLDOWN,
    /** Approved; waiting for the ManageEngine steps and for the app to show up on the phone. */
    INSTALLING,
    INSTALLED,
    REMOVING,
    REMOVED,
    CANCELLED,
}

@Entity(tableName = "app_requests")
data class AppRequestEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val query: String,
    val reason: String,
    val appName: String,
    val packageName: String,
    val developer: String,
    val decision: String,
    val decisionReason: String,
    val riskNotes: String,
    val status: AppRequestStatus,
    /** For cooldown requests: when the user may reconfirm. */
    val eligibleAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

// ---------- DAOs ----------

@Dao
interface SearchHistoryDao {
    @Query("SELECT * FROM search_history ORDER BY createdAt DESC LIMIT 30")
    fun recent(): Flow<List<SearchHistoryEntry>>

    @Insert
    suspend fun insert(entry: SearchHistoryEntry)

    @Query("DELETE FROM search_history WHERE `query` = :query")
    suspend fun deleteQuery(query: String)

    @Query("DELETE FROM search_history")
    suspend fun clear()
}

@Dao
interface FilterDecisionDao {
    @Query("SELECT * FROM filter_decisions WHERE `key` = :key LIMIT 1")
    suspend fun get(key: String): FilterDecisionEntry?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entry: FilterDecisionEntry)

    @Query("DELETE FROM filter_decisions WHERE createdAt < :cutoff")
    suspend fun deleteOlderThan(cutoff: Long)

    @Query("SELECT COUNT(*) FROM filter_decisions")
    fun count(): Flow<Int>

    @Query("DELETE FROM filter_decisions")
    suspend fun clear()
}

@Dao
interface BlockLogDao {
    @Query("SELECT * FROM block_log ORDER BY createdAt DESC LIMIT 200")
    fun recent(): Flow<List<BlockLogEntry>>

    @Insert
    suspend fun insert(entry: BlockLogEntry)

    @Query("DELETE FROM block_log")
    suspend fun clear()
}

@Dao
interface AppRequestDao {
    @Query("SELECT * FROM app_requests ORDER BY createdAt DESC")
    fun all(): Flow<List<AppRequestEntry>>

    @Query("SELECT * FROM app_requests WHERE id = :id")
    suspend fun get(id: Long): AppRequestEntry?

    @Insert
    suspend fun insert(entry: AppRequestEntry): Long

    @Update
    suspend fun update(entry: AppRequestEntry)

    @Query("DELETE FROM app_requests")
    suspend fun clear()
}

// ---------- Database ----------

@Database(
    entities = [SearchHistoryEntry::class, FilterDecisionEntry::class, BlockLogEntry::class, AppRequestEntry::class],
    version = 1,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun searchHistory(): SearchHistoryDao
    abstract fun filterDecisions(): FilterDecisionDao
    abstract fun blockLog(): BlockLogDao
    abstract fun appRequests(): AppRequestDao

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "wisephone.db").build()
    }
}
