package com.dlsautopilot.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** One autopilot session (START .. STOP), usually one match or part of one. */
@Entity(tableName = "match_session")
@kotlinx.serialization.Serializable
data class MatchSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startedAt: Long,
    val endedAt: Long? = null,
    val policyVersionId: Long,
    val framesProcessed: Int = 0,
    val framesBallValid: Int = 0,
    val framesPlaying: Int = 0,
    val decisions: Int = 0,
    val lastScoreOurs: Int? = null,
    val lastScoreTheirs: Int? = null,
    val endReason: String? = null,
    /** JSON of PerformanceMetrics computed at session end; null while running. */
    val metricsJson: String? = null,
)

/** One evaluated decision (experience tuple). Observation summary + action + observed outcome. */
@Entity(tableName = "decision", indices = [Index("sessionId"), Index("ts")])
@kotlinx.serialization.Serializable
data class DecisionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: Long,
    val policyVersionId: Long,
    val ts: Long,
    val mode: String,
    val moveX: Float,
    val moveY: Float,
    val button: String,
    val durationMs: Int,
    val confidence: Float,
    val ballX: Float?,
    val ballY: Float?,
    val ballConf: Float,
    val possessionBefore: String,
    val possessionConf: Float,
    val ballXAfter: Float?,
    val ballYAfter: Float?,
    val possessionAfter: String,
    val scoreDeltaOurs: Int?,
    val scoreDeltaTheirs: Int?,
    val outcome: String,
    val reward: Float?,
    val reason: String,
    val teammates: Int,
    val opponents: Int,
    /** Compact JSON with player positions at decision time (pitch coordinates). */
    val playersJson: String?,
)

/** Notable events: state changes, capture interruptions, emergency stops, learning updates. */
@Entity(tableName = "event", indices = [Index("ts")])
@kotlinx.serialization.Serializable
data class EventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val ts: Long,
    val sessionId: Long?,
    val type: String,
    val message: String,
)

/**
 * A policy version. The baseline row (kind = BASELINE) is created once and never modified.
 * Adaptive versions store their parameters, their parent and the evidence of each change.
 */
@Entity(tableName = "policy_version")
@kotlinx.serialization.Serializable
data class PolicyVersionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val modelId: String,
    val version: String,
    val kind: String, // BASELINE | ADAPTIVE | ONNX
    val parentId: Long?,
    val createdAt: Long,
    val paramsJson: String,
    val trainingConfigJson: String,
    val datasetProvenance: String,
    val evaluationJson: String?,
    val compatibility: String,
    val changesJson: String?,
    val active: Boolean,
    val note: String,
)

@Entity(tableName = "calibration")
@kotlinx.serialization.Serializable
data class CalibrationEntity(
    @PrimaryKey val name: String,
    val json: String,
    val updatedAt: Long,
)

@Dao
interface SessionDao {
    @Insert fun insert(s: MatchSessionEntity): Long
    @Update fun update(s: MatchSessionEntity)
    @Query("SELECT * FROM match_session WHERE id = :id") fun get(id: Long): MatchSessionEntity?
    @Query("SELECT * FROM match_session ORDER BY startedAt DESC") fun observeAll(): Flow<List<MatchSessionEntity>>
    @Query("SELECT * FROM match_session ORDER BY startedAt DESC LIMIT :n") fun recent(n: Int): List<MatchSessionEntity>
    @Query("SELECT COUNT(*) FROM match_session") fun observeCount(): Flow<Int>
}

@Dao
interface DecisionDao {
    @Insert fun insertAll(d: List<DecisionEntity>)
    @Query("SELECT COUNT(*) FROM decision") fun observeCount(): Flow<Int>
    @Query("SELECT COUNT(*) FROM decision") fun count(): Int
    @Query("SELECT * FROM decision WHERE sessionId = :sid ORDER BY ts") fun forSession(sid: Long): List<DecisionEntity>
    @Query("SELECT * FROM decision ORDER BY id DESC LIMIT :n") fun latest(n: Int): List<DecisionEntity>
    @Query("SELECT * FROM decision ORDER BY id LIMIT :limit OFFSET :offset") fun page(limit: Int, offset: Int): List<DecisionEntity>
    @Query("DELETE FROM decision") fun clear()
}

@Dao
interface EventDao {
    @Insert fun insert(e: EventEntity): Long
    @Query("SELECT * FROM event ORDER BY id DESC LIMIT :n") fun observeLatest(n: Int): Flow<List<EventEntity>>
    @Query("SELECT * FROM event ORDER BY id DESC LIMIT :n") fun latest(n: Int): List<EventEntity>
}

@Dao
interface PolicyDao {
    @Insert fun insert(p: PolicyVersionEntity): Long
    @Query("SELECT * FROM policy_version ORDER BY id") fun observeAll(): Flow<List<PolicyVersionEntity>>
    @Query("SELECT * FROM policy_version ORDER BY id") fun all(): List<PolicyVersionEntity>
    @Query("SELECT * FROM policy_version WHERE active = 1 LIMIT 1") fun active(): PolicyVersionEntity?
    @Query("SELECT * FROM policy_version WHERE kind = 'BASELINE' ORDER BY id LIMIT 1") fun baseline(): PolicyVersionEntity?
    @Query("SELECT * FROM policy_version WHERE id = :id") fun get(id: Long): PolicyVersionEntity?
    @Query("UPDATE policy_version SET active = 0") fun deactivateAll()
    @Query("UPDATE policy_version SET active = 1 WHERE id = :id") fun activate(id: Long)

    @Transaction
    fun switchTo(id: Long) {
        deactivateAll()
        activate(id)
    }
}

@Dao
interface CalibrationDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun upsert(c: CalibrationEntity)
    @Query("SELECT * FROM calibration WHERE name = :name") fun get(name: String): CalibrationEntity?
    @Query("SELECT * FROM calibration ORDER BY updatedAt DESC") fun all(): List<CalibrationEntity>
}

@Database(
    entities = [MatchSessionEntity::class, DecisionEntity::class, EventEntity::class, PolicyVersionEntity::class, CalibrationEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun sessions(): SessionDao
    abstract fun decisions(): DecisionDao
    abstract fun events(): EventDao
    abstract fun policies(): PolicyDao
    abstract fun calibrations(): CalibrationDao

    companion object {
        fun create(context: Context, inMemory: Boolean = false): AppDatabase {
            val b = if (inMemory) Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            else Room.databaseBuilder(context, AppDatabase::class.java, "dls_autopilot.db")
            return b.build()
        }
    }
}
