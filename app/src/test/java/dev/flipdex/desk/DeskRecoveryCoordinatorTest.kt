package dev.flipdex.desk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.Executor

class DeskRecoveryCoordinatorTest {
    @get:Rule
    val temp = TemporaryFolder()

    private class ManualExecutor : Executor {
        private val queue = ArrayDeque<Runnable>()

        override fun execute(command: Runnable) {
            queue.addLast(command)
        }

        fun runNext(): Boolean {
            val next = queue.removeFirstOrNull() ?: return false
            next.run()
            return true
        }

        fun drainAll() {
            while (runNext()) {
                // drain FIFO queue
            }
        }

        val pendingCount: Int get() = queue.size
    }

    private class ManualMainScheduler : RecoveryMainScheduler {
        private data class DelayedTask(
            val runAtMs: Long,
            var cancelled: Boolean = false,
            val action: () -> Unit,
        )

        var nowMs: Long = 0L
        private val immediate = ArrayDeque<() -> Unit>()
        private val delayed = mutableListOf<DelayedTask>()

        override fun post(action: () -> Unit) {
            immediate.addLast(action)
        }

        override fun postDelayed(delayMs: Long, action: () -> Unit): RecoveryCancellable {
            val task = DelayedTask(runAtMs = nowMs + delayMs, action = action)
            delayed.add(task)
            return RecoveryCancellable { task.cancelled = true }
        }

        fun drainPosted() {
            while (immediate.isNotEmpty()) {
                immediate.removeFirst().invoke()
            }
        }

        fun advanceBy(deltaMs: Long) {
            nowMs += deltaMs
            val due = delayed.filter { !it.cancelled && it.runAtMs <= nowMs }
            delayed.removeAll(due.toSet())
            due.forEach { it.action() }
            drainPosted()
        }

        fun activeDelayedCount(): Int = delayed.count { !it.cancelled }
    }

    private class RecordingShell(
        private val events: MutableList<String>,
    ) : RecoveryShell {
        val settings = mutableMapOf<String, String>()
        var physicalDpi = 420
        var overrideDpi: Int? = null
        var unavailable = false

        override fun exec(command: String): ShellExecResult {
            events.add("shell:$command")
            if (unavailable) return ShellExecResult.Unavailable
            return when {
                command.startsWith("settings get global ") -> {
                    val key = command.removePrefix("settings get global ")
                    ShellExecResult.Output(settings[key] ?: "null")
                }
                command.startsWith("settings put global ") -> {
                    val parts = command.removePrefix("settings put global ").split(' ')
                    settings[parts[0]] = parts[1]
                    ShellExecResult.Output("")
                }
                command.startsWith("settings delete global ") -> {
                    val key = command.removePrefix("settings delete global ")
                    settings.remove(key)
                    ShellExecResult.Output("")
                }
                command == "wm density -d 0" -> {
                    val out = buildString {
                        append("Physical density: ").append(physicalDpi)
                        overrideDpi?.let { append("\nOverride density: ").append(it) }
                    }
                    ShellExecResult.Output(out)
                }
                command == "wm density reset -d 0" -> {
                    overrideDpi = null
                    ShellExecResult.Output("")
                }
                command.startsWith("wm density ") && command.endsWith(" -d 0") -> {
                    overrideDpi = command.removePrefix("wm density ").removeSuffix(" -d 0").toInt()
                    ShellExecResult.Output("")
                }
                else -> ShellExecResult.Error
            }
        }
    }

    @Test
    fun stopQueuesUnbindStrictlyAfterRecoveryInSameOrder() {
        val events = mutableListOf<String>()
        val store = FileSessionRecoveryStore(temp.newFolder("order"))
        val shell = RecordingShell(events)
        val executor = ManualExecutor()
        val main = ManualMainScheduler()

        val coordinator = DeskRecoveryCoordinator(
            store = store,
            shell = shell,
            mainScheduler = main,
            onUnbindHelper = { events.add("unbind") },
            executor = executor,
        )

        coordinator.startSession(forceDesktop = true, matchInnerDpi = true, innerDpi = 160)
        executor.drainAll()
        main.drainPosted()
        events.clear()

        coordinator.stopSession(unbindAfter = true)
        // Before background recovery finishes, unbind must NOT have fired.
        assertFalse(events.contains("unbind"))
        assertEquals(1, main.activeDelayedCount())

        executor.drainAll()
        // Recovery commands ran; unbind is posted to main after recovery.
        assertTrue(events.any { it.startsWith("shell:wm density reset") })
        assertFalse(events.contains("unbind"))

        main.drainPosted()
        assertEquals("unbind", events.last())
        assertEquals(1, events.count { it == "unbind" })
        // Timeout must be cancelled once recovery completes.
        assertEquals(0, main.activeDelayedCount())
        assertEquals(JournalLoadResult.Empty, store.load())
    }

