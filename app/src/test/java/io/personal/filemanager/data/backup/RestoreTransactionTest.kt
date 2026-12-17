package io.personal.filemanager.data.backup

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RestoreTransactionTest {
    private class Fixture {
        val events = mutableListOf<String>()
        var snapshotExists = false
        var sort: String? = null
        var notes = "current"
        var snapshotFails = false
        var settingsFail = false
        var databaseFails = false
        var rollbackFails = false

        suspend fun run() = restoreWithVerifiedSnapshot(
            prepare = {
                events += "snapshot"
                if (snapshotFails) throw IOException("snapshot")
                snapshotExists = true
                val originalSort = sort
                RestoreRecovery(
                    restoreSettings = {
                        events += "rollback"
                        if (rollbackFails) throw IOException("rollback")
                        sort = originalSort
                    },
                    discard = { events += "discard"; snapshotExists = false },
                )
            },
            applySettings = {
                events += "settings"
                if (settingsFail) throw IOException("settings")
                sort = "date"
            },
            replaceDatabase = {
                events += "database"
                if (databaseFails) throw IOException("SQLite transaction")
                notes = "replacement"
            },
        )
    }

    @Test fun successReplacesDatabaseLast() = runBlocking {
        val f = Fixture()
        assertEquals(RestoreOutcome.Success, f.run())
        assertEquals(listOf("snapshot", "settings", "database", "discard"), f.events)
        assertEquals("date", f.sort)
        assertEquals("replacement", f.notes)
        assertFalse(f.snapshotExists)
    }

    @Test fun snapshotFailureDoesNotModifyEitherStore() = runBlocking {
        val f = Fixture().apply { snapshotFails = true }
        assertEquals(RestoreOutcome.SnapshotFailed, f.run())
        assertEquals(listOf("snapshot"), f.events)
        assertNull(f.sort)
        assertEquals("current", f.notes)
    }

    @Test fun settingsFailureDoesNotStartDatabaseReplacement() = runBlocking {
        val f = Fixture().apply { settingsFail = true }
        assertEquals(RestoreOutcome.RolledBack, f.run())
        assertEquals(listOf("snapshot", "settings", "rollback", "discard"), f.events)
        assertEquals("current", f.notes)
        assertNull(f.sort)
    }

    @Test fun databaseFailureRestoresEvenOriginallyMissingSettings() = runBlocking {
        val f = Fixture().apply { databaseFails = true }
        assertEquals(RestoreOutcome.RolledBack, f.run())
        assertEquals(listOf("snapshot", "settings", "database", "rollback", "discard"), f.events)
        assertNull(f.sort)
        assertEquals("current", f.notes)
        assertFalse(f.snapshotExists)
    }

    @Test fun rollbackFailureIsDistinctAndKeepsSnapshot() = runBlocking {
        val f = Fixture().apply { databaseFails = true; rollbackFails = true }
        assertEquals(RestoreOutcome.RollbackFailed, f.run())
        assertEquals(listOf("snapshot", "settings", "database", "rollback"), f.events)
        assertEquals("date", f.sort)
        assertEquals("current", f.notes)
        assertTrue(f.snapshotExists)
    }

    @Test fun cancellationDuringApplyDoesNotInterruptRollback() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        var settingsChanged = false
        var discarded = false
        val job = launch {
            restoreWithVerifiedSnapshot(
                prepare = {
                    RestoreRecovery(
                        restoreSettings = { settingsChanged = false },
                        discard = { discarded = true },
                    )
                },
                applySettings = {
                    settingsChanged = true
                    started.complete(Unit)
                    proceed.await()
                },
                replaceDatabase = { throw IOException("SQLite transaction") },
            )
        }
        withTimeout(3_000) {
            started.await()
            job.cancel()
            proceed.complete(Unit)
            job.join()
        }
        assertFalse(settingsChanged)
        assertTrue(discarded)
    }
}
