package com.lix.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SqliteSessionRepositoryContractTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val dbName = "lix_sessions_contract_test.db"

    @After
    fun tearDown() {
        context.deleteDatabase(dbName)
    }

    @Test
    fun sqliteRepositoryMatchesSharedSessionRepositoryContract() = runBlocking {
        SqliteSessionRepository(context, dbName).use { repo ->
            checkSessionRepository(repo)
        }
    }

    @Test
    fun summaryFallback() = runBlocking {
        SqliteSessionRepository(context, dbName).use { checkSummaryFallback(it) }
    }
}
