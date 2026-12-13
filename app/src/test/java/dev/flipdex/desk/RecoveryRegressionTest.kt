package dev.flipdex.desk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.util.concurrent.Executor

class RecoveryRegressionTest {
    @get:Rule
    val temp = TemporaryFolder()

    private class ManualExecutor : Executor {
        private val queue = ArrayDeque<Runnable>()

        override fun execute(command: Runnable) {
            queue.addLast(command)
        }

        fun drainAll() {
            while (queue.isNotEmpty()) {
                queue.removeFirst().run()
            }
        }
    }

    private class ManualMainScheduler : RecoveryMainScheduler {
        private val immediate = ArrayDeque<() -> Unit>()

        override fun post(action: () -> Unit) {
            immediate.addLast(action)
        }

        override fun postDelayed(delayMs: Long, action: () -> Unit): RecoveryCancellable {
            return RecoveryCancellable {}
        }

        fun drainPosted() {
            while (immediate.isNotEmpty()) {
                immediate.removeFirst().invoke()
            }
        }
    }

    private class FakeShell(
        initialSettings: Map<String, String> = emptyMap(),
        var physicalDpi: Int = 420,
        var overrideDpi: Int? = null,
    ) : RecoveryShell {
        val settings: MutableMap<String, String> = initialSettings.toMutableMap()
        val commands = mutableListOf<String>()
        var unavailable = false
        var permissionDenied = false
        var ignoreDensityWrites = false
        val ignoreWritesForKeys = mutableSetOf<String>()

        override fun exec(command: String): ShellExecResult {
            commands.add(command)
            if (permissionDenied) return ShellExecResult.PermissionDenied
            if (unavailable) return ShellExecResult.Unavailable
            return when {
                command.startsWith("settings get global ") -> {
                    val key = command.removePrefix("settings get global ")
                    ShellExecResult.Output(settings[key] ?: "null")
                }
                command.startsWith("settings put global ") -> {
                    val parts = command.removePrefix("settings put global ").split(' ')
                    val key = parts[0]
                    val value = parts[1]
                    if (key !in ignoreWritesForKeys) {
                        settings[key] = value
                    }
                    ShellExecResult.Output("")
                }
                command.startsWith("settings delete global ") -> {
                    val key = command.removePrefix("settings delete global ")
                    if (key !in ignoreWritesForKeys) {
                        settings.remove(key)
                    }
                    ShellExecResult.Output("")
                }
                command == "wm density -d 0" -> {
                    val text = buildString {
                        append("Physical density: ").append(physicalDpi)
                        overrideDpi?.let { append("\nOverride density: ").append(it) }
                    }
                    ShellExecResult.Output(text)
                }
                command == "wm density reset -d 0" -> {
                    if (!ignoreDensityWrites) {
                        overrideDpi = null
                    }
                    ShellExecResult.Output("")
                }
                command.startsWith("wm density ") && command.endsWith(" -d 0") -> {
                    val dpi = command.removePrefix("wm density ").removeSuffix(" -d 0").toInt()
                    if (!ignoreDensityWrites) {
                        overrideDpi = dpi
                    }
                    ShellExecResult.Output("")
                }
                else -> ShellExecResult.Error
            }
        }
    }

    private class InMemoryStore : SessionRecoveryStore {
        var journal: SessionRecoveryJournal? = null
        var corrupt = false
        var allowSave = true
        var allowClear = true

        override fun load(): JournalLoadResult = when {
            corrupt -> JournalLoadResult.Corrupt
            journal == null || journal!!.isEmpty -> JournalLoadResult.Empty
            else -> JournalLoadResult.Loaded(journal!!)
        }

        override fun save(journal: SessionRecoveryJournal): Boolean {
            if (!allowSave) return false
            if (journal.isEmpty) return clear()
            this.journal = journal
            return true
        }

        override fun clear(): Boolean {
            if (!allowClear) return false
            journal = null
            return true
        }
    }

