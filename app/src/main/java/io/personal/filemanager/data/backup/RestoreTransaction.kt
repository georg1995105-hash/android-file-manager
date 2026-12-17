package io.personal.filemanager.data.backup

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal enum class RestoreOutcome { Success, SnapshotFailed, RolledBack, RollbackFailed }

internal class RestoreRecovery(
    val restoreSettings: suspend () -> Unit,
    val discard: () -> Unit,
)

/** The SQLite replacement must be the last step and transactional. */
internal suspend fun restoreWithVerifiedSnapshot(
    prepare: suspend () -> RestoreRecovery,
    applySettings: suspend () -> Unit,
    replaceDatabase: suspend () -> Unit,
): RestoreOutcome {
    val recovery = try {
        prepare()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        return RestoreOutcome.SnapshotFailed
    }

    try {
        currentCoroutineContext().ensureActive()
    } catch (cancelled: CancellationException) {
        recovery.discard()
        throw cancelled
    }

    // Leaving the screen must not interrupt apply between the two stores or during rollback.
    return withContext(NonCancellable) {
        val outcome = try {
            applySettings()
            replaceDatabase()
            RestoreOutcome.Success
        } catch (_: Exception) {
            try {
                recovery.restoreSettings()
                RestoreOutcome.RolledBack
            } catch (_: Exception) {
                RestoreOutcome.RollbackFailed
            }
        }
        if (outcome != RestoreOutcome.RollbackFailed) recovery.discard()
        outcome
    }
}
