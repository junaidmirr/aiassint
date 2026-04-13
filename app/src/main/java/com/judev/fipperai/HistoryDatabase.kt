package com.judev.fipperai

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "sessions")
data class SessionEntity(
    @PrimaryKey val sessionId: String,
    val startTime: Long = System.currentTimeMillis(),
    val totalUsageTime: Long = 0, // in milliseconds
    val purchasedMinutes: Long = 30 // credits purchased for this session
)

@Entity(
    tableName = "history",
    foreignKeys = [
        ForeignKey(
            entity = SessionEntity::class,
            parentColumns = ["sessionId"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class HistoryItem(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val sessionId: String,
    val prompt: String,
    val response: String,
    val timestamp: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "snapshots",
    foreignKeys = [
        ForeignKey(
            entity = SessionEntity::class,
            parentColumns = ["sessionId"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class SnapshotEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val sessionId: String,
    val localPath: String,
    val timestamp: Long = System.currentTimeMillis()
)

@Dao
interface HistoryDao {
    @Insert
    suspend fun insertHistory(item: HistoryItem)

    @Insert
    suspend fun insertSession(session: SessionEntity)

    @Insert
    suspend fun insertSnapshot(snapshot: SnapshotEntity)

    @Query("SELECT * FROM sessions ORDER BY startTime DESC")
    fun getAllSessions(): Flow<List<SessionEntity>>

    @Query("SELECT * FROM sessions WHERE sessionId = :sessionId LIMIT 1")
    suspend fun getSession(sessionId: String): SessionEntity?

    @Query("SELECT * FROM history WHERE sessionId = :sessionId ORDER BY timestamp ASC")
    fun getHistoryForSession(sessionId: String): Flow<List<HistoryItem>>

    @Query("SELECT * FROM snapshots WHERE sessionId = :sessionId ORDER BY timestamp ASC")
    fun getSnapshotsForSession(sessionId: String): Flow<List<SnapshotEntity>>

    @Query("SELECT * FROM history ORDER BY timestamp DESC")
    fun getAllHistory(): Flow<List<HistoryItem>>

    @Query("UPDATE sessions SET totalUsageTime = :totalUsageTime, purchasedMinutes = :purchasedMinutes WHERE sessionId = :sessionId")
    suspend fun updateSessionUsage(sessionId: String, totalUsageTime: Long, purchasedMinutes: Long)

    @Query("UPDATE sessions SET totalUsageTime = totalUsageTime + :deltaMillis WHERE sessionId = :sessionId")
    suspend fun addSessionUsage(sessionId: String, deltaMillis: Long)

    @Delete
    suspend fun deleteSession(session: SessionEntity)

    @Query("DELETE FROM history")
    suspend fun clearHistory()
}

@Database(entities = [HistoryItem::class, SessionEntity::class, SnapshotEntity::class], version = 3)
abstract class AppDatabase : RoomDatabase() {
    abstract fun historyDao(): HistoryDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "fipper_ai_db"
                )
                .fallbackToDestructiveMigration()
                .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
