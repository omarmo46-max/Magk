package com.magk.app.sandbox.engine.snapshot

import com.magk.app.sandbox.engine.KeyValueStore

/** A rollback the user asked for that has not finished yet. */
data class PendingRollback(val distro: String, val snapshotId: String, val attempts: Int)

/** What the last rollback did, kept until the user dismisses it so a failure is never only a log line. */
data class RollbackOutcome(
    val snapshotId: String,
    val atMs: Long,
    val success: Boolean,
    val restoredFiles: Int,
    val deletedEntries: Int,
    /** Problems, most important first (capped). Empty when [success]. */
    val problems: List<String>,
)

/**
 * Persistence of a requested rollback and of its result.
 *
 * The request is written durably (the app restarts right after asking) and is only removed once the
 * rollback has actually finished, so an app that is killed half-way resumes it on the next start instead
 * of forgetting it with the rootfs left in a mixed state. Rolling back is idempotent: running it again
 * only repairs what is still different from the snapshot.
 */
class RollbackStateStore(private val store: KeyValueStore) {
    fun request(distro: String, snapshotId: String) =
        store.putStringDurable(K_PENDING, "$distro|$snapshotId|0")

    fun pending(): PendingRollback? {
        val p = store.getString(K_PENDING)?.split('|') ?: return null
        if (p.size < 2 || p[0].isEmpty() || p[1].isEmpty()) return null
        return PendingRollback(p[0], p[1], p.getOrNull(2)?.toIntOrNull() ?: 0)
    }

    /** Counts an attempt BEFORE it starts, so a crash during it is visible on the next boot. */
    fun markAttempt(p: PendingRollback) = store.putStringDurable(K_PENDING, "${p.distro}|${p.snapshotId}|${p.attempts + 1}")

    fun clearPending() = store.putStringDurable(K_PENDING, null)

    fun saveOutcome(o: RollbackOutcome) {
        val lines = ArrayList<String>()
        lines += listOf(o.snapshotId, o.atMs, if (o.success) 1 else 0, o.restoredFiles, o.deletedEntries).joinToString("\t")
        o.problems.take(MAX_PROBLEMS).forEach { lines += it.replace('\n', ' ').take(300) }
        store.putStringDurable(K_OUTCOME, lines.joinToString("\n"))
    }

    fun outcome(): RollbackOutcome? {
        val lines = store.getString(K_OUTCOME)?.lines() ?: return null
        val h = lines.firstOrNull()?.split('\t') ?: return null
        if (h.size < 5) return null
        return runCatching {
            RollbackOutcome(h[0], h[1].toLong(), h[2] == "1", h[3].toInt(), h[4].toInt(), lines.drop(1).filter { it.isNotBlank() })
        }.getOrNull()
    }

    fun dismissOutcome() = store.putStringDurable(K_OUTCOME, null)

    companion object {
        const val MAX_ATTEMPTS = 3
        const val MAX_PROBLEMS = 20
        private const val K_PENDING = "pending_rollback"
        private const val K_OUTCOME = "last_rollback"
    }
}

/**
 * Applies a pending rollback at boot. All decisions live here (not in Android code) so they are tested.
 *
 * @param activeDistro dirName of the distro whose rootfs is live now.
 * @param rollback performs the rollback of [PendingRollback.snapshotId] on the active distro's store.
 */
object RollbackRunner {
    fun run(
        state: RollbackStateStore,
        activeDistro: String,
        now: () -> Long = System::currentTimeMillis,
        rollback: (String) -> RollbackReport,
    ): RollbackOutcome? {
        val p = state.pending() ?: return null
        fun finish(success: Boolean, problems: List<String>, r: RollbackReport? = null): RollbackOutcome {
            val o = RollbackOutcome(p.snapshotId, now(), success, r?.restoredFiles ?: 0, r?.deletedEntries ?: 0, problems)
            state.saveOutcome(o); state.clearPending()
            return o
        }
        if (p.attempts >= RollbackStateStore.MAX_ATTEMPTS) {
            return finish(false, listOf("gave up: the app stopped ${p.attempts} times while applying this rollback"))
        }
        if (p.distro != activeDistro) {
            // The snapshot belongs to another distribution's rootfs; applying it here would delete the wrong files.
            return finish(false, listOf("not applied: the snapshot is for '${p.distro}' but '$activeDistro' is active now"))
        }
        state.markAttempt(p)
        return try {
            val r = rollback(p.snapshotId)
            finish(r.errors.isEmpty(), r.errors, r)
        } catch (t: Throwable) {
            val missing = t is java.io.IOException && t.message?.contains("not found") == true
            if (missing) finish(false, listOf(t.message ?: "snapshot not found"))
            else {
                // Keep the request: it is retried on the next start, up to MAX_ATTEMPTS.
                state.saveOutcome(RollbackOutcome(p.snapshotId, now(), false, 0, 0, listOf("${t.javaClass.simpleName}: ${t.message} (will retry)")))
                null
            }
        }
    }
}
