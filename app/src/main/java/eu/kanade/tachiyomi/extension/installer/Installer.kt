package eu.kanade.tachiyomi.extension.installer

import android.app.Service
import android.net.Uri
import androidx.annotation.CallSuper
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.model.InstallStep
import logcat.LogPriority
import mihon.app.di.appGraph
import tachiyomi.core.common.util.system.logcat
import java.util.Collections
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * Base implementation class for extension installer. To be used inside a foreground [Service].
 */
@OptIn(ExperimentalAtomicApi::class)
abstract class Installer(private val service: Service) {

    private val extensionManager: ExtensionManager by lazy { service.appGraph.extensionManager }

    private var waitingInstall = AtomicReference<Entry?>(null)

    // Guarded by itself: cancellation comes from any thread, not only main
    private val queue = Collections.synchronizedList(mutableListOf<Entry>())

    private val cancelListener: (Long) -> Unit = { downloadId -> cancelQueue(downloadId) }

    /**
     * Installer readiness. If false, queue check will not run.
     *
     * @see checkQueue
     */
    abstract var ready: Boolean

    /** P22-INT-01: service decides when to stop, since several installers share it. */
    var onQueueEmpty: (() -> Unit)? = null

    fun isIdle(): Boolean = synchronized(queue) { queue.isEmpty() } && waitingInstall.load() == null

    protected fun notifyQueueEmpty() {
        onQueueEmpty?.invoke() ?: service.stopSelf()
    }

    /**
     * Add an item to install queue.
     *
     * @param downloadId Download ID as known by [ExtensionManager]
     * @param uri Uri of APK to install
     */
    fun addToQueue(downloadId: Long, uri: Uri) {
        queue.add(Entry(downloadId, uri))
        checkQueue()
    }

    /**
     * Proceeds to install the APK of this entry inside this method. Call [continueQueue]
     * when the install process for this entry is finished to continue the queue.
     *
     * @param entry The [Entry] of item to process
     * @see continueQueue
     */
    @CallSuper
    open fun processEntry(entry: Entry) {
        extensionManager.setInstalling(entry.downloadId)
    }

    /**
     * Called before queue continues. Override this to handle when the removed entry is
     * currently being processed.
     *
     * @return true if this entry can be removed from queue.
     */
    open fun cancelEntry(entry: Entry): Boolean {
        return true
    }

    /**
     * Tells the queue to continue processing the next entry and updates the install step
     * of the completed entry ([waitingInstall]) to [ExtensionManager].
     *
     * @param resultStep new install step for the processed entry.
     * @see waitingInstall
     */
    fun continueQueue(resultStep: InstallStep) {
        val completedEntry = waitingInstall.exchange(null)
        if (completedEntry != null) {
            extensionManager.updateInstallStep(completedEntry.downloadId, resultStep)
            checkQueue()
        }
    }

    /**
     * Checks the queue. The provided service will be stopped if the queue is empty.
     * Will not be run when not ready.
     *
     * @see ready
     */
    fun checkQueue() {
        if (!ready) {
            return
        }
        val nextEntry = synchronized(queue) {
            if (queue.isEmpty()) {
                notifyQueueEmpty()
                return
            }
            if (!waitingInstall.compareAndSet(null, queue.first())) return
            queue.removeAt(0)
        }
        processEntry(nextEntry)
    }

    /**
     * Call this method when the provided service is destroyed.
     */
    @CallSuper
    open fun onDestroy() {
        cancelListeners -= cancelListener
        val remaining = synchronized(queue) { queue.toList().also { queue.clear() } }
        remaining.forEach {
            logcat(LogPriority.INFO) { "The installer stopped before installing ${it.downloadId}" }
            extensionManager.updateInstallStep(it.downloadId, InstallStep.Error)
        }
        // SY -->
        waitingInstall.exchange(null)?.let {
            extensionManager.updateInstallStep(it.downloadId, InstallStep.Error)
        }
        // SY <--
    }

    protected fun getActiveEntry(): Entry? = waitingInstall.load()

    /**
     * Reports the terminal step for [entry] without completing a different
     * entry that has since become the waiting one (P10-501: a late result
     * used to be dropped, or would have finished the wrong install).
     */
    protected fun completeEntry(entry: Entry, resultStep: InstallStep) {
        if (getActiveEntry() == entry) {
            continueQueue(resultStep)
        } else {
            extensionManager.updateInstallStep(entry.downloadId, resultStep)
            checkQueue()
        }
    }

    // SY -->

    /** Removes and returns every queued and in-flight entry. */
    protected fun drainEntries(): List<Entry> {
        val waiting = waitingInstall.exchange(null)
        val queued = synchronized(queue) { queue.toList().also { queue.clear() } }
        return listOfNotNull(waiting) + queued
    }
    // SY <--

    /**
     * Cancels queue for the provided download ID if exists.
     *
     * @param downloadId Download ID as known by [ExtensionManager]
     */
    private fun cancelQueue(downloadId: Long) {
        val waitingInstall = this.waitingInstall.load()
        // Every new install cancels its own previous attempt first, which mustn't hit another extension's install
        val toCancel = synchronized(queue) { queue.find { it.downloadId == downloadId } }
            ?: waitingInstall?.takeIf { it.downloadId == downloadId }
            ?: return
        if (cancelEntry(toCancel)) {
            queue.remove(toCancel)
            if (waitingInstall == toCancel) {
                // Currently processing removed entry, continue queue
                this.waitingInstall.store(null)
                checkQueue()
            }
            extensionManager.updateInstallStep(downloadId, InstallStep.Idle)
        }
    }

    /**
     * Install item to queue.
     *
     * @param downloadId Download ID as known by [ExtensionManager]
     * @param uri Uri of APK to install
     */
    data class Entry(val downloadId: Long, val uri: Uri)

    init {
        cancelListeners += cancelListener
    }

    companion object {
        private val cancelListeners = CopyOnWriteArraySet<(Long) -> Unit>()

        /**
         * Attempts to cancel the installation entry for the provided download ID.
         *
         * Runs on the calling thread, so the cancellation is done by the time this returns.
         *
         * @param downloadId Download ID as known by [ExtensionManager]
         */
        fun cancelInstallQueue(downloadId: Long) {
            cancelListeners.forEach { it(downloadId) }
        }
    }
}
