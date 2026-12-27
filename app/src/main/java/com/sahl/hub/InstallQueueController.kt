package com.sahl.hub

/**
 * Pure, unit-testable live queue state machine for Sahl Hub v2.0.
 *
 * Supports:
 * - Single-tap enqueueing while another download/install is already in progress
 * - Batch enqueueing (always keeping Sahl Hub self-update last)
 * - Cancelling an individual queued or active item without aborting the rest of the queue
 * - Cancelling the entire queue cleanly
 * - Tracking failed items so the user can 1-tap "Retry Failed"
 */
class InstallQueueController(
    private val selfPackageName: String = BatchInstallQueue.SELF_PACKAGE_NAME,
) {
    data class QueueItem(
        val app: CatalogApp,
        val release: ReleaseInfo,
        val isUpdate: Boolean,
    )

    data class Snapshot(
        val active: QueueItem? = null,
        val activeProgress: DownloadProgress? = null,
        val pending: List<QueueItem> = emptyList(),
        val completedCount: Int = 0,
        val failedItems: List<Pair<QueueItem, String>> = emptyList(),
        val cancelledCount: Int = 0,
        val mode: BatchMode = BatchMode.INSTALL,
    ) {
        val isRunning: Boolean get() = active != null || pending.isNotEmpty()
        val totalInSession: Int get() = completedCount + failedItems.size + cancelledCount + (if (active != null) 1 else 0) + pending.size
        val currentIndexOneBased: Int get() = (completedCount + failedItems.size + cancelledCount + 1).coerceAtMost(totalInSession.coerceAtLeast(1))
        val activeOrQueuedPackages: Set<String>
            get() {
                val out = HashSet<String>()
                active?.let { out.add(it.app.packageName) }
                pending.forEach { out.add(it.app.packageName) }
                return out
            }
    }

    private val lock = Any()
    private var active: QueueItem? = null
    private var activeProgress: DownloadProgress? = null
    private var activeCancelled = false
    private val pending = ArrayList<QueueItem>()
    private var completedCount = 0
    private val failedItems = ArrayList<Pair<QueueItem, String>>()
    private var cancelledCount = 0
    private var mode: BatchMode = BatchMode.INSTALL

    fun snapshot(): Snapshot = synchronized(lock) {
        Snapshot(
            active = active,
            activeProgress = activeProgress,
            pending = pending.toList(),
            completedCount = completedCount,
            failedItems = failedItems.toList(),
            cancelledCount = cancelledCount,
            mode = mode,
        )
    }

    /**
     * Adds one or more items to the queue, deduplicating already active/queued packages and keeping
     * Sahl Hub (`selfPackageName`) last. Returns the number of newly added items.
     */
    fun enqueue(items: List<QueueItem>, preferredMode: BatchMode): Int = synchronized(lock) {
        if (items.isEmpty()) return 0
        val wasIdle = active == null && pending.isEmpty()
        if (wasIdle) {
            completedCount = 0
            failedItems.clear()
            cancelledCount = 0
            mode = preferredMode
        }

        val existing = HashSet<String>()
        active?.let { existing.add(it.app.packageName) }
        pending.forEach { existing.add(it.app.packageName) }

        var added = 0
        for (item in items) {
            if (existing.add(item.app.packageName)) {
                pending.add(item)
                added++
            }
        }
        // Keep self-update at the very end so Sahl Hub doesn't restart mid-queue
        if (pending.size > 1) {
            val others = pending.filterNot { it.app.packageName == selfPackageName }
            val self = pending.filter { it.app.packageName == selfPackageName }
            pending.clear()
            pending.addAll(others)
            pending.addAll(self)
        }
        added
    }

    /** Pops the next item to execute, or returns null when the queue is drained. */
    fun pollNext(): QueueItem? = synchronized(lock) {
        if (active != null) return null
        if (pending.isEmpty()) return null
        val next = pending.removeAt(0)
        active = next
        activeCancelled = false
        activeProgress = DownloadProgress(DownloadPhase.DOWNLOADING, percent = 0)
        next
    }

    fun updateActiveProgress(progress: DownloadProgress) = synchronized(lock) {
        if (active != null) {
            activeProgress = progress
        }
    }

    fun isActiveCancelled(): Boolean = synchronized(lock) { activeCancelled }

    fun isPackageQueuedOrActive(packageName: String): Boolean = synchronized(lock) {
        active?.app?.packageName == packageName || pending.any { it.app.packageName == packageName }
    }

    /**
     * Cancels a single package (removes from pending or flags active download for cancellation).
     * Returns true if the package was found and cancelled.
     */
    fun cancelPackage(packageName: String): Boolean = synchronized(lock) {
        if (active?.app?.packageName == packageName) {
            activeCancelled = true
            return true
        }
        val removed = pending.removeAll { it.app.packageName == packageName }
        if (removed) {
            cancelledCount++
        }
        removed
    }

    /** Cancels both the active item and every pending item in the queue. */
    fun cancelAll() = synchronized(lock) {
        if (active != null) {
            activeCancelled = true
        }
        cancelledCount += pending.size
        pending.clear()
    }

    /** Marks the active item finished and clears the active slot. */
    fun finishActive(succeeded: Boolean, cancelled: Boolean = false, errorMessage: String? = null) = synchronized(lock) {
        val current = active ?: return
        when {
            succeeded -> completedCount++
            cancelled || activeCancelled -> cancelledCount++
            else -> failedItems.add(current to (errorMessage ?: "Failed"))
        }
        active = null
        activeProgress = null
        activeCancelled = false
    }

    fun clearSessionStats() = synchronized(lock) {
        if (active == null && pending.isEmpty()) {
            completedCount = 0
            failedItems.clear()
            cancelledCount = 0
        }
    }
}
