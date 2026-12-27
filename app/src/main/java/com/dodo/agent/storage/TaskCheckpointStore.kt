package com.dodo.agent.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.dodo.agent.model.StepRecord
import com.dodo.agent.model.TaskCheckpoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * Local SQLite checkpoint store modeled on Skydive's separated `Write` queue + task-store tables
 * (`state`, `pending`, `history`), ensuring persistence never blocks gesture/input dispatch.
 */
class TaskCheckpointStore(context: Context) {

    private val dbHelper = CheckpointDbHelper(context.applicationContext)
    private val writeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val writeQueue = Channel<() -> Unit>(capacity = Channel.UNLIMITED)

    init {
        writeScope.launch {
            for (op in writeQueue) {
                runCatching { op() }
            }
        }
    }

    fun enqueueSave(checkpoint: TaskCheckpoint) {
        writeQueue.trySend { saveSync(checkpoint) }
    }

    fun enqueuePendingAction(taskId: String, proposalId: String, summary: String) {
        writeQueue.trySend {
            val db = dbHelper.writableDatabase
            val cv = ContentValues().apply {
                put("proposal_id", proposalId)
                put("task_id", taskId)
                put("summary", summary)
                put("accepted", 0)
                put("created_at_ms", System.currentTimeMillis())
            }
            db.insertWithOnConflict("pending", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    fun enqueueMarkPendingApplied(proposalId: String) {
        writeQueue.trySend {
            val db = dbHelper.writableDatabase
            val cv = ContentValues().apply { put("accepted", 1) }
            db.update("pending", cv, "proposal_id = ?", arrayOf(proposalId))
        }
    }

    fun saveSync(checkpoint: TaskCheckpoint) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            val stateCv = ContentValues().apply {
                put("task_id", checkpoint.taskId)
                put("original_goal", checkpoint.originalGoal)
                put("current_goal", checkpoint.currentGoal)
                put("step_index", checkpoint.stepIndex)
                put("steering_revision", checkpoint.steeringRevision)
                put("status", checkpoint.status)
                put("last_proposal_id", checkpoint.lastProposalId)
                put("updated_at_ms", checkpoint.updatedAtMs)
            }
            db.insertWithOnConflict("state", null, stateCv, SQLiteDatabase.CONFLICT_REPLACE)

            db.delete("history", "task_id = ?", arrayOf(checkpoint.taskId))
            checkpoint.recentSteps.takeLast(25).forEach { step ->
                val stepCv = ContentValues().apply {
                    put("task_id", checkpoint.taskId)
                    put("step_index", step.stepIndex)
                    put("action_summary", step.actionSummary)
                    put("verified", if (step.verified) 1 else 0)
                    put("timestamp_ms", step.timestampMs)
                }
                db.insert("history", null, stepCv)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun loadLatestActive(): TaskCheckpoint? {
        val db = dbHelper.readableDatabase
        db.query(
            "state",
            null,
            "status IN (?, ?)",
            arrayOf("RUNNING", "PAUSED_THERMAL"),
            null,
            null,
            "updated_at_ms DESC",
            "1",
        ).use { c ->
            if (!c.moveToFirst()) return null
            val taskId = c.getString(c.getColumnIndexOrThrow("task_id"))
            val steps = loadHistory(db, taskId)
            return TaskCheckpoint(
                taskId = taskId,
                originalGoal = c.getString(c.getColumnIndexOrThrow("original_goal")),
                currentGoal = c.getString(c.getColumnIndexOrThrow("current_goal")),
                stepIndex = c.getInt(c.getColumnIndexOrThrow("step_index")),
                steeringRevision = c.getLong(c.getColumnIndexOrThrow("steering_revision")),
                status = c.getString(c.getColumnIndexOrThrow("status")),
                lastProposalId = c.getString(c.getColumnIndexOrThrow("last_proposal_id")),
                recentSteps = steps,
                updatedAtMs = c.getLong(c.getColumnIndexOrThrow("updated_at_ms")),
            )
        }
    }

    private fun loadHistory(db: SQLiteDatabase, taskId: String): List<StepRecord> {
        val out = mutableListOf<StepRecord>()
        db.query(
            "history",
            null,
            "task_id = ?",
            arrayOf(taskId),
            null,
            null,
            "step_index ASC",
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    StepRecord(
                        stepIndex = c.getInt(c.getColumnIndexOrThrow("step_index")),
                        actionSummary = c.getString(c.getColumnIndexOrThrow("action_summary")),
                        verified = c.getInt(c.getColumnIndexOrThrow("verified")) == 1,
                        timestampMs = c.getLong(c.getColumnIndexOrThrow("timestamp_ms")),
                    )
                )
            }
        }
        return out
    }

    private class CheckpointDbHelper(context: Context) :
        SQLiteOpenHelper(context, "dodo_checkpoints.db", null, 1) {

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE state (
                    task_id TEXT PRIMARY KEY,
                    original_goal TEXT NOT NULL,
                    current_goal TEXT NOT NULL,
                    step_index INTEGER NOT NULL,
                    steering_revision INTEGER NOT NULL,
                    status TEXT NOT NULL,
                    last_proposal_id TEXT,
                    updated_at_ms INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE pending (
                    proposal_id TEXT PRIMARY KEY,
                    task_id TEXT NOT NULL,
                    summary TEXT NOT NULL,
                    accepted INTEGER NOT NULL,
                    created_at_ms INTEGER NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE history (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    task_id TEXT NOT NULL,
                    step_index INTEGER NOT NULL,
                    action_summary TEXT NOT NULL,
                    verified INTEGER NOT NULL,
                    timestamp_ms INTEGER NOT NULL
                )
                """.trimIndent()
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // Schema v1
        }
    }
}