    @Test
    fun stopTimeout5sOnMainUnbindsWithoutBlockingAndKeepsJournal() {
        val events = mutableListOf<String>()
        val store = FileSessionRecoveryStore(temp.newFolder("timeout"))
        val shell = RecordingShell(events)
        val executor = ManualExecutor()
        val main = ManualMainScheduler()

        val coordinator = DeskRecoveryCoordinator(
            store = store,
            shell = shell,
            mainScheduler = main,
            onUnbindHelper = { events.add("unbind") },
            executor = executor,
        )

        coordinator.startSession(forceDesktop = true, matchInnerDpi = true, innerDpi = 160)
        executor.drainAll()
        main.drainPosted()
        events.clear()

        coordinator.stopSession(unbindAfter = true)
        // Simulate hung recovery: executor task has NOT finished yet.
        main.advanceBy(4_999L)
        assertFalse(events.contains("unbind"))

        // At 5,000ms, non-blocking timeout fires on main, unbinds, and preserves journal.
        main.advanceBy(1L)
        assertEquals(listOf("unbind"), events)
        assertEquals(RecoveryStatus.PENDING_RETRY, coordinator.state.value.status)
        assertEquals(RecoveryFailureReason.TIMEOUT, coordinator.state.value.failureReason)
        assertTrue(coordinator.state.value.hasPendingRecovery)
        assertTrue(coordinator.state.value.canRetry)
        assertTrue(store.load() is JournalLoadResult.Loaded)

        // When the stuck recovery eventually runs after helper was unbound, it must not unbind twice
        // and must preserve the journal.
        shell.unavailable = true
        executor.drainAll()
        main.drainPosted()
        assertEquals(1, events.count { it == "unbind" })
        assertTrue(store.load() is JournalLoadResult.Loaded)
        assertEquals(RecoveryFailureReason.TIMEOUT, coordinator.state.value.failureReason)
    }

    @Test
    fun newSessionGenerationPreventsStaleStopFromUnbindingNewSession() {
        val events = mutableListOf<String>()
        val store = FileSessionRecoveryStore(temp.newFolder("generation"))
        val shell = RecordingShell(events)
        val executor = ManualExecutor()
        val main = ManualMainScheduler()

        val coordinator = DeskRecoveryCoordinator(
            store = store,
            shell = shell,
            mainScheduler = main,
            onUnbindHelper = { events.add("unbind") },
            executor = executor,
        )

        coordinator.startSession(forceDesktop = true, matchInnerDpi = false, innerDpi = 160)
        executor.drainAll()
        main.drainPosted()
        events.clear()

        // Session 1 stops with unbindAfter = true.
        coordinator.stopSession(unbindAfter = true)
        // Before Session 1's recovery/unbind finishes, Session 2 starts!
        coordinator.startSession(forceDesktop = true, matchInnerDpi = false, innerDpi = 160)

        // Timeout from Session 1 must already be cancelled.
        assertEquals(0, main.activeDelayedCount())

        // Even after draining Session 1's recovery, Session 2's apply, and advancing 10s,
        // onUnbindHelper MUST NEVER be called for the new session.
        executor.drainAll()
        main.drainPosted()
        main.advanceBy(10_000L)

        assertFalse(events.contains("unbind"))
        assertTrue(coordinator.isSessionActive)
        assertEquals("1", shell.settings["enable_freeform_support"])
    }

    @Test
    fun helperBinderDeathDuringStopKeepsJournalForRetry() {
        val events = mutableListOf<String>()
        val store = FileSessionRecoveryStore(temp.newFolder("binder_death"))
        val shell = RecordingShell(events)
        val executor = ManualExecutor()
        val main = ManualMainScheduler()

        val coordinator = DeskRecoveryCoordinator(
            store = store,
            shell = shell,
            mainScheduler = main,
            onUnbindHelper = { events.add("unbind") },
            executor = executor,
        )

        coordinator.startSession(forceDesktop = true, matchInnerDpi = true, innerDpi = 160)
        executor.drainAll()
        main.drainPosted()

        // Helper dies before stop runs.
        shell.unavailable = true
        coordinator.onHelperDisconnected()
        coordinator.stopSession(unbindAfter = true)
        executor.drainAll()
        main.drainPosted()

        assertEquals(RecoveryStatus.PENDING_RETRY, coordinator.state.value.status)
        assertEquals(RecoveryFailureReason.HELPER_UNAVAILABLE, coordinator.state.value.failureReason)
        assertTrue(coordinator.state.value.hasPendingRecovery)
        assertTrue(coordinator.state.value.canRetry)
        assertTrue(store.load() is JournalLoadResult.Loaded)

        // Helper comes back and Wave E UI calls retry (recoverPendingIfIdle).
        shell.unavailable = false
        var callbackState: SessionRecoveryState? = null
        val accepted = coordinator.recoverPendingIfIdle(unbindAfter = true) { callbackState = it }
        assertTrue(accepted)
        executor.drainAll()
        main.drainPosted()

        assertEquals(RecoveryStatus.IDLE, callbackState?.status)
        assertFalse(callbackState?.hasPendingRecovery ?: true)
        assertEquals(JournalLoadResult.Empty, store.load())
        assertTrue(shell.settings.isEmpty())
        assertEquals(null, shell.overrideDpi)
    }