    @Test
    fun startSessionAbortsNewWritesWhenPreStartRecoveryFails() {
        val dir = temp.newFolder("stale_failed_recovery")
        val store = FileSessionRecoveryStore(dir)
        val staleJournal = SessionRecoveryJournal(
            forceKeys = mapOf(
                "force_resizable_activities" to ForceKeyJournalEntry(
                    original = SettingValue.ZERO,
                    applied = SettingValue.ONE,
                ),
            ),
            innerDpi = InnerDpiJournalEntry(
                original = DensityOriginal.Override(360),
                appliedDpi = 160,
            ),
        )
        assertTrue(store.save(staleJournal))

        val shell = FakeShell(
            initialSettings = mapOf("force_resizable_activities" to "1"),
            physicalDpi = 420,
            overrideDpi = 160,
        ).apply {
            ignoreDensityWrites = true
        }
        val executor = ManualExecutor()
        val main = ManualMainScheduler()
        val coordinator = DeskRecoveryCoordinator(
            store = store,
            shell = shell,
            mainScheduler = main,
            onUnbindHelper = {},
            executor = executor,
        )

        var completedState: SessionRecoveryState? = null
        coordinator.startSession(forceDesktop = true, matchInnerDpi = true, innerDpi = 180) {
            completedState = it
        }
        executor.drainAll()
        main.drainPosted()

        // Recovery failed on innerDpi, so new session writes must be aborted.
        assertEquals(RecoveryStatus.PENDING_RETRY, completedState?.status)
        assertEquals(RecoveryFailureReason.VERIFICATION_FAILED, completedState?.failureReason)
        assertTrue(completedState?.hasPendingRecovery == true)
        assertFalse(completedState?.canRetry ?: true)
        assertFalse(shell.commands.any { it == "wm density 180 -d 0" })
        assertFalse(shell.commands.any { it.startsWith("settings put global enable_freeform_support") })
        assertEquals(160, shell.overrideDpi)
        val remaining = (store.load() as JournalLoadResult.Loaded).journal
        assertEquals(InnerDpiJournalEntry(DensityOriginal.Override(360), 160), remaining.innerDpi)

        // Even a second startSession while still active must not apply on the unrecovered stale journal.
        shell.commands.clear()
        coordinator.startSession(forceDesktop = true, matchInnerDpi = true, innerDpi = 200)
        executor.drainAll()
        main.drainPosted()
        assertFalse(shell.commands.any { it == "wm density 200 -d 0" })
        assertFalse(shell.commands.any { it.startsWith("settings put global enable_freeform_support") })

        // Once density writes work again, pre-start recovery completes and new session applies cleanly.
        shell.ignoreDensityWrites = false
        shell.commands.clear()
        coordinator.startSession(forceDesktop = true, matchInnerDpi = true, innerDpi = 200)
        executor.drainAll()
        main.drainPosted()

        assertEquals(RecoveryStatus.IDLE, coordinator.state.value.status)
        assertEquals(200, shell.overrideDpi)
        assertEquals("1", shell.settings["enable_freeform_support"])
        val afterStart = (store.load() as JournalLoadResult.Loaded).journal
        assertEquals(InnerDpiJournalEntry(DensityOriginal.Override(360), 200), afterStart.innerDpi)
    }

    @Test
    fun startSessionAbortsNewWritesWhenJournalIsCorrupt() {
        val dir = temp.newFolder("corrupt_before_start")
        val journalFile = File(dir, "session_recovery_journal.json")
        journalFile.writeText("{corrupt-json")

        val store = FileSessionRecoveryStore(dir)
        val shell = FakeShell(physicalDpi = 420, overrideDpi = 360)
        val executor = ManualExecutor()
        val main = ManualMainScheduler()
        val coordinator = DeskRecoveryCoordinator(
            store = store,
            shell = shell,
            mainScheduler = main,
            onUnbindHelper = {},
            executor = executor,
        )

        var completedState: SessionRecoveryState? = null
        coordinator.startSession(forceDesktop = true, matchInnerDpi = true, innerDpi = 180) {
            completedState = it
        }
        executor.drainAll()
        main.drainPosted()

        assertEquals(RecoveryStatus.FAILED, completedState?.status)
        assertEquals(RecoveryFailureReason.JOURNAL_CORRUPT, completedState?.failureReason)
        assertTrue(completedState?.hasPendingRecovery == true)
        assertFalse(completedState?.canRetry ?: true)
        assertTrue(shell.commands.isEmpty())
        assertTrue(journalFile.exists())
        assertEquals(360, shell.overrideDpi)
    }

