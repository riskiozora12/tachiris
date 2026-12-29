package eu.kanade.tachiyomi.extension.installer

import java.util.IdentityHashMap

/**
 * Cancellation state for one in-flight package install (P10-501).
 *
 * The installer queue used to advance as soon as a cancel arrived before the
 * PackageInstaller session existed, while the install coroutine went on to
 * commit anyway: the extension installed silently after the user cancelled,
 * a second session started beside it, and the first session's result was
 * dropped as stale. This gate makes the cancel/commit race explicit: a
 * cancel that lands before [tryCommit] wins and the commit must not happen;
 * a cancel after it loses and the real result is reported instead of a
 * pretend "cancelled". [finish] returns true exactly once, so the queue is
 * advanced by one terminal result only.
 */
class InstallSessionGate {

    class Token internal constructor()

    enum class CancelResult {
        /** Cancel recorded before commit; the install must be abandoned. */
        CANCELLED_BEFORE_COMMIT,

        /** Too late to cancel; the session result decides the outcome. */
        ALREADY_COMMITTED,

        /** No live install for this token; the queue may drop the entry. */
        NOT_ACTIVE,
    }

    private class State {
        var cancelled = false
        var committed = false
    }

    private val states = IdentityHashMap<Token, State>()

    @Synchronized
    fun register(): Token = Token().also { states[it] = State() }

    @Synchronized
    fun requestCancel(token: Token): CancelResult {
        val state = states[token] ?: return CancelResult.NOT_ACTIVE
        if (state.committed) return CancelResult.ALREADY_COMMITTED
        state.cancelled = true
        return CancelResult.CANCELLED_BEFORE_COMMIT
    }

    @Synchronized
    fun isCancelled(token: Token): Boolean = states[token]?.cancelled == true

    /** Atomically claims the commit; false means a cancel already won. */
    @Synchronized
    fun tryCommit(token: Token): Boolean {
        val state = states[token] ?: return false
        if (state.cancelled || state.committed) return false
        state.committed = true
        return true
    }

    /** True only for the first terminal result of this install. */
    @Synchronized
    fun finish(token: Token): Boolean = states.remove(token) != null
}