    @Test
    fun reconnectAfterProcessDeathRecoversBeforeNewSession() {
        val dir = temp.newFolder("reconnect_before_new")
        val events = mutableListOf<String>()
        val shell = RecordingShell(events).apply {
            settings["force_resizable_activities"] = "0"
            overrideDpi = 360
        }
        val executor = ManualExecutor()
        val main = ManualMainScheduler()

        // Process 1 starts session and crashes without stop.
        val coord1 = DeskRecoveryCoordinator(
            store = FileSessionRecoveryStore(dir),
            shell = shell,
            mainScheduler = main,
            onUnbindHelper = { events.add("unbind1") },
            executor = executor,
        )
        coord1.startSession(forceDesktop = true, matchInnerDpi = true, innerDpi = 160)
        executor.drainAll()
        main.drainPosted()
        assertEquals(160, shell.overrideDpi)

        // Process 2 starts a new session with matchInnerDpi = false; dead session's DPI must be restored first!
        val coord2 = DeskRecoveryCoordinator(
            store = FileSessionRecoveryStore(dir),
            shell = shell,
            mainScheduler = main,
            onUnbindHelper = { events.add("unbind2") },
            executor = executor,
        )
        coord2.startSession(forceDesktop = true, matchInnerDpi = false, innerDpi = 180)
        executor.drainAll()
        main.drainPosted()

        // Old inner DPI (360) was restored before new session applied forceDesktop only.
        assertEquals(360, shell.overrideDpi)
        assertEquals("1", shell.settings["force_resizable_activities"])
        val loaded = FileSessionRecoveryStore(dir).load() as JournalLoadResult.Loaded
        assertEquals(null, loaded.journal.innerDpi)
        assertEquals(SettingValue.ZERO, loaded.journal.forceKeys["force_resizable_activities"]?.original)
    }

    @Test
    fun runningSessionIsNeverUndoneByRetryOrIdleRecovery() {
        val events = mutableListOf<String>()
        val store = FileSessionRecoveryStore(temp.newFolder("active_guard"))
        val shell = RecordingShell(events)
        val executor = ManualExecutor()
        val main = ManualMainScheduler()

        val coordinator = DeskRecoveryCoordinator(
            store = store,
            shell = shell,
            mainScheduler = main,
            onUnbindHelper = { events.add("unbind") },
            executor = executor,
        )

        coordinator.startSession(forceDesktop = true, matchInnerDpi = true, innerDpi = 160)
        executor.drainAll()
        main.drainPosted()
        events.clear()

        assertFalse(coordinator.recoverPendingIfIdle())
        assertEquals(0, executor.pendingCount)
        assertTrue(events.isEmpty())
        assertEquals("1", shell.settings["enable_freeform_support"])
        assertEquals(160, shell.overrideDpi)
    }

    @Test
    fun detachQueuesUnbindAfterPendingRecoveryWithoutDuplicateTimer() {
        val events = mutableListOf<String>()
        val store = FileSessionRecoveryStore(temp.newFolder("detach"))
        val shell = RecordingShell(events)
        val executor = ManualExecutor()
        val main = ManualMainScheduler()

        val coordinator = DeskRecoveryCoordinator(
            store = store,
            shell = shell,
            mainScheduler = main,
            onUnbindHelper = { events.add("unbind") },
            executor = executor,
        )

        coordinator.startSession(forceDesktop = true, matchInnerDpi = false, innerDpi = 160)
        executor.drainAll()
        main.drainPosted()
        events.clear()

        coordinator.detachAndUnbind()
        // Calling detachAndUnbind again for the same generation does not schedule a duplicate timer/unbind.
        coordinator.detachAndUnbind()
        assertEquals(1, main.activeDelayedCount())

        executor.drainAll()
        main.drainPosted()
        assertEquals(1, events.count { it == "unbind" })
        assertEquals("unbind", events.last())
        assertEquals(JournalLoadResult.Empty, store.load())
    }
}
