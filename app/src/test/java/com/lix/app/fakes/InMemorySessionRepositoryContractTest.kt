package com.lix.app.fakes

import com.lix.app.data.checkSessionRepository
import com.lix.app.data.checkSummaryFallback
import kotlinx.coroutines.test.runTest
import org.junit.Test

class InMemorySessionRepositoryContractTest {
    @Test
    fun sharedContract() = runTest {
        checkSessionRepository(InMemorySessionRepository(seedStarterCurriculum = true))
    }

    @Test
    fun summaryFallback() = runTest {
        checkSummaryFallback(InMemorySessionRepository())
    }
}