    @Test
    fun repeatedStartWithActiveJournalPreservesExternallyChangedKeyAndDpi() {
        val shell = FakeShell(
            initialSettings = mapOf("force_resizable_activities" to "0"),
            physicalDpi = 420,
            overrideDpi = 360,
        )
        val store = InMemoryStore()
        val engine = SessionRecoveryEngine(store, shell)

        engine.applySession(forceDesktop = true, matchInnerDpi = true, innerDpi = 160)
        assertEquals("1", shell.settings["force_resizable_activities"])
        assertEquals("1", shell.settings["enable_freeform_support"])
        assertEquals(160, shell.overrideDpi)

        // External actor changes one force key and the display density.
        shell.settings["force_resizable_activities"] = "0"
        shell.settings.remove("enable_freeform_support")
        shell.overrideDpi = 380
        shell.commands.clear()

        // Repeated start with active journal must preserve external changes.
        val repeatState = engine.applySession(forceDesktop = true, matchInnerDpi = true, innerDpi = 180)
        assertEquals(RecoveryStatus.IDLE, repeatState.status)
        assertEquals("0", shell.settings["force_resizable_activities"])
        assertNull(shell.settings["enable_freeform_support"])
        assertEquals(380, shell.overrideDpi)
        assertFalse(shell.commands.contains("settings put global force_resizable_activities 1"))
        assertFalse(shell.commands.contains("settings put global enable_freeform_support 1"))
        assertFalse(shell.commands.contains("wm density 180 -d 0"))
        assertFalse(shell.commands.contains("wm density 360 -d 0"))
        assertEquals(160, store.journal?.innerDpi?.appliedDpi)

        // Final recovery preserves externally changed key/DPI and restores untouched keys.
        val recovered = engine.recoverAll()
        assertEquals(RecoveryStatus.IDLE, recovered.status)
        assertNull(store.journal)
        assertEquals("0", shell.settings["force_resizable_activities"])
        assertNull(shell.settings["enable_freeform_support"])
        assertNull(shell.settings["force_desktop_mode_on_external_displays"])
        assertNull(shell.settings["enable_non_resizable_multi_window"])
        assertEquals(380, shell.overrideDpi)
    }

    @Test
    fun repeatedStartNeverReplacesPriorAppliedDpiUntilOriginalRestored() {
        val shell = FakeShell(physicalDpi = 420, overrideDpi = 360)
        val store = InMemoryStore()
        val engine = SessionRecoveryEngine(store, shell)

        engine.applySession(forceDesktop = false, matchInnerDpi = true, innerDpi = 160)
        assertEquals(160, shell.overrideDpi)
        assertEquals(InnerDpiJournalEntry(DensityOriginal.Override(360), 160), store.journal?.innerDpi)

        // Restoring original DPI (360) fails -> must NOT replace appliedDpi=160 or apply 180.
        shell.ignoreDensityWrites = true
        shell.commands.clear()
        val failedRepeat = engine.applySession(forceDesktop = false, matchInnerDpi = true, innerDpi = 180)
        assertEquals(RecoveryStatus.PENDING_RETRY, failedRepeat.status)
        assertEquals(RecoveryFailureReason.VERIFICATION_FAILED, failedRepeat.failureReason)
        assertEquals(160, shell.overrideDpi)
        assertFalse(shell.commands.contains("wm density 180 -d 0"))
        assertEquals(InnerDpiJournalEntry(DensityOriginal.Override(360), 160), store.journal?.innerDpi)

        // Because appliedDpi remained 160, later recoverAll restores original 360 cleanly.
        shell.ignoreDensityWrites = false
        val recovered = engine.recoverAll()
        assertEquals(RecoveryStatus.IDLE, recovered.status)
        assertEquals(360, shell.overrideDpi)
        assertNull(store.journal)
    }

