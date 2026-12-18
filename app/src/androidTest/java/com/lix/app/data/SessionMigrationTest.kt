package com.lix.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class SessionMigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val language = TargetLanguage.MANDARIN
    private val episode = "zh_ep03_subway_checkin"
    private val day = "2026-12-01"

    @Test
    fun v2ImportsWholeLegacyPhrasesOnceBeforeTheFirstSkillRead() = withDatabase(2) { name ->
        SqliteSessionRepository(context, name).use { repo ->
            assertEquals(legacySession, repo.getRecentSessions(language).single())
            assertNull(repo.getLatestScorecard(language))
            assertEquals(
                LearnerMemory(
                    languageCode = language.code,
                    knownPhrases = listOf("谢谢 (xièxie) - thank you", "Asked about 我很累"),
                    nextTopic = "Cafe",
                    updatedAtMs = 2_000L,
                ),
                repo.getLearnerMemory(language),
            )

            // Later analysis must neither replace the original import nor promote new skills.
            repo.saveLearnerMemory(LearnerMemory(language.code, listOf("为什么", "Asked about 因为"), updatedAtMs = 9_000L))
        }
        SqliteSessionRepository(context, name).use { repo ->
            val skills = repo.getSkillItems(language)
            val imported = skills.single { it.targetScript == "谢谢" }
            assertEquals(MasteryStage.LEARNING, imported.masteryStage)
            assertEquals(2_000L, imported.lastReviewMs)
            assertEquals(64_802_000L, imported.dueAtMs)
            assertEquals(0, imported.coldRecallStreak)
            for (script in listOf("我很累", "为什么", "因为")) {
                assertEquals(MasteryStage.NEW, skills.single { it.targetScript == script }.masteryStage)
            }
            assertEquals(skills, repo.getSkillItems(language))
            val spanish = repo.getSkillItems(TargetLanguage.SPANISH).single { it.targetScript == "un café" }
            assertEquals(MasteryStage.LEARNING, spanish.masteryStage)
            assertEquals(3_000L, spanish.lastReviewMs)
            assertTrue(repo.getEpisodeProgress(language).isEmpty())
        }
    }

    @Test
    fun v3PreservesScoresSkillsAndCompletionsWithoutImportingAnalyzerNotes() = withDatabase(3) { name ->
        val current = SqliteSessionRepository(context, name).use { repo ->
            val legacy = requireNotNull(repo.getLatestScorecard(language))
            assertEquals(
                SessionScorecard(
                    sessionId = 7L, retrievalTurns = 4, userFloorShare = 0.31f,
                    auditorCatches = 1, coldRecallsPassed = 3, avgOnsetMs = 3_256, scoringVersion = 1,
                ),
                legacy,
            )
            assertNull(legacy.retrievalToIntroRatio)
            assertNull(legacy.crossSessionWins)
            val skills = repo.getSkillItems(language)
            assertEquals(MasteryStage.NEW, skills.single { it.targetScript == "谢谢" }.masteryStage)
            assertEquals(
                SkillItem(
                    id = "zh-CN:kafei",
                    languageCode = language.code,
                    targetScript = "咖啡",
                    phonetic = "kāfēi",
                    sandhiPhonetic = "kāfēi",
                    glossEn = "coffee",
                    glossFr = "cafe",
                    partOfSpeech = PartOfSpeech.NOUN,
                    themeId = "zh_cafe",
                    spokenDurationMs = 800,
                    masteryStage = MasteryStage.GRADUATED,
                    scriptTier = ScriptTier.RUBY,
                    stabilityDays = 4.5,
                    difficulty = 5.1,
                    lastReviewMs = 2_000L,
                    dueAtMs = 42_000L,
                    coldRecallStreak = 2,
                    medianOnsetMs = 1_200,
                ),
                skills.single { it.id == "zh-CN:kafei" },
            )
            assertEquals(skills, repo.getSkillItems(language))

            val score = SessionScorecard(
                sessionId = repo.saveSession(attempt(10_000L)), retrievalTurns = 1,
                plannedTargetCount = 4, independentTargetCount = 1, assistedTurns = 3,
                outsidePlanReuseCount = 2, crossSessionWins = 0,
            )
            repo.saveSessionScorecard(score)
            repo.recordPracticeDay(day, language, coldRecalls = 0, repairedErrors = 1, spokenSeconds = 7)
            score
        }
        SqliteSessionRepository(context, name).use { repo ->
            val latest = requireNotNull(repo.getLatestScorecard(language))
            assertEquals(current, latest)
            assertEquals(2, latest.scoringVersion)
            assertNull(latest.userFloorShare)
            assertNull(latest.retrievalToIntroRatio)
            assertEquals(latest, repo.getLatestScorecard(language))
            val history = repo.getRecentSessions(language)
            assertEquals(current.sessionId, history.first().id)
            assertEquals(legacySession, history.last())
            assertEquals(history, repo.getRecentSessions(language))
            assertEquals(PracticeDayRecord(day, language.code, 3, 2, 36), repo.getPracticeDays(language, day).single())
            assertEquals(
                EpisodeProgressRecord(episode, language.code, "COMPLETED", 2, 2_000L),
                repo.getEpisodeProgress(language).getValue(episode),
            )
        }
        assertStoredScorecard(name, sessionId = 7L, scoringVersion = 1, floorShare = 0.31f)
        assertStoredScorecard(name, sessionId = current.sessionId, scoringVersion = 2, floorShare = -1f)
    }

    @Test
    fun freshV4PersistsPartialPracticeSeparatelyFromCompletion() = withDatabase { name ->
        val partialId = SqliteSessionRepository(context, name).use { repo ->
            repo.saveLearnerMemory(LearnerMemory(language.code, listOf("谢谢")))
            val skills = repo.getSkillItems(language)
            assertEquals(MasteryStage.NEW, skills.single { it.targetScript == "谢谢" }.masteryStage)
            val partialId = repo.saveSession(attempt(10_000L))
            repo.saveSessionScorecard(
                SessionScorecard(
                    sessionId = partialId, introTurns = 1, newItemsCount = 1, userFloorShare = 0f,
                    plannedTargetCount = 4, independentTargetCount = 0, assistedTurns = 1,
                    outsidePlanReuseCount = 0, crossSessionWins = 0,
                ),
            )
            repo.recordPracticeDay(day, language, coldRecalls = 0, repairedErrors = 0, spokenSeconds = 0)
            partialId
        }
        assertStoredScorecard(name, sessionId = partialId, scoringVersion = 2, floorShare = 0f)
        SqliteSessionRepository(context, name).use { repo ->
            assertEquals(1, repo.getSessionCount(language))
            assertTrue(repo.getEpisodeProgress(language).isEmpty())
            assertEquals(PracticeDayRecord(day, language.code), repo.getPracticeDays(language, day).single())
            val partial = requireNotNull(repo.getLatestScorecard(language))
            assertEquals(partialId, partial.sessionId)
            assertEquals(0f, requireNotNull(partial.userFloorShare), 0f)
            assertEquals(0f, requireNotNull(partial.retrievalToIntroRatio), 0f)
            assertEquals(0, requireNotNull(partial.independentTargetCount))
            assertEquals(0, requireNotNull(partial.outsidePlanReuseCount))
            assertEquals(0, requireNotNull(partial.crossSessionWins))
            val nextId = repo.saveSession(attempt(30_000L))
            repo.saveSessionScorecard(
                partial.copy(
                    sessionId = nextId, introTurns = 2, newItemsCount = 2, retrievalTurns = 3,
                    userFloorShare = 0.45f, independentTargetCount = 2, coldRecallsPassed = 1, crossSessionWins = 1,
                ),
            )
            repo.recordPracticeDay(day, language, coldRecalls = 1, repairedErrors = 0, spokenSeconds = 9)
            repo.recordEpisodeCompleted(episode, language, 50_000L)
        }
        SqliteSessionRepository(context, name).use { repo ->
            assertEquals(2, repo.getSessionCount(language))
            val score = requireNotNull(repo.getLatestScorecard(language))
            assertEquals(1.5f, requireNotNull(score.retrievalToIntroRatio), 0f)
            assertEquals(1, requireNotNull(score.crossSessionWins))
            assertEquals(PracticeDayRecord(day, language.code, 1, 0, 9), repo.getPracticeDays(language, day).single())
            assertEquals(
                EpisodeProgressRecord(episode, language.code, "COMPLETED", 1, 50_000L),
                repo.getEpisodeProgress(language).getValue(episode),
            )
        }
    }

    private val legacySession = SessionRecord(
        id = 7L,
        languageCode = language.code,
        levelId = "zero",
        startedAtMs = 1_000L,
        endedAtMs = 2_000L,
        summary = "Old call",
        annotatedSummary = "Old notes",
        entries = listOf(TranscriptEntry(8L, Speaker.USER, "谢谢", 1_500L)),
    )

    private fun attempt(startMs: Long) = SessionRecord(
        id = 0L, languageCode = language.code, levelId = "zero", startedAtMs = startMs,
        endedAtMs = startMs + 20_000L, summary = "Subway practice",
        entries = listOf(TranscriptEntry(1L, Speaker.USER, "你还好吗", startMs + 500L)),
    )

    private fun withDatabase(version: Int? = null, exercise: suspend (String) -> Unit) {
        // Use an absolute path outside the application's database directory.
        val fixtureDir = Files.createTempDirectory(context.cacheDir.toPath(), "session-migration-").toFile()
        val databasePath = fixtureDir.resolve("fixture.db").absolutePath
        try {
            if (version != null) {
                SQLiteDatabase.openOrCreateDatabase(databasePath, null).use { db ->
                    createV2History(db)
                    if (version == 3) createV3History(db)
                    db.version = version
                }
            }
            runBlocking { exercise(databasePath) }
            SQLiteDatabase.openDatabase(databasePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                assertEquals(4, db.version)
            }
        } finally {
            fixtureDir.deleteRecursively()
        }
    }

    private fun assertStoredScorecard(path: String, sessionId: Long, scoringVersion: Int, floorShare: Float) {
        SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery(
                "SELECT scoring_version, user_floor_share FROM session_scorecards WHERE session_id = ?",
                arrayOf(sessionId.toString()),
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(scoringVersion, cursor.getInt(0))
                assertFalse(cursor.isNull(1))
                assertEquals(floorShare, cursor.getFloat(1), 0f)
            }
        }
    }

    private fun createV2History(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE sessions (id INTEGER PRIMARY KEY AUTOINCREMENT, language_code TEXT NOT NULL,
                level_id TEXT NOT NULL, started_at_ms INTEGER NOT NULL, ended_at_ms INTEGER NOT NULL,
                summary TEXT NOT NULL, annotated_summary TEXT NOT NULL DEFAULT '')""",
        )
        db.execSQL(
            """CREATE TABLE transcript_entries (id INTEGER PRIMARY KEY AUTOINCREMENT, session_id INTEGER NOT NULL,
                seq INTEGER NOT NULL, speaker TEXT NOT NULL, text TEXT NOT NULL, timestamp_ms INTEGER NOT NULL,
                FOREIGN KEY(session_id) REFERENCES sessions(id) ON DELETE CASCADE)""",
        )
        db.execSQL(
            """CREATE TABLE learner_memory (language_code TEXT PRIMARY KEY, known_phrases_json TEXT NOT NULL,
                struggle_points_json TEXT NOT NULL, next_topic TEXT NOT NULL, updated_at_ms INTEGER NOT NULL)""",
        )
        db.execSQL("CREATE INDEX idx_sessions_lang_time ON sessions(language_code, started_at_ms DESC)")
        db.execSQL("CREATE INDEX idx_entries_session_seq ON transcript_entries(session_id, seq ASC)")
        db.execSQL("INSERT INTO sessions VALUES (7, 'zh-CN', 'zero', 1000, 2000, 'Old call', 'Old notes')")
        db.execSQL("INSERT INTO transcript_entries VALUES (8, 7, 0, 'USER', '谢谢', 1500)")
        db.execSQL(
            """INSERT INTO learner_memory VALUES
                ('zh-CN', '["谢谢 (xièxie) - thank you", "Asked about 我很累"]', '[]', 'Cafe', 2000),
                ('es-ES', '["un café - a coffee"]', '[]', 'Cafe', 3000)""",
        )
    }

    private fun createV3History(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE session_scorecards (session_id INTEGER PRIMARY KEY, new_items_count INTEGER NOT NULL,
                max_new_items_budget INTEGER NOT NULL, retrieval_turns INTEGER NOT NULL, intro_turns INTEGER NOT NULL,
                user_floor_share REAL NOT NULL, auditor_catches INTEGER NOT NULL, cold_recalls_passed INTEGER NOT NULL,
                avg_onset_ms INTEGER NOT NULL, FOREIGN KEY(session_id) REFERENCES sessions(id) ON DELETE CASCADE)""",
        )
        db.execSQL(
            """CREATE TABLE skill_items (id TEXT PRIMARY KEY, language_code TEXT NOT NULL, target_script TEXT NOT NULL,
                phonetic TEXT NOT NULL, sandhi_phonetic TEXT NOT NULL, gloss_en TEXT NOT NULL, gloss_fr TEXT NOT NULL,
                part_of_speech TEXT NOT NULL, theme_id TEXT NOT NULL, spoken_duration_ms INTEGER NOT NULL,
                orthography_note TEXT NOT NULL DEFAULT '', mastery_stage TEXT NOT NULL DEFAULT 'NEW',
                script_tier TEXT NOT NULL DEFAULT 'AUDIO_FIRST', stability_days REAL NOT NULL DEFAULT 0.0,
                difficulty REAL NOT NULL DEFAULT 5.5, last_review_ms INTEGER NOT NULL DEFAULT 0, due_at_ms INTEGER NOT NULL DEFAULT 0,
                cold_recall_streak INTEGER NOT NULL DEFAULT 0, l1_slip_count INTEGER NOT NULL DEFAULT 0, median_onset_ms INTEGER NOT NULL DEFAULT 0)""",
        )
        db.execSQL(
            """CREATE TABLE practice_days (date_iso TEXT NOT NULL, language_code TEXT NOT NULL,
                cold_recalls INTEGER NOT NULL DEFAULT 0, repaired_errors INTEGER NOT NULL DEFAULT 0,
                spoken_seconds INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (date_iso, language_code))""",
        )
        db.execSQL(
            """CREATE TABLE episode_progress (episode_id TEXT PRIMARY KEY, language_code TEXT NOT NULL, status TEXT NOT NULL,
                completed_count INTEGER NOT NULL DEFAULT 0, last_played_ms INTEGER NOT NULL DEFAULT 0, npc_memory_json TEXT NOT NULL DEFAULT '{}')""",
        )
        db.execSQL("CREATE INDEX idx_skill_items_lang_due ON skill_items(language_code, due_at_ms)")
        db.execSQL("INSERT INTO session_scorecards VALUES (7, 0, 4, 4, 0, 0.31, 1, 3, 3256)")
        db.execSQL(
            """INSERT INTO skill_items VALUES ('zh-CN:kafei', 'zh-CN', '咖啡', 'kāfēi', 'kāfēi', 'coffee', 'cafe',
                'NOUN', 'zh_cafe', 800, '', 'GRADUATED', 'RUBY', 4.5, 5.1, 2000, 42000, 2, 0, 1200)""",
        )
        db.execSQL("INSERT INTO practice_days VALUES (?, 'zh-CN', 3, 1, 29)", arrayOf(day))
        db.execSQL("INSERT INTO episode_progress VALUES (?, 'zh-CN', 'COMPLETED', 2, 2000, '{}')", arrayOf(episode))
    }
}
