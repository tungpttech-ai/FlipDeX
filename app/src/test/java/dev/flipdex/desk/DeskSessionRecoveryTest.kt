package dev.flipdex.desk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DeskSessionRecoveryTest {
    @get:Rule
    val temp = TemporaryFolder()

    private class FakeRecoveryShell(
        initialSettings: Map<String, String> = emptyMap(),
        var physicalDpi: Int = 420,
        var overrideDpi: Int? = null,
    ) : RecoveryShell {
        val settings: MutableMap<String, String> = initialSettings.toMutableMap()
        val commands = mutableListOf<String>()
        var permissionDenied = false
        var unavailable = false
        val readOverride = mutableMapOf<String, ShellExecResult>()
        val ignoreWritesForKeys = mutableSetOf<String>()
        var ignoreDensityWrites = false

        override fun exec(command: String): ShellExecResult {
            commands.add(command)
            if (permissionDenied) return ShellExecResult.PermissionDenied
            if (unavailable) return ShellExecResult.Unavailable
            readOverride[command]?.let { return it }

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

    private class InMemoryRecoveryStore : SessionRecoveryStore {
        var journal: SessionRecoveryJournal? = null
        var corrupt = false
        var allowSave = true
        var allowClear = true
        var saveCalls = 0
        var clearCalls = 0

        override fun load(): JournalLoadResult = when {
            corrupt -> JournalLoadResult.Corrupt
            journal == null || journal!!.isEmpty -> JournalLoadResult.Empty
            else -> JournalLoadResult.Loaded(journal!!)
        }

        override fun save(journal: SessionRecoveryJournal): Boolean {
            saveCalls++
            if (!allowSave) return false
            if (journal.isEmpty) return clear()
            this.journal = journal
            return true
        }

        override fun clear(): Boolean {
            clearCalls++
            if (!allowClear) return false
            journal = null
            return true
        }
    }

    @Test
    fun parserAcceptsOnlyStrictSettingValues() {
        assertEquals(SettingValue.NULL, RecoveryParser.parseGlobalSetting("null"))
        assertEquals(SettingValue.ZERO, RecoveryParser.parseGlobalSetting("0"))
        assertEquals(SettingValue.ONE, RecoveryParser.parseGlobalSetting("1\n"))

        // Merged stdout + stderr, unknown values, or empty output must be rejected.
        assertNull(RecoveryParser.parseGlobalSetting(""))
        assertNull(RecoveryParser.parseGlobalSetting("   "))
        assertNull(RecoveryParser.parseGlobalSetting("2"))
        assertNull(RecoveryParser.parseGlobalSetting("true"))
        assertNull(RecoveryParser.parseGlobalSetting("0\nWARNING: linker warning"))
        assertNull(RecoveryParser.parseGlobalSetting("null\nPermission denied"))
        assertNull(RecoveryParser.parseGlobalSetting("1\nERR: failed"))
        assertNull(RecoveryParser.parseGlobalSetting("ERR: DeadObjectException"))
    }

    @Test
    fun parserAcceptsOnlyStrictDensityOutput() {
        assertEquals(
            DensityReading(physical = 420, override = null),
            RecoveryParser.parseDensity("Physical density: 420"),
        )
        assertEquals(
            DensityReading(physical = 420, override = 320),
            RecoveryParser.parseDensity("Physical density: 420\r\nOverride density: 320\r\n"),
        )

        // Merged stderr, missing physical line, extra lines, or out-of-range DPI must fail.
        assertNull(RecoveryParser.parseDensity(""))
        assertNull(RecoveryParser.parseDensity("Override density: 320"))
        assertNull(RecoveryParser.parseDensity("Physical density: 420\nWarning: stderr"))
        assertNull(RecoveryParser.parseDensity("Physical density: 420\nOverride density: 320\nextra"))
        assertNull(RecoveryParser.parseDensity("Physical density: 0"))
        assertNull(RecoveryParser.parseDensity("Physical density: 420\nOverride density: 50"))
        assertNull(RecoveryParser.parseDensity("Physical density: 420\nOverride density: 9999"))
        assertNull(RecoveryParser.parseDensity("ERR: timeout"))
    }

    @Test
    fun commandAllowlistRejectsUnknownKeysAndInvalidDpi() {
        for (key in RecoveryCommands.ALLOWED_FORCE_KEYS) {
            assertEquals("settings get global $key", RecoveryCommands.readGlobalSetting(key))
        }
        assertFalse(RecoveryCommands.isAllowedForceKey("adb_enabled"))
        assertFalse(RecoveryCommands.isAllowedForceKey("enable_freeform_support; rm -rf /"))

        var threwKey = false
        try {
            RecoveryCommands.writeGlobalSetting("evil_key", SettingValue.ONE)
        } catch (_: IllegalArgumentException) {
            threwKey = true
        }
        assertTrue(threwKey)

        var threwDpi = false
        try {
            RecoveryCommands.setDefaultDisplayDensity(10)
        } catch (_: IllegalArgumentException) {
            threwDpi = true
        }
        assertTrue(threwDpi)
    }

    @Test
    fun missingKeysAndCustomZeroAndOneAreRestoredAccurately() {
        val shell = FakeRecoveryShell(
            initialSettings = mapOf(
                "force_resizable_activities" to "0",
                "force_desktop_mode_on_external_displays" to "1",
                // enable_freeform_support and enable_non_resizable_multi_window are missing (null)
            ),
        )
        val store = InMemoryRecoveryStore()
        val engine = SessionRecoveryEngine(store, shell)

        val applyState = engine.applySession(forceDesktop = true, matchInnerDpi = false, innerDpi = 160)
        assertEquals(RecoveryStatus.IDLE, applyState.status)
        assertEquals("1", shell.settings["enable_freeform_support"])
        assertEquals("1", shell.settings["force_resizable_activities"])
        assertEquals("1", shell.settings["force_desktop_mode_on_external_displays"])
        assertEquals("1", shell.settings["enable_non_resizable_multi_window"])

        // Key already set to 1 by user should not be recorded for revert.
        val saved = store.journal!!
        assertEquals(3, saved.forceKeys.size)
        assertEquals(SettingValue.NULL, saved.forceKeys["enable_freeform_support"]?.original)
        assertEquals(SettingValue.ZERO, saved.forceKeys["force_resizable_activities"]?.original)
        assertNull(saved.forceKeys["force_desktop_mode_on_external_displays"])
        assertEquals(SettingValue.NULL, saved.forceKeys["enable_non_resizable_multi_window"]?.original)

        val recoverState = engine.recoverAll()
        assertEquals(RecoveryStatus.IDLE, recoverState.status)
        assertFalse(recoverState.hasPendingRecovery)
        assertNull(store.journal)
        assertNull(shell.settings["enable_freeform_support"])
        assertEquals("0", shell.settings["force_resizable_activities"])
        assertEquals("1", shell.settings["force_desktop_mode_on_external_displays"])
        assertNull(shell.settings["enable_non_resizable_multi_window"])
    }

    @Test
    fun defaultAndOverrideInnerDpiAreRestoredAccurately() {
        // Case 1: default density (no override) -> restored with wm density reset -d 0
        val defaultShell = FakeRecoveryShell(physicalDpi = 420, overrideDpi = null)
        val defaultStore = InMemoryRecoveryStore()
        val defaultEngine = SessionRecoveryEngine(defaultStore, defaultShell)

        defaultEngine.applySession(forceDesktop = false, matchInnerDpi = true, innerDpi = 160)
        assertEquals(160, defaultShell.overrideDpi)
        assertEquals(DensityOriginal.Default, defaultStore.journal?.innerDpi?.original)

        val defaultRecovered = defaultEngine.recoverAll()
        assertEquals(RecoveryStatus.IDLE, defaultRecovered.status)
        assertNull(defaultShell.overrideDpi)
        assertTrue(defaultShell.commands.contains("wm density reset -d 0"))
        assertNull(defaultStore.journal)

        // Case 2: custom override density (360) -> restored with wm density 360 -d 0
        val overrideShell = FakeRecoveryShell(physicalDpi = 420, overrideDpi = 360)
        val overrideStore = InMemoryRecoveryStore()
        val overrideEngine = SessionRecoveryEngine(overrideStore, overrideShell)

        overrideEngine.applySession(forceDesktop = false, matchInnerDpi = true, innerDpi = 160)
        assertEquals(160, overrideShell.overrideDpi)
        assertEquals(DensityOriginal.Override(360), overrideStore.journal?.innerDpi?.original)

        val overrideRecovered = overrideEngine.recoverAll()
        assertEquals(RecoveryStatus.IDLE, overrideRecovered.status)
        assertEquals(360, overrideShell.overrideDpi)
        assertTrue(overrideShell.commands.contains("wm density 360 -d 0"))
        assertNull(overrideStore.journal)
    }

    @Test
    fun externalChangesArePreservedAndNotReverted() {
        val shell = FakeRecoveryShell(
            initialSettings = mapOf("force_resizable_activities" to "0"),
            physicalDpi = 420,
            overrideDpi = null,
        )
        val store = InMemoryRecoveryStore()
        val engine = SessionRecoveryEngine(store, shell)

        engine.applySession(forceDesktop = true, matchInnerDpi = true, innerDpi = 160)
        // Simulate external changes outside FlipDeX.
        shell.settings["force_resizable_activities"] = "0"
        shell.overrideDpi = 380

        shell.commands.clear()
        val recoverState = engine.recoverAll()
        assertEquals(RecoveryStatus.IDLE, recoverState.status)
        assertFalse(recoverState.hasPendingRecovery)
        assertNull(store.journal)

        // Externally modified setting and DPI must remain untouched.
        assertEquals("0", shell.settings["force_resizable_activities"])
        assertEquals(380, shell.overrideDpi)
        assertFalse(shell.commands.contains("wm density reset -d 0"))
        assertFalse(shell.commands.any { it.startsWith("settings put global force_resizable_activities") })
    }

    @Test
    fun repeatedStartDoesNotOverwriteOriginalSnapshot() {
        val shell = FakeRecoveryShell(
            initialSettings = mapOf("force_resizable_activities" to "0"),
            physicalDpi = 420,
            overrideDpi = 360,
        )
        val store = InMemoryRecoveryStore()
        val engine = SessionRecoveryEngine(store, shell)

        engine.applySession(forceDesktop = true, matchInnerDpi = true, innerDpi = 160)
        // Second start while values are already modified by app, with a new DPI.
        engine.applySession(forceDesktop = true, matchInnerDpi = true, innerDpi = 180)

        val saved = store.journal!!
        assertEquals(SettingValue.ZERO, saved.forceKeys["force_resizable_activities"]?.original)
        assertEquals(SettingValue.NULL, saved.forceKeys["enable_freeform_support"]?.original)
        assertEquals(DensityOriginal.Override(360), saved.innerDpi?.original)
        assertEquals(180, saved.innerDpi?.appliedDpi)

        val recoverState = engine.recoverAll()
        assertEquals(RecoveryStatus.IDLE, recoverState.status)
        assertEquals("0", shell.settings["force_resizable_activities"])
        assertNull(shell.settings["enable_freeform_support"])
        assertEquals(360, shell.overrideDpi)
    }

    @Test
    fun repeatedStopIsIdempotent() {
        val shell = FakeRecoveryShell()
        val store = InMemoryRecoveryStore()
        val engine = SessionRecoveryEngine(store, shell)

        engine.applySession(forceDesktop = true, matchInnerDpi = true, innerDpi = 160)
        assertEquals(RecoveryStatus.IDLE, engine.recoverAll().status)
        shell.commands.clear()

        val secondStop = engine.recoverAll()
        assertEquals(RecoveryStatus.IDLE, secondStop.status)
        assertTrue(shell.commands.isEmpty())
    }

    @Test
    fun permissionLostMidSessionKeepsJournalAndSucceedsOnRetry() {
        val shell = FakeRecoveryShell()
        val store = InMemoryRecoveryStore()
        val engine = SessionRecoveryEngine(store, shell)

        engine.applySession(forceDesktop = true, matchInnerDpi = true, innerDpi = 160)
        shell.permissionDenied = true

        val failedRecover = engine.recoverAll()
        assertEquals(RecoveryStatus.PENDING_RETRY, failedRecover.status)
        assertEquals(RecoveryFailureReason.PERMISSION_LOST, failedRecover.failureReason)
        assertTrue(failedRecover.hasPendingRecovery)
        assertTrue(failedRecover.canRetry)
        assertEquals(5, store.journal?.itemCount)

        // Restore permission and retry.
        shell.permissionDenied = false
        val retried = engine.recoverAll()
        assertEquals(RecoveryStatus.IDLE, retried.status)
        assertFalse(retried.hasPendingRecovery)
        assertNull(store.journal)
        assertNull(shell.overrideDpi)
        assertTrue(shell.settings.isEmpty())
    }

    @Test
    fun processDeathPersistsJournalAndNewEngineRecovers() {
        val dir = temp.newFolder("recovery_death")
        val shell = FakeRecoveryShell(
            initialSettings = mapOf("enable_freeform_support" to "0"),
            physicalDpi = 420,
            overrideDpi = 300,
        )

        val engineBeforeCrash = SessionRecoveryEngine(FileSessionRecoveryStore(dir), shell)
        engineBeforeCrash.applySession(forceDesktop = true, matchInnerDpi = true, innerDpi = 160)
        assertEquals("1", shell.settings["enable_freeform_support"])
        assertEquals(160, shell.overrideDpi)

        // Simulate process death: brand new store & engine reading from noBackupFilesDir.
        val engineAfterRestart = SessionRecoveryEngine(FileSessionRecoveryStore(dir), shell)
        val inspected = engineAfterRestart.inspectState()
        assertTrue(inspected.hasPendingRecovery)
        assertEquals(RecoveryStatus.PENDING_RETRY, inspected.status)
        assertTrue(inspected.canRetry)

        val recovered = engineAfterRestart.recoverAll()
        assertEquals(RecoveryStatus.IDLE, recovered.status)
        assertFalse(recovered.hasPendingRecovery)
        assertEquals("0", shell.settings["enable_freeform_support"])
        assertEquals(300, shell.overrideDpi)
        assertEquals(JournalLoadResult.Empty, FileSessionRecoveryStore(dir).load())
    }

    @Test
    fun corruptJournalIsDetectedAndNotSilentlyDeleted() {
        val dir = temp.newFolder("recovery_corrupt")
        val journalFile = File(dir, "session_recovery_journal.json")
        journalFile.writeText("{not-valid-json")

        val store = FileSessionRecoveryStore(dir)
        assertEquals(JournalLoadResult.Corrupt, store.load())

        val shell = FakeRecoveryShell()
        val engine = SessionRecoveryEngine(store, shell)
        val recoverState = engine.recoverAll()
        assertEquals(RecoveryStatus.FAILED, recoverState.status)
        assertEquals(RecoveryFailureReason.JOURNAL_CORRUPT, recoverState.failureReason)
        assertTrue(recoverState.hasPendingRecovery)
        assertFalse(recoverState.canRetry)
        // Corrupt journal file is preserved, not silently deleted.
        assertTrue(journalFile.exists())
        assertTrue(shell.commands.isEmpty())

        // Unknown key in JSON is also rejected as corrupt.
        journalFile.writeText("""{"version":1,"forceKeys":{"evil_key":{"original":"null","applied":"1"}}}""")
        assertEquals(JournalLoadResult.Corrupt, store.load())
    }

    @Test
    fun journalSaveFailureSkipsAllSystemWrites() {
        val shell = FakeRecoveryShell()
        val store = InMemoryRecoveryStore().apply { allowSave = false }
        val engine = SessionRecoveryEngine(store, shell)

        val state = engine.applySession(forceDesktop = true, matchInnerDpi = true, innerDpi = 160)
        assertEquals(RecoveryStatus.FAILED, state.status)
        assertEquals(RecoveryFailureReason.JOURNAL_SAVE_FAILED, state.failureReason)
        assertTrue(shell.settings.isEmpty())
        assertNull(shell.overrideDpi)
        assertFalse(shell.commands.any { it.startsWith("settings put") })
        assertFalse(shell.commands.any { it.startsWith("wm density 160") })
    }

    @Test
    fun readErrorSkipsModifyingThatKeyOrDensity() {
        val shell = FakeRecoveryShell()
        shell.readOverride["settings get global enable_freeform_support"] =
            ShellExecResult.Output("0\nPermission warning on stderr")
        shell.readOverride["wm density -d 0"] =
            ShellExecResult.Output("Physical density: 420\nstderr noise")

        val store = InMemoryRecoveryStore()
        val engine = SessionRecoveryEngine(store, shell)

        val state = engine.applySession(forceDesktop = true, matchInnerDpi = true, innerDpi = 160)
        assertEquals(RecoveryFailureReason.SHELL_ERROR, state.failureReason)
        assertNull(shell.settings["enable_freeform_support"])
        assertNull(shell.overrideDpi)
        assertFalse(shell.commands.contains("settings put global enable_freeform_support 1"))
        assertFalse(shell.commands.contains("wm density 160 -d 0"))
        // Other healthy keys were still safely applied and journaled.
        assertEquals("1", shell.settings["force_resizable_activities"])
        assertEquals(3, store.journal?.forceKeys?.size)
        assertNull(store.journal?.innerDpi)
    }

    @Test
    fun verificationFailureKeepsUnrestoredEntryInJournal() {
        val shell = FakeRecoveryShell()
        val store = InMemoryRecoveryStore()
        val engine = SessionRecoveryEngine(store, shell)

        engine.applySession(forceDesktop = true, matchInnerDpi = true, innerDpi = 160)
        shell.ignoreWritesForKeys.add("enable_freeform_support")

        val recoverState = engine.recoverAll()
        assertEquals(RecoveryStatus.PENDING_RETRY, recoverState.status)
        assertEquals(RecoveryFailureReason.VERIFICATION_FAILED, recoverState.failureReason)
        assertTrue(recoverState.hasPendingRecovery)
        assertEquals(1, recoverState.pendingItemsCount)
        assertTrue(recoverState.canRetry)
        // Only the failed entry remains in the journal; the other 4 were restored and removed.
        assertEquals(setOf("enable_freeform_support"), store.journal?.forceKeys?.keys)
        assertNull(store.journal?.innerDpi)
    }

    @Test
    fun resetInnerDpiOnlyRestoresDensityAndPreservesPendingForceKeysJournal() {
        val shell = FakeRecoveryShell(physicalDpi = 420, overrideDpi = 360)
        val store = InMemoryRecoveryStore()
        val engine = SessionRecoveryEngine(store, shell)

        engine.applySession(forceDesktop = true, matchInnerDpi = true, innerDpi = 160)
        assertEquals(160, shell.overrideDpi)
        assertEquals(5, store.journal?.itemCount)

        // Turning off matchInnerDpi restores only innerDpi and keeps FORCE_KEYS journal pending.
        val resetState = engine.recoverInnerDpiOnly()
        assertEquals(360, shell.overrideDpi)
        assertTrue(resetState.hasPendingRecovery)
        assertEquals(4, resetState.pendingItemsCount)
        assertNull(store.journal?.innerDpi)
        assertEquals(4, store.journal?.forceKeys?.size)
        assertEquals("1", shell.settings["enable_freeform_support"])
    }

    @Test
    fun fileStoreAtomicWriteLeavesNoTempFileAndRoundTrips() {
        val dir = temp.newFolder("atomic_store")
        val store = FileSessionRecoveryStore(dir)
        val journal = SessionRecoveryJournal(
            forceKeys = mapOf(
                "enable_freeform_support" to ForceKeyJournalEntry(SettingValue.NULL, SettingValue.ONE),
                "force_resizable_activities" to ForceKeyJournalEntry(SettingValue.ZERO, SettingValue.ONE),
            ),
            innerDpi = InnerDpiJournalEntry(DensityOriginal.Override(380), 160),
        )

        assertTrue(store.save(journal))
        assertFalse(File(dir, "session_recovery_journal.json.tmp").exists())
        assertTrue(File(dir, "session_recovery_journal.json").exists())

        val loaded = store.load()
        assertEquals(JournalLoadResult.Loaded(journal), loaded)

        assertTrue(store.clear())
        assertEquals(JournalLoadResult.Empty, store.load())
    }
}
