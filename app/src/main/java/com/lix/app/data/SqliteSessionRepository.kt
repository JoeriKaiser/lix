package com.lix.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.getIntOrNull
import com.lix.app.domain.model.EpisodeProgressRecord
import com.lix.app.domain.model.LearnerMemory
import com.lix.app.domain.model.MasteryStage
import com.lix.app.domain.model.PartOfSpeech
import com.lix.app.domain.model.PracticeDayRecord
import com.lix.app.domain.model.ScriptTier
import com.lix.app.domain.model.SessionRecord
import com.lix.app.domain.model.SessionScorecard
import com.lix.app.domain.model.SkillItem
import com.lix.app.domain.model.Speaker
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.model.TranscriptEntry
import com.lix.app.domain.port.SessionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.Closeable

/**
 * Local storage for sessions, transcripts, the spoken FSRS-5 skill graph,
 * practice days and versioned call scorecards.
 */
class SqliteSessionRepository(
    context: Context,
    databaseName: String = DATABASE_NAME,
) : SessionRepository, Closeable {
    private val dbHelper = LixDbHelper(context.applicationContext, databaseName)
    private val json = Json { ignoreUnknownKeys = true }
    private val stringListSerializer = ListSerializer(String.serializer())

    private val _dataVersion = MutableStateFlow(0L)
    override val dataVersion: StateFlow<Long> = _dataVersion.asStateFlow()

    override fun close() = dbHelper.close()

    override suspend fun saveSession(record: SessionRecord): Long = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            val sessionValues = ContentValues().apply {
                put("language_code", record.languageCode)
                put("level_id", record.levelId)
                put("started_at_ms", record.startedAtMs)
                put("ended_at_ms", record.endedAtMs)
                put("summary", record.summary)
                put("annotated_summary", record.annotatedSummary)
            }
            val sessionId = db.insertOrThrow("sessions", null, sessionValues)

            record.entries.forEachIndexed { index, entry ->
                val entryValues = ContentValues().apply {
                    put("session_id", sessionId)
                    put("seq", index)
                    put("speaker", entry.speaker.name)
                    put("text", entry.text)
                    put("timestamp_ms", entry.timestampMs)
                }
                db.insertOrThrow("transcript_entries", null, entryValues)
            }

            db.setTransactionSuccessful()
            _dataVersion.value += 1L
            sessionId
        } finally {
            db.endTransaction()
        }
    }

    override suspend fun updateSessionAnnotatedSummary(
        sessionId: Long,
        annotatedSummary: String,
    ) = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("annotated_summary", annotatedSummary)
        }
        db.update("sessions", values, "id = ?", arrayOf(sessionId.toString()))
        _dataVersion.value += 1L
    }

    override suspend fun saveSessionScorecard(scorecard: SessionScorecard) = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("session_id", scorecard.sessionId)
            put("new_items_count", scorecard.newItemsCount)
            put("max_new_items_budget", scorecard.maxNewItemsBudget)
            put("retrieval_turns", scorecard.retrievalTurns)
            put("intro_turns", scorecard.introTurns)
            put("user_floor_share", scorecard.userFloorShare ?: UNKNOWN_FLOOR_SHARE)
            put("auditor_catches", scorecard.auditorCatches)
            put("cold_recalls_passed", scorecard.coldRecallsPassed)
            put("avg_onset_ms", scorecard.avgOnsetMs)
            put("scoring_version", scorecard.scoringVersion)
            put("planned_target_count", scorecard.plannedTargetCount)
            put("independent_target_count", scorecard.independentTargetCount)
            put("assisted_turns", scorecard.assistedTurns)
            put("outside_plan_reuse_count", scorecard.outsidePlanReuseCount)
            put("cross_session_wins", scorecard.crossSessionWins)
        }
        db.insertWithOnConflict("session_scorecards", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        _dataVersion.value += 1L
    }

    override suspend fun getLatestScorecard(language: TargetLanguage): SessionScorecard? = withContext(Dispatchers.IO) {
        val db = dbHelper.readableDatabase
        val sql = """
            SELECT sc.session_id, sc.new_items_count, sc.max_new_items_budget, sc.retrieval_turns,
                   sc.intro_turns, sc.user_floor_share, sc.auditor_catches, sc.cold_recalls_passed, sc.avg_onset_ms,
                   sc.scoring_version, sc.planned_target_count, sc.independent_target_count,
                   sc.assisted_turns, sc.outside_plan_reuse_count, sc.cross_session_wins
            FROM session_scorecards sc
            INNER JOIN sessions s ON s.id = sc.session_id
            WHERE s.language_code = ?
            ORDER BY s.started_at_ms DESC, s.id DESC
            LIMIT 1
        """.trimIndent()
        db.rawQuery(sql, arrayOf(language.code)).use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            SessionScorecard(
                sessionId = cursor.getLong(0),
                newItemsCount = cursor.getInt(1),
                maxNewItemsBudget = cursor.getInt(2),
                retrievalTurns = cursor.getInt(3),
                introTurns = cursor.getInt(4),
                userFloorShare = cursor.getFloat(5).takeUnless { it == UNKNOWN_FLOOR_SHARE },
                auditorCatches = cursor.getInt(6),
                coldRecallsPassed = cursor.getInt(7),
                avgOnsetMs = cursor.getInt(8),
                scoringVersion = cursor.getInt(9),
                plannedTargetCount = cursor.getIntOrNull(10),
                independentTargetCount = cursor.getIntOrNull(11),
                assistedTurns = cursor.getIntOrNull(12),
                outsidePlanReuseCount = cursor.getIntOrNull(13),
                crossSessionWins = cursor.getIntOrNull(14),
            )
        }
    }

    override suspend fun getRecentSessions(
        language: TargetLanguage,
        limit: Int,
    ): List<SessionRecord> = withContext(Dispatchers.IO) {
        val db = dbHelper.readableDatabase
        val headers = mutableListOf<SessionRecord>()

        db.query(
            "sessions",
            arrayOf(
                "id",
                "language_code",
                "level_id",
                "started_at_ms",
                "ended_at_ms",
                "summary",
                "annotated_summary",
            ),
            "language_code = ?",
            arrayOf(language.code),
            null,
            null,
            "started_at_ms DESC",
            limit.toString(),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                headers.add(
                    SessionRecord(
                        id = cursor.getLong(0),
                        languageCode = cursor.getString(1),
                        levelId = cursor.getString(2),
                        startedAtMs = cursor.getLong(3),
                        endedAtMs = cursor.getLong(4),
                        summary = cursor.getString(5),
                        annotatedSummary = cursor.getString(6).orEmpty(),
                        entries = emptyList(),
                    ),
                )
            }
        }
        if (headers.isEmpty()) return@withContext emptyList()
        val entriesBySession = loadEntriesForSessions(db, headers.map { it.id })
        headers.map { session ->
            session.copy(entries = entriesBySession[session.id].orEmpty())
        }
    }

    override suspend fun getSessionCount(language: TargetLanguage): Int = withContext(Dispatchers.IO) {
        val db = dbHelper.readableDatabase
        db.rawQuery("SELECT COUNT(*) FROM sessions WHERE language_code = ?", arrayOf(language.code)).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    override suspend fun getLatestSummary(language: TargetLanguage): String? = withContext(Dispatchers.IO) {
        val db = dbHelper.readableDatabase
        db.query(
            "sessions",
            arrayOf("summary"),
            "language_code = ? AND summary != ''",
            arrayOf(language.code),
            null,
            null,
            "started_at_ms DESC",
            "1",
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }

    override suspend fun getLearnerMemory(language: TargetLanguage): LearnerMemory? = withContext(Dispatchers.IO) {
        val db = dbHelper.readableDatabase
        db.query(
            "learner_memory",
            arrayOf("language_code", "known_phrases_json", "struggle_points_json", "next_topic", "updated_at_ms"),
            "language_code = ?",
            arrayOf(language.code),
            null,
            null,
            null,
            "1",
        ).use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            LearnerMemory(
                languageCode = cursor.getString(0),
                knownPhrases = decodeStringList(cursor.getString(1)),
                strugglePoints = decodeStringList(cursor.getString(2)),
                nextTopic = cursor.getString(3).orEmpty(),
                updatedAtMs = cursor.getLong(4),
            )
        }
    }

    override suspend fun saveLearnerMemory(memory: LearnerMemory) = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        val values = ContentValues().apply {
            put("language_code", memory.languageCode)
            put("known_phrases_json", encodeStringList(memory.knownPhrases))
            put("struggle_points_json", encodeStringList(memory.strugglePoints))
            put("next_topic", memory.nextTopic)
            put("updated_at_ms", memory.updatedAtMs)
        }
        db.insertWithOnConflict("learner_memory", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        _dataVersion.value += 1L
    }

    override suspend fun getSkillItems(language: TargetLanguage): List<SkillItem> = withContext(Dispatchers.IO) {
        val db = dbHelper.readableDatabase
        val items = mutableListOf<SkillItem>()
        db.query(
            "skill_items",
            arrayOf(
                "id", "language_code", "target_script", "phonetic", "sandhi_phonetic",
                "gloss_en", "gloss_fr", "part_of_speech", "theme_id", "spoken_duration_ms",
                "orthography_note", "mastery_stage", "script_tier", "stability_days",
                "difficulty", "last_review_ms", "due_at_ms", "cold_recall_streak",
                "l1_slip_count", "median_onset_ms",
            ),
            "language_code = ?",
            arrayOf(language.code),
            null,
            null,
            "rowid ASC",
        ).use { c ->
            while (c.moveToNext()) {
                items.add(
                    SkillItem(
                        id = c.getString(0),
                        languageCode = c.getString(1),
                        targetScript = c.getString(2),
                        phonetic = c.getString(3),
                        sandhiPhonetic = c.getString(4),
                        glossEn = c.getString(5),
                        glossFr = c.getString(6),
                        partOfSpeech = runCatching { PartOfSpeech.valueOf(c.getString(7)) }.getOrDefault(PartOfSpeech.FRAME),
                        themeId = c.getString(8),
                        spokenDurationMs = c.getInt(9),
                        orthographyNote = c.getString(10).orEmpty(),
                        masteryStage = runCatching { MasteryStage.valueOf(c.getString(11)) }.getOrDefault(MasteryStage.NEW),
                        scriptTier = runCatching { ScriptTier.valueOf(c.getString(12)) }.getOrDefault(ScriptTier.AUDIO_FIRST),
                        stabilityDays = c.getDouble(13),
                        difficulty = c.getDouble(14),
                        lastReviewMs = c.getLong(15),
                        dueAtMs = c.getLong(16),
                        coldRecallStreak = c.getInt(17),
                        l1SlipCount = c.getInt(18),
                        medianOnsetMs = c.getInt(19),
                    ),
                )
            }
        }
        items
    }

    override suspend fun upsertSkillItems(items: List<SkillItem>) = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            for (item in items) {
                db.insertWithOnConflict("skill_items", null, item.toContentValues(), SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
            _dataVersion.value += 1L
        } finally {
            db.endTransaction()
        }
    }

    override suspend fun recordPracticeDay(
        dateIso: String,
        language: TargetLanguage,
        coldRecalls: Int,
        repairedErrors: Int,
        spokenSeconds: Int,
    ) = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            // Avoid SQLite 3.24+ UPSERT syntax so API 29 (SQLite 3.22) stays supported.
            db.execSQL(
                """
                INSERT OR IGNORE INTO practice_days (date_iso, language_code, cold_recalls, repaired_errors, spoken_seconds)
                VALUES (?, ?, 0, 0, 0)
                """.trimIndent(),
                arrayOf<Any>(dateIso, language.code),
            )
            db.execSQL(
                """
                UPDATE practice_days
                SET cold_recalls = cold_recalls + ?,
                    repaired_errors = repaired_errors + ?,
                    spoken_seconds = spoken_seconds + ?
                WHERE date_iso = ? AND language_code = ?
                """.trimIndent(),
                arrayOf<Any>(coldRecalls, repairedErrors, spokenSeconds, dateIso, language.code),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _dataVersion.value += 1L
    }

    override suspend fun getPracticeDays(
        language: TargetLanguage,
        sinceDateIso: String,
    ): List<PracticeDayRecord> = withContext(Dispatchers.IO) {
        val db = dbHelper.readableDatabase
        val result = mutableListOf<PracticeDayRecord>()
        db.query(
            "practice_days",
            arrayOf("date_iso", "language_code", "cold_recalls", "repaired_errors", "spoken_seconds"),
            "language_code = ? AND date_iso >= ?",
            arrayOf(language.code, sinceDateIso),
            null,
            null,
            "date_iso ASC",
        ).use { c ->
            while (c.moveToNext()) {
                result.add(
                    PracticeDayRecord(
                        dateIso = c.getString(0),
                        languageCode = c.getString(1),
                        coldRecalls = c.getInt(2),
                        repairedErrors = c.getInt(3),
                        spokenSeconds = c.getInt(4),
                    ),
                )
            }
        }
        result
    }

    override suspend fun getEpisodeProgress(
        language: TargetLanguage,
    ): Map<String, EpisodeProgressRecord> = withContext(Dispatchers.IO) {
        val db = dbHelper.readableDatabase
        val map = linkedMapOf<String, EpisodeProgressRecord>()
        db.query(
            "episode_progress",
            arrayOf("episode_id", "language_code", "status", "completed_count", "last_played_ms"),
            "language_code = ?",
            arrayOf(language.code),
            null,
            null,
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val rec = EpisodeProgressRecord(
                    episodeId = c.getString(0),
                    languageCode = c.getString(1),
                    status = c.getString(2),
                    completedCount = c.getInt(3),
                    lastPlayedMs = c.getLong(4),
                )
                map[rec.episodeId] = rec
            }
        }
        map
    }

    override suspend fun recordEpisodeCompleted(
        episodeId: String,
        language: TargetLanguage,
        nowMs: Long,
    ) = withContext(Dispatchers.IO) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.execSQL(
                """
                INSERT OR IGNORE INTO episode_progress (episode_id, language_code, status, completed_count, last_played_ms)
                VALUES (?, ?, 'COMPLETED', 0, ?)
                """.trimIndent(),
                arrayOf<Any>(episodeId, language.code, nowMs),
            )
            db.execSQL(
                """
                UPDATE episode_progress
                SET status = 'COMPLETED',
                    completed_count = completed_count + 1,
                    last_played_ms = ?
                WHERE episode_id = ?
                """.trimIndent(),
                arrayOf<Any>(nowMs, episodeId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        _dataVersion.value += 1L
    }

    private fun SkillItem.toContentValues(): ContentValues = ContentValues().apply {
        put("id", id)
        put("language_code", languageCode)
        put("target_script", targetScript)
        put("phonetic", phonetic)
        put("sandhi_phonetic", sandhiPhonetic)
        put("gloss_en", glossEn)
        put("gloss_fr", glossFr)
        put("part_of_speech", partOfSpeech.name)
        put("theme_id", themeId)
        put("spoken_duration_ms", spokenDurationMs)
        put("orthography_note", orthographyNote)
        put("mastery_stage", masteryStage.name)
        put("script_tier", scriptTier.name)
        put("stability_days", stabilityDays)
        put("difficulty", difficulty)
        put("last_review_ms", lastReviewMs)
        put("due_at_ms", dueAtMs)
        put("cold_recall_streak", coldRecallStreak)
        put("l1_slip_count", l1SlipCount)
        put("median_onset_ms", medianOnsetMs)
    }

    private fun encodeStringList(items: List<String>): String =
        json.encodeToString(stringListSerializer, items)

    private fun decodeStringList(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString(stringListSerializer, raw) }.getOrDefault(emptyList())
    }

    private fun loadEntriesForSessions(
        db: SQLiteDatabase,
        sessionIds: List<Long>,
    ): Map<Long, List<TranscriptEntry>> {
        if (sessionIds.isEmpty()) return emptyMap()
        val placeholders = sessionIds.joinToString(",") { "?" }
        val args = sessionIds.map { it.toString() }.toTypedArray()
        val grouped = linkedMapOf<Long, MutableList<TranscriptEntry>>()
        db.query(
            "transcript_entries",
            arrayOf("session_id", "id", "speaker", "text", "timestamp_ms"),
            "session_id IN ($placeholders)",
            args,
            null,
            null,
            "session_id ASC, seq ASC",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val sessionId = cursor.getLong(0)
                val speaker = runCatching { Speaker.valueOf(cursor.getString(2)) }
                    .getOrDefault(Speaker.SYSTEM)
                grouped.getOrPut(sessionId) { mutableListOf() }.add(
                    TranscriptEntry(
                        id = cursor.getLong(1),
                        speaker = speaker,
                        text = cursor.getString(3),
                        timestampMs = cursor.getLong(4),
                        isFinal = true,
                    ),
                )
            }
        }
        return grouped
    }

    private inner class LixDbHelper(context: Context, databaseName: String) : SQLiteOpenHelper(
        context,
        databaseName,
        null,
        DATABASE_VERSION,
    ) {
        override fun onConfigure(db: SQLiteDatabase) {
            super.onConfigure(db)
            db.setForeignKeyConstraintsEnabled(true)
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE sessions (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    language_code TEXT NOT NULL,
                    level_id TEXT NOT NULL,
                    started_at_ms INTEGER NOT NULL,
                    ended_at_ms INTEGER NOT NULL,
                    summary TEXT NOT NULL,
                    annotated_summary TEXT NOT NULL DEFAULT ''
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE transcript_entries (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    session_id INTEGER NOT NULL,
                    seq INTEGER NOT NULL,
                    speaker TEXT NOT NULL,
                    text TEXT NOT NULL,
                    timestamp_ms INTEGER NOT NULL,
                    FOREIGN KEY(session_id) REFERENCES sessions(id) ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE learner_memory (
                    language_code TEXT PRIMARY KEY,
                    known_phrases_json TEXT NOT NULL,
                    struggle_points_json TEXT NOT NULL,
                    next_topic TEXT NOT NULL,
                    updated_at_ms INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            createPedagogyTables(db)
            seedMissingSkills(db)
            db.execSQL("CREATE INDEX idx_sessions_lang_time ON sessions(language_code, started_at_ms DESC)")
            db.execSQL("CREATE INDEX idx_entries_session_seq ON transcript_entries(session_id, seq ASC)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                db.execSQL("ALTER TABLE sessions ADD COLUMN annotated_summary TEXT NOT NULL DEFAULT ''")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS learner_memory (
                        language_code TEXT PRIMARY KEY,
                        known_phrases_json TEXT NOT NULL,
                        struggle_points_json TEXT NOT NULL,
                        next_topic TEXT NOT NULL,
                        updated_at_ms INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
            }
            if (oldVersion < 3) {
                createPedagogyTables(db)
            } else if (oldVersion < 4) {
                addV4ScoreColumns(db)
            }
            // In v3, an installation that never read skills may not have been seeded yet.
            seedMissingSkills(db)
            if (oldVersion < 3) importLegacyMemory(db)
        }

        private fun addV4ScoreColumns(db: SQLiteDatabase) {
            db.execSQL("ALTER TABLE session_scorecards ADD COLUMN scoring_version INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE session_scorecards ADD COLUMN planned_target_count INTEGER")
            db.execSQL("ALTER TABLE session_scorecards ADD COLUMN independent_target_count INTEGER")
            db.execSQL("ALTER TABLE session_scorecards ADD COLUMN assisted_turns INTEGER")
            db.execSQL("ALTER TABLE session_scorecards ADD COLUMN outside_plan_reuse_count INTEGER")
            db.execSQL("ALTER TABLE session_scorecards ADD COLUMN cross_session_wins INTEGER")
        }

        private fun seedMissingSkills(db: SQLiteDatabase) {
            for (item in StarterCurriculum.seedItems()) {
                db.insertWithOnConflict("skill_items", null, item.toContentValues(), SQLiteDatabase.CONFLICT_IGNORE)
            }
        }

        // Before v3, learner memory was the only record of practiced phrases.
        private fun importLegacyMemory(db: SQLiteDatabase) {
            db.rawQuery("SELECT language_code, known_phrases_json, updated_at_ms FROM learner_memory", null).use { c ->
                while (c.moveToNext()) {
                    val knownPhrases = decodeStringList(c.getString(1))
                    if (knownPhrases.isEmpty()) continue
                    val languageCode = c.getString(0)
                    val updatedAt = c.getLong(2).takeIf { it > 0L } ?: System.currentTimeMillis()
                    val values = ContentValues().apply {
                        put("mastery_stage", MasteryStage.LEARNING.name)
                        put("stability_days", 0.85)
                        put("last_review_ms", updatedAt)
                        put("due_at_ms", updatedAt + 18L * 3_600_000L)
                    }
                    for (phrase in knownPhrases) {
                        // Match the complete script before an optional phonetic annotation or gloss.
                        val script = phrase.substringBefore('(').substringBefore(" - ").trim()
                        db.update(
                            "skill_items",
                            values,
                            "language_code = ? AND mastery_stage = ? AND target_script = ?",
                            arrayOf(languageCode, MasteryStage.NEW.name, script),
                        )
                    }
                }
            }
        }

        private fun createPedagogyTables(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS skill_items (
                    id TEXT PRIMARY KEY,
                    language_code TEXT NOT NULL,
                    target_script TEXT NOT NULL,
                    phonetic TEXT NOT NULL,
                    sandhi_phonetic TEXT NOT NULL,
                    gloss_en TEXT NOT NULL,
                    gloss_fr TEXT NOT NULL,
                    part_of_speech TEXT NOT NULL,
                    theme_id TEXT NOT NULL,
                    spoken_duration_ms INTEGER NOT NULL,
                    orthography_note TEXT NOT NULL DEFAULT '',
                    mastery_stage TEXT NOT NULL DEFAULT 'NEW',
                    script_tier TEXT NOT NULL DEFAULT 'AUDIO_FIRST',
                    stability_days REAL NOT NULL DEFAULT 0.0,
                    difficulty REAL NOT NULL DEFAULT 5.5,
                    last_review_ms INTEGER NOT NULL DEFAULT 0,
                    due_at_ms INTEGER NOT NULL DEFAULT 0,
                    cold_recall_streak INTEGER NOT NULL DEFAULT 0,
                    l1_slip_count INTEGER NOT NULL DEFAULT 0,
                    median_onset_ms INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS episode_progress (
                    episode_id TEXT PRIMARY KEY,
                    language_code TEXT NOT NULL,
                    status TEXT NOT NULL,
                    completed_count INTEGER NOT NULL DEFAULT 0,
                    last_played_ms INTEGER NOT NULL DEFAULT 0,
                    npc_memory_json TEXT NOT NULL DEFAULT '{}'
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS practice_days (
                    date_iso TEXT NOT NULL,
                    language_code TEXT NOT NULL,
                    cold_recalls INTEGER NOT NULL DEFAULT 0,
                    repaired_errors INTEGER NOT NULL DEFAULT 0,
                    spoken_seconds INTEGER NOT NULL DEFAULT 0,
                    PRIMARY KEY (date_iso, language_code)
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS session_scorecards (
                    session_id INTEGER PRIMARY KEY,
                    new_items_count INTEGER NOT NULL,
                    max_new_items_budget INTEGER NOT NULL,
                    retrieval_turns INTEGER NOT NULL,
                    intro_turns INTEGER NOT NULL,
                    user_floor_share REAL NOT NULL,
                    auditor_catches INTEGER NOT NULL,
                    cold_recalls_passed INTEGER NOT NULL,
                    avg_onset_ms INTEGER NOT NULL,
                    scoring_version INTEGER NOT NULL DEFAULT 1,
                    planned_target_count INTEGER,
                    independent_target_count INTEGER,
                    assisted_turns INTEGER,
                    outside_plan_reuse_count INTEGER,
                    cross_session_wins INTEGER,
                    FOREIGN KEY(session_id) REFERENCES sessions(id) ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_skill_items_lang_due ON skill_items(language_code, due_at_ms)")
        }
    }

    companion object {
        private const val DATABASE_NAME = "lix_sessions.db"
        private const val DATABASE_VERSION = 4

        // v3 requires a non-null floor share. Zero is a measured value.
        private const val UNKNOWN_FLOOR_SHARE = -1f
    }
}
