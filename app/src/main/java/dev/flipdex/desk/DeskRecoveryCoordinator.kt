package dev.flipdex.desk

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

fun interface RecoveryCancellable {
    fun cancel()
}

interface RecoveryMainScheduler {
    fun post(action: () -> Unit)
    fun postDelayed(delayMs: Long, action: () -> Unit): RecoveryCancellable
}

internal class AndroidRecoveryMainScheduler(
    private val handler: Handler = Handler(Looper.getMainLooper()),
) : RecoveryMainScheduler {
    override fun post(action: () -> Unit) {
        handler.post(action)
    }

    override fun postDelayed(delayMs: Long, action: () -> Unit): RecoveryCancellable {
        val runnable = Runnable { action() }
        handler.postDelayed(runnable, delayMs)
        return RecoveryCancellable { handler.removeCallbacks(runnable) }
    }
}

internal class DeskRecoveryCoordinator(
    private val store: SessionRecoveryStore,
    shell: RecoveryShell,
    private val mainScheduler: RecoveryMainScheduler,
    private val onUnbindHelper: () -> Unit,
    private val onStateChanged: (SessionRecoveryState) -> Unit = {},
    private val executor: Executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "flipdex-recovery").apply { isDaemon = true }
    },
    private val unbindTimeoutMs: Long = DEFAULT_UNBIND_TIMEOUT_MS,
) {
    private val engine = SessionRecoveryEngine(store, shell)
    private val lock = Any()

    private val _state = MutableStateFlow(SessionRecoveryState())
    val state: StateFlow<SessionRecoveryState> = _state.asStateFlow()

    @Volatile
    private var sessionActive: Boolean = false
    @Volatile
    private var hasUnrecoveredStaleJournal: Boolean = false
    private val inFlightCount = AtomicInteger(0)

    private var generation: Long = 0L
    private var pendingUnbindGen: Long? = null
    private var pendingUnbindTimeout: RecoveryCancellable? = null
    private var completedUnbindGen: Long? = null

    val isSessionActive: Boolean
        get() = sessionActive

    val isBusy: Boolean
        get() = inFlightCount.get() > 0

    val currentGeneration: Long
        get() = synchronized(lock) { generation }

    fun refreshFromStore(): SessionRecoveryState {
        val inspected = adjustForActiveSession(engine.inspectState())
        publishState(inspected)
        return inspected
    }

    /**
     * Advances the helper/session generation and cancels any pending unbind timeout from an
     * earlier stop/detach so a new session can never be unbound by a stale callback.
     */
    fun advanceGeneration(): Long {
        val toCancel: RecoveryCancellable?
        val nextGen: Long
        synchronized(lock) {
            generation += 1L
            nextGen = generation
            toCancel = pendingUnbindTimeout
            pendingUnbindTimeout = null
            pendingUnbindGen = null
        }
        toCancel?.cancel()
        return nextGen
    }

    fun startSession(
        forceDesktop: Boolean,
        matchInnerDpi: Boolean,
        innerDpi: Int,
        onComplete: ((SessionRecoveryState) -> Unit)? = null,
    ) {
        advanceGeneration()
        val wasActive = sessionActive
        sessionActive = true
        inFlightCount.incrementAndGet()

        executor.execute {
            try {
                if (!wasActive || hasUnrecoveredStaleJournal) {
                    when (store.load()) {
                        JournalLoadResult.Corrupt -> {
                            hasUnrecoveredStaleJournal = true
                            val corrupt = adjustForActiveSession(engine.inspectState())
                            publishState(corrupt)
                            if (onComplete != null) {
                                mainScheduler.post { onComplete(corrupt) }
                            }
                            return@execute
                        }
                        is JournalLoadResult.Loaded -> {
                            publishState(
                                _state.value.copy(
                                    status = RecoveryStatus.RECOVERING,
                                    canRetry = false,
                                )
                            )
                            val recovered = engine.recoverAll()
                            val postLoad = store.load()
                            if (recovered.hasPendingRecovery ||
                                recovered.failureReason != RecoveryFailureReason.NONE ||
                                postLoad !is JournalLoadResult.Empty
                            ) {
                                hasUnrecoveredStaleJournal = true
                                val aborted = adjustForActiveSession(
                                    when {
                                        postLoad is JournalLoadResult.Corrupt -> engine.inspectState()
                                        recovered.hasPendingRecovery ||
                                            recovered.failureReason != RecoveryFailureReason.NONE -> recovered
                                        else -> engine.inspectState()
                                    }
                                )
                                publishState(aborted)
                                if (onComplete != null) {
                                    mainScheduler.post { onComplete(aborted) }
                                }
                                return@execute
                            }
                            hasUnrecoveredStaleJournal = false
                        }
                        JournalLoadResult.Empty -> {
                            hasUnrecoveredStaleJournal = false
                        }
                    }
                }
                publishState(
                    _state.value.copy(
                        status = RecoveryStatus.APPLYING,
                        canRetry = false,
                    )
                )
                val result = adjustForActiveSession(
                    engine.applySession(
                        forceDesktop = forceDesktop,
                        matchInnerDpi = matchInnerDpi,
                        innerDpi = innerDpi,
                    )
                )
                publishState(result)
                if (onComplete != null) {
                    mainScheduler.post { onComplete(result) }
                }
            } finally {
                inFlightCount.decrementAndGet()
            }
        }
    }

    fun stopSession(
        unbindAfter: Boolean,
        onComplete: ((SessionRecoveryState) -> Unit)? = null,
    ) {
        sessionActive = false
        val stopGen = currentGeneration
        val timeoutToken = if (unbindAfter) scheduleUnbindTimeoutLocked(stopGen) else null
        inFlightCount.incrementAndGet()

        executor.execute {
            try {
                val current = _state.value
                publishState(
                    current.copy(
                        status = RecoveryStatus.RECOVERING,
                        canRetry = false,
                    )
                )
                val recovered = engine.recoverAll()
                val timedOut = synchronized(lock) { completedUnbindGen == stopGen && unbindAfter }
                val finalState = if (timedOut && recovered.hasPendingRecovery) {
                    recovered.copy(
                        status = RecoveryStatus.PENDING_RETRY,
                        failureReason = RecoveryFailureReason.TIMEOUT,
                        lastErrorMessage = SessionRecoveryEngine.messageFor(RecoveryFailureReason.TIMEOUT),
                        canRetry = true,
                    )
                } else {
                    recovered
                }
                publishState(finalState)
                mainScheduler.post {
                    timeoutToken?.cancel()
                    if (unbindAfter) {
                        maybeUnbindOnMain(stopGen)
                    }
                    onComplete?.invoke(finalState)
                }
            } finally {
                inFlightCount.decrementAndGet()
            }
        }
    }

    /**
     * Used on proactive detach or when disconnecting an idle helper: ensures any queued recovery
     * completes before unbinding, bounded by the 5s non-blocking timeout on main and guarded by
     * generation.
     */
    fun detachAndUnbind(onComplete: ((SessionRecoveryState) -> Unit)? = null) {
        sessionActive = false
        val stopGen = currentGeneration
        val alreadyScheduled = synchronized(lock) { pendingUnbindGen == stopGen }
        if (alreadyScheduled) {
            if (onComplete != null) {
                inFlightCount.incrementAndGet()
                executor.execute {
                    try {
                        val snapshot = _state.value
                        mainScheduler.post { onComplete(snapshot) }
                    } finally {
                        inFlightCount.decrementAndGet()
                    }
                }
            }
            return
        }

        val timeoutToken = scheduleUnbindTimeoutLocked(stopGen)
        inFlightCount.incrementAndGet()
        executor.execute {
            try {
                val loaded = store.load()
                val result = when (loaded) {
                    is JournalLoadResult.Loaded -> {
                        publishState(
                            _state.value.copy(
                                status = RecoveryStatus.RECOVERING,
                                canRetry = false,
                            )
                        )
                        engine.recoverAll()
                    }
                    JournalLoadResult.Corrupt -> engine.inspectState()
                    JournalLoadResult.Empty -> SessionRecoveryState()
                }
                val timedOut = synchronized(lock) { completedUnbindGen == stopGen }
                val finalState = if (timedOut && result.hasPendingRecovery) {
                    result.copy(
                        status = RecoveryStatus.PENDING_RETRY,
                        failureReason = RecoveryFailureReason.TIMEOUT,
                        lastErrorMessage = SessionRecoveryEngine.messageFor(RecoveryFailureReason.TIMEOUT),
                        canRetry = true,
                    )
                } else {
                    result
                }
                publishState(finalState)
                mainScheduler.post {
                    timeoutToken?.cancel()
                    maybeUnbindOnMain(stopGen)
                    onComplete?.invoke(finalState)
                }
            } finally {
                inFlightCount.decrementAndGet()
            }
        }
    }

    fun resetInnerDpi(onComplete: ((SessionRecoveryState) -> Unit)? = null) {
        inFlightCount.incrementAndGet()
        executor.execute {
            try {
                val result = adjustForActiveSession(engine.recoverInnerDpiOnly())
                publishState(result)
                if (onComplete != null) {
                    mainScheduler.post { onComplete(result) }
                }
            } finally {
                inFlightCount.decrementAndGet()
            }
        }
    }

    /**
     * Recovers a pending journal only when no session is currently active.
     * Used for reconnect after a dead session and for Wave E UI retry.
     */
    fun recoverPendingIfIdle(
        unbindAfter: Boolean = false,
        onComplete: ((SessionRecoveryState) -> Unit)? = null,
    ): Boolean {
        if (sessionActive) return false
        val opGen = currentGeneration
        val timeoutToken = if (unbindAfter) scheduleUnbindTimeoutLocked(opGen) else null
        inFlightCount.incrementAndGet()

        executor.execute {
            try {
                if (sessionActive) {
                    val snapshot = _state.value
                    mainScheduler.post {
                        timeoutToken?.cancel()
                        onComplete?.invoke(snapshot)
                    }
                    return@execute
                }
                publishState(
                    _state.value.copy(
                        status = RecoveryStatus.RECOVERING,
                        canRetry = false,
                    )
                )
                val result = engine.recoverAll()
                val timedOut = synchronized(lock) { completedUnbindGen == opGen && unbindAfter }
                val finalState = if (timedOut && result.hasPendingRecovery) {
                    result.copy(
                        status = RecoveryStatus.PENDING_RETRY,
                        failureReason = RecoveryFailureReason.TIMEOUT,
                        lastErrorMessage = SessionRecoveryEngine.messageFor(RecoveryFailureReason.TIMEOUT),
                        canRetry = true,
                    )
                } else {
                    result
                }
                publishState(finalState)
                mainScheduler.post {
                    timeoutToken?.cancel()
                    if (unbindAfter) {
                        maybeUnbindOnMain(opGen)
                    }
                    onComplete?.invoke(finalState)
                }
            } finally {
                inFlightCount.decrementAndGet()
            }
        }
        return true
    }

    fun onHelperDisconnected() {
        updatePendingFailure(RecoveryFailureReason.HELPER_UNAVAILABLE)
    }

    fun onPermissionLost() {
        updatePendingFailure(RecoveryFailureReason.PERMISSION_LOST)
    }

    private fun updatePendingFailure(reason: RecoveryFailureReason) {
        val loaded = store.load()
        when (loaded) {
            JournalLoadResult.Empty -> {
                if (!sessionActive) publishState(SessionRecoveryState())
            }
            JournalLoadResult.Corrupt -> publishState(engine.inspectState())
            is JournalLoadResult.Loaded -> {
                publishState(
                    SessionRecoveryState(
                        status = RecoveryStatus.PENDING_RETRY,
                        hasPendingRecovery = true,
                        pendingItemsCount = loaded.journal.itemCount,
                        failureReason = reason,
                        lastErrorMessage = SessionRecoveryEngine.messageFor(reason),
                        canRetry = !sessionActive,
                    )
                )
            }
        }
    }

    private fun scheduleUnbindTimeoutLocked(stopGen: Long): RecoveryCancellable? {
        val prevToCancel: RecoveryCancellable?
        val handle = mainScheduler.postDelayed(unbindTimeoutMs) {
            handleUnbindTimeoutOnMain(stopGen)
        }
        synchronized(lock) {
            if (generation != stopGen) {
                handle.cancel()
                return null
            }
            prevToCancel = pendingUnbindTimeout
            pendingUnbindTimeout = handle
            pendingUnbindGen = stopGen
            if (completedUnbindGen == stopGen) {
                completedUnbindGen = null
            }
        }
        prevToCancel?.cancel()
        return handle
    }

    private fun handleUnbindTimeoutOnMain(stopGen: Long) {
        val shouldUnbind = synchronized(lock) {
            if (generation != stopGen || completedUnbindGen == stopGen) {
                false
            } else {
                pendingUnbindTimeout = null
                pendingUnbindGen = null
                completedUnbindGen = stopGen
                true
            }
        }
        if (!shouldUnbind) return

        // Preserve pending journal on timeout and mark PENDING_RETRY for Wave E UI.
        val loaded = store.load()
        when (loaded) {
            is JournalLoadResult.Loaded -> {
                publishState(
                    SessionRecoveryState(
                        status = RecoveryStatus.PENDING_RETRY,
                        hasPendingRecovery = true,
                        pendingItemsCount = loaded.journal.itemCount,
                        failureReason = RecoveryFailureReason.TIMEOUT,
                        lastErrorMessage = SessionRecoveryEngine.messageFor(RecoveryFailureReason.TIMEOUT),
                        canRetry = !sessionActive,
                    )
                )
            }
            JournalLoadResult.Corrupt -> publishState(engine.inspectState())
            JournalLoadResult.Empty -> {
                // Recovery may have been mid-flight before saving/clearing; keep TIMEOUT status if still recovering.
                if (_state.value.status == RecoveryStatus.RECOVERING) {
                    publishState(
                        _state.value.copy(
                            status = RecoveryStatus.PENDING_RETRY,
                            failureReason = RecoveryFailureReason.TIMEOUT,
                            lastErrorMessage = SessionRecoveryEngine.messageFor(RecoveryFailureReason.TIMEOUT),
                            canRetry = !sessionActive,
                        )
                    )
                }
            }
        }
        onUnbindHelper()
    }

    private fun maybeUnbindOnMain(stopGen: Long) {
        val shouldUnbind = synchronized(lock) {
            if (generation != stopGen || completedUnbindGen == stopGen) {
                false
            } else {
                pendingUnbindTimeout = null
                pendingUnbindGen = null
                completedUnbindGen = stopGen
                true
            }
        }
        if (shouldUnbind) {
            onUnbindHelper()
        }
    }

    private fun adjustForActiveSession(state: SessionRecoveryState): SessionRecoveryState {
        return if (sessionActive) {
            state.copy(canRetry = false)
        } else {
            state
        }
    }

    private fun publishState(newState: SessionRecoveryState) {
        _state.value = newState
        onStateChanged(newState)
    }

    companion object {
        const val DEFAULT_UNBIND_TIMEOUT_MS = 5_000L
    }
}
