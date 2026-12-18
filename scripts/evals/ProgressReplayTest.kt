package com.lix.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lix.app.domain.model.TargetLanguage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ProgressReplayTest {
    @Test
    fun accumulates() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "progress_replay.db"
        val zh = TargetLanguage.MANDARIN
        try {
            SqliteSessionRepository(context, name).use { repo ->
                repeat(2) {
                    repo.recordPracticeDay("2026-12-01", zh, 1, 2, 3)
                    repo.recordEpisodeCompleted("zh_ep01", zh, it.toLong())
                }
                assertEquals(6, repo.getPracticeDays(zh, "2026-12-01").single().spokenSeconds)
                assertEquals(2, repo.getEpisodeProgress(zh)["zh_ep01"]?.completedCount)
            }
        } finally {
            context.deleteDatabase(name)
        }
        Unit
    }
}
