package com.lix.app.fakes

import com.lix.app.domain.model.MasteryStage
import com.lix.app.domain.model.SessionScorecard
import com.lix.app.domain.model.Speaker
import com.lix.app.domain.model.TargetLanguage
import com.lix.app.domain.model.TranscriptEntry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies [InMemorySessionRepository] obeys the same persistence contract verified against
 * [com.lix.app.data.SqliteSessionRepository] in SqliteSessionRepositoryContractTest.
 */
class InMemorySessionRepositoryContractTest {

    @Test
    fun `sessions entries practice days episode progress skills and scorecards follow repository contract`() = runTest {
        val repo = InMemorySessionRepository(seedStarterCurriculum = true)
        val initialVersion = repo.dataVersion.value

        val id1 = repo.saveSession(
            testSessionRecord(
                startedAtMs = 1_000L,
                endedAtMs = 31_000L,
                summary = "First call",
                entries = listOf(
                    TranscriptEntry(1L, Speaker.TUTOR, "Hello", 1_100L, isFinal = true),
                    TranscriptEntry(2L, Speaker.USER, "谢谢", 1_500L, isFinal = true),
                ),
            ),
        )
        val id2 = repo.saveSession(
            testSessionRecord(
                startedAtMs = 2_000L,
                endedAtMs = 42_000L,
                summary = "Second call",
            ),
        )
        repo.updateSessionAnnotatedSummary(id2, "Reviewed coffee order.")

        val recent = repo.getRecentSessions(TargetLanguage.MANDARIN, limit = 10)
        assertEquals(listOf(id2, id1), recent.map { it.id })
        assertEquals("Reviewed coffee order.", recent.first().annotatedSummary)
        assertEquals(2, recent.last().entries.size)
        assertEquals(2, repo.getSessionCount(TargetLanguage.MANDARIN))
        assertEquals(0, repo.getSessionCount(TargetLanguage.SPANISH))

        repo.recordPracticeDay("2026-12-18", TargetLanguage.MANDARIN, coldRecalls = 2, repairedErrors = 1, spokenSeconds = 40)
        repo.recordPracticeDay("2026-12-18", TargetLanguage.MANDARIN, coldRecalls = 1, repairedErrors = 2, spokenSeconds = 25)
        val days = repo.getPracticeDays(TargetLanguage.MANDARIN, sinceDateIso = "2026-12-01")
        assertEquals(1, days.size)
        assertEquals(3, days.single().coldRecalls)
        assertEquals(3, days.single().repairedErrors)
        assertEquals(65, days.single().spokenSeconds)

        repo.recordEpisodeCompleted("zh_ep01", TargetLanguage.MANDARIN, nowMs = 5_000L)
        repo.recordEpisodeCompleted("zh_ep01", TargetLanguage.MANDARIN, nowMs = 9_000L)
        val progress = repo.getEpisodeProgress(TargetLanguage.MANDARIN)
        assertEquals(2, progress["zh_ep01"]?.completedCount)
        assertEquals(9_000L, progress["zh_ep01"]?.lastPlayedMs)

        val skills = repo.getSkillItems(TargetLanguage.MANDARIN)
        assertTrue(skills.isNotEmpty())
        val updated = skills.first().copy(masteryStage = MasteryStage.CONSOLIDATING, coldRecallStreak = 1)
        repo.upsertSkillItems(listOf(updated))
        assertEquals(
            MasteryStage.CONSOLIDATING,
            repo.getSkillItems(TargetLanguage.MANDARIN).single { it.id == updated.id }.masteryStage,
        )

        repo.saveSessionScorecard(
            SessionScorecard(
                sessionId = id2,
                newItemsCount = 2,
                retrievalTurns = 6,
                introTurns = 2,
                scoringVersion = 2,
            ),
        )
        assertEquals(id2, repo.getLatestScorecard(TargetLanguage.MANDARIN)?.sessionId)
        assertTrue("Expected dataVersion to advance on writes", repo.dataVersion.value > initialVersion)
    }
}