    @Test
    fun repeatedStartWithNewDpiRestoresOriginalBeforeApplyingNewDpi() {
        val shell = FakeShell(physicalDpi = 420, overrideDpi = 360)
        val store = InMemoryStore()
        val engine = SessionRecoveryEngine(store, shell)

        engine.applySession(forceDesktop = false, matchInnerDpi = true, innerDpi = 160)
        shell.commands.clear()

        val state = engine.applySession(forceDesktop = false, matchInnerDpi = true, innerDpi = 180)
        assertEquals(RecoveryStatus.IDLE, state.status)
        val restoreIdx = shell.commands.indexOf("wm density 360 -d 0")
        val applyIdx = shell.commands.indexOf("wm density 180 -d 0")
        assertTrue(restoreIdx >= 0)
        assertTrue(applyIdx > restoreIdx)
        assertEquals(180, shell.overrideDpi)
        assertEquals(InnerDpiJournalEntry(DensityOriginal.Override(360), 180), store.journal?.innerDpi)

        // Requesting the original DPI on a repeated start restores original and clears innerDpi entry.
        shell.commands.clear()
        val matchOrigState = engine.applySession(forceDesktop = false, matchInnerDpi = true, innerDpi = 360)
        assertEquals(RecoveryStatus.IDLE, matchOrigState.status)
        assertEquals(360, shell.overrideDpi)
        assertNull(store.journal)
    }

    @Test
    fun fileStoreFailsClosedWhenAtomicMoveUnsupported() {
        val dir1 = temp.newFolder("atomic_unsupported_op")
        val storeUnsupported = FileSessionRecoveryStore(dir1) { _, _ ->
            throw UnsupportedOperationException("ATOMIC_MOVE not supported")
        }
        val journal = SessionRecoveryJournal(
            forceKeys = mapOf(
                "enable_freeform_support" to ForceKeyJournalEntry(SettingValue.NULL, SettingValue.ONE),
            ),
            innerDpi = InnerDpiJournalEntry(DensityOriginal.Default, 160),
        )

        assertFalse(storeUnsupported.save(journal))
        assertFalse(File(dir1, "session_recovery_journal.json").exists())
        assertFalse(File(dir1, "session_recovery_journal.json.tmp").exists())

        val shell = FakeShell(physicalDpi = 420, overrideDpi = null)
        val engine = SessionRecoveryEngine(storeUnsupported, shell)
        val applyState = engine.applySession(forceDesktop = true, matchInnerDpi = true, innerDpi = 160)
        assertEquals(RecoveryStatus.FAILED, applyState.status)
        assertEquals(RecoveryFailureReason.JOURNAL_SAVE_FAILED, applyState.failureReason)
        assertTrue(shell.settings.isEmpty())
        assertNull(shell.overrideDpi)
        assertFalse(shell.commands.any { it.startsWith("settings put") })
        assertFalse(shell.commands.any { it.startsWith("wm density 160") })

        // AtomicMoveNotSupportedException must also fail closed and leave any prior journal intact.
        val dir2 = temp.newFolder("atomic_not_supported_ex")
        val seedStore = FileSessionRecoveryStore(dir2)
        val priorJournal = SessionRecoveryJournal(
            innerDpi = InnerDpiJournalEntry(DensityOriginal.Override(360), 160),
        )
        assertTrue(seedStore.save(priorJournal))

        val storeAtomicEx = FileSessionRecoveryStore(dir2) { src, dst ->
            throw AtomicMoveNotSupportedException(src.path, dst.path, "atomic move unsupported")
        }
        assertFalse(storeAtomicEx.save(journal))
        assertFalse(File(dir2, "session_recovery_journal.json.tmp").exists())
        assertEquals(JournalLoadResult.Loaded(priorJournal), storeAtomicEx.load())
    }
}
