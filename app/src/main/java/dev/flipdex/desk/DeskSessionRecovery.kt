package dev.flipdex.desk

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption

enum class RecoveryStatus {
    IDLE,
    APPLYING,
    RECOVERING,
    PENDING_RETRY,
    FAILED,
}

enum class RecoveryFailureReason {
    NONE,
    JOURNAL_SAVE_FAILED,
    JOURNAL_CORRUPT,
    HELPER_UNAVAILABLE,
    PERMISSION_LOST,
    SHELL_ERROR,
    VERIFICATION_FAILED,
    TIMEOUT,
}

data class SessionRecoveryState(
    val status: RecoveryStatus = RecoveryStatus.IDLE,
    val hasPendingRecovery: Boolean = false,
    val pendingItemsCount: Int = 0,
    val failureReason: RecoveryFailureReason = RecoveryFailureReason.NONE,
    val lastErrorMessage: String? = null,
    val canRetry: Boolean = false,
)

enum class SettingValue(val raw: String) {
    NULL("null"),
    ZERO("0"),
    ONE("1");

    companion object {
        fun fromRaw(raw: String): SettingValue? = when (raw) {
            "null" -> NULL
            "0" -> ZERO
            "1" -> ONE
            else -> null
        }
    }
}

sealed class DensityOriginal {
    data object Default : DensityOriginal()
    data class Override(val dpi: Int) : DensityOriginal()
}

data class DensityReading(
    val physical: Int,
    val override: Int?,
)

data class ForceKeyJournalEntry(
    val original: SettingValue,
    val applied: SettingValue,
)

data class InnerDpiJournalEntry(
    val original: DensityOriginal,
    val appliedDpi: Int,
)

data class SessionRecoveryJournal(
    val forceKeys: Map<String, ForceKeyJournalEntry> = emptyMap(),
    val innerDpi: InnerDpiJournalEntry? = null,
) {
    val isEmpty: Boolean
        get() = forceKeys.isEmpty() && innerDpi == null

    val itemCount: Int
        get() = forceKeys.size + if (innerDpi != null) 1 else 0
}

sealed class JournalLoadResult {
    data object Empty : JournalLoadResult()
    data class Loaded(val journal: SessionRecoveryJournal) : JournalLoadResult()
    data object Corrupt : JournalLoadResult()
}

interface SessionRecoveryStore {
    fun load(): JournalLoadResult
    fun save(journal: SessionRecoveryJournal): Boolean
    fun clear(): Boolean
}

sealed class ShellExecResult {
    data class Output(val text: String) : ShellExecResult()
    data object Unavailable : ShellExecResult()
    data object PermissionDenied : ShellExecResult()
    data object Error : ShellExecResult()
}

fun interface RecoveryShell {
    fun exec(command: String): ShellExecResult
}

internal object RecoveryCommands {
    const val DEFAULT_DISPLAY_ID = 0
    const val MIN_VALID_DPI = 72
    const val MAX_VALID_DPI = 1000

    val ALLOWED_FORCE_KEYS: List<String> = listOf(
        "enable_freeform_support",
        "force_resizable_activities",
        "force_desktop_mode_on_external_displays",
        "enable_non_resizable_multi_window",
    )

    private val allowedForceKeySet: Set<String> = ALLOWED_FORCE_KEYS.toSet()

    fun isAllowedForceKey(key: String): Boolean = key in allowedForceKeySet

    fun isValidDpi(dpi: Int): Boolean = dpi in MIN_VALID_DPI..MAX_VALID_DPI

    fun readGlobalSetting(key: String): String {
        require(isAllowedForceKey(key)) { "Unsupported global setting key" }
        return "settings get global $key"
    }

    fun writeGlobalSetting(key: String, value: SettingValue): String {
        require(isAllowedForceKey(key)) { "Unsupported global setting key" }
        return when (value) {
            SettingValue.NULL -> "settings delete global $key"
            SettingValue.ZERO -> "settings put global $key 0"
            SettingValue.ONE -> "settings put global $key 1"
        }
    }

    fun readDefaultDisplayDensity(): String = "wm density -d $DEFAULT_DISPLAY_ID"

    fun setDefaultDisplayDensity(dpi: Int): String {
        require(isValidDpi(dpi)) { "Invalid density value" }
        return "wm density $dpi -d $DEFAULT_DISPLAY_ID"
    }

    fun resetDefaultDisplayDensity(): String = "wm density reset -d $DEFAULT_DISPLAY_ID"
}

/**
 * Strict full-output parser for DeskService.execShell, which merges stdout and stderr.
 * Any unexpected line, warning, error suffix, or missing field is rejected as invalid (null).
 */
internal object RecoveryParser {
    private val PHYSICAL_LINE = Regex("^Physical density: (\\d+)$")
    private val OVERRIDE_LINE = Regex("^Override density: (\\d+)$")

    fun parseGlobalSetting(output: String): SettingValue? {
        val normalized = output.replace("\r\n", "\n").trim()
        if (normalized.contains('\n')) return null
        return SettingValue.fromRaw(normalized)
    }

    fun parseDensity(output: String): DensityReading? {
        val normalized = output.replace("\r\n", "\n").trim()
        if (normalized.isEmpty()) return null
        val lines = normalized.split('\n')
        if (lines.size !in 1..2) return null

        val physicalMatch = PHYSICAL_LINE.matchEntire(lines[0]) ?: return null
        val physical = physicalMatch.groupValues[1].toIntOrNull() ?: return null
        if (!RecoveryCommands.isValidDpi(physical)) return null

        val override = if (lines.size == 2) {
            val overrideMatch = OVERRIDE_LINE.matchEntire(lines[1]) ?: return null
            val parsedOverride = overrideMatch.groupValues[1].toIntOrNull() ?: return null
            if (!RecoveryCommands.isValidDpi(parsedOverride)) return null
            parsedOverride
        } else {
            null
        }

        return DensityReading(physical = physical, override = override)
    }
}

class FileSessionRecoveryStore internal constructor(
    private val dir: File,
    private val atomicMover: (File, File) -> Unit,
) : SessionRecoveryStore {
    constructor(dir: File) : this(dir, { src, dst -> defaultAtomicMove(src, dst) })

    private val journalFile = File(dir, JOURNAL_FILE_NAME)
    private val tempFile = File(dir, "$JOURNAL_FILE_NAME.tmp")

    @Synchronized
    override fun load(): JournalLoadResult {
        if (!journalFile.exists()) return JournalLoadResult.Empty
        if (!journalFile.isFile) return JournalLoadResult.Corrupt
        return runCatching {
            val raw = journalFile.readText(StandardCharsets.UTF_8)
            val root = JSONObject(raw)
            if (root.optInt("version", -1) != JOURNAL_VERSION) {
                return@runCatching JournalLoadResult.Corrupt
            }

            val forceKeys = linkedMapOf<String, ForceKeyJournalEntry>()
            if (root.has("forceKeys") && !root.isNull("forceKeys")) {
                val obj = root.optJSONObject("forceKeys") ?: return@runCatching JournalLoadResult.Corrupt
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (!RecoveryCommands.isAllowedForceKey(key)) {
                        return@runCatching JournalLoadResult.Corrupt
                    }
                    val item = obj.optJSONObject(key) ?: return@runCatching JournalLoadResult.Corrupt
                    val originalRaw = item.optString("original", "")
                    val appliedRaw = item.optString("applied", "")
                    val original = SettingValue.fromRaw(originalRaw)
                        ?: return@runCatching JournalLoadResult.Corrupt
                    val applied = SettingValue.fromRaw(appliedRaw)
                        ?.takeIf { it != SettingValue.NULL }
                        ?: return@runCatching JournalLoadResult.Corrupt
                    forceKeys[key] = ForceKeyJournalEntry(original = original, applied = applied)
                }
            }

            val innerDpi = if (root.has("innerDpi") && !root.isNull("innerDpi")) {
                val item = root.optJSONObject("innerDpi") ?: return@runCatching JournalLoadResult.Corrupt
                val originalType = item.optString("originalType", "")
                val original = when (originalType) {
                    "default" -> DensityOriginal.Default
                    "override" -> {
                        if (!item.has("originalDpi")) return@runCatching JournalLoadResult.Corrupt
                        val origDpi = item.optInt("originalDpi", -1)
                        if (!RecoveryCommands.isValidDpi(origDpi)) return@runCatching JournalLoadResult.Corrupt
                        DensityOriginal.Override(origDpi)
                    }
                    else -> return@runCatching JournalLoadResult.Corrupt
                }
                if (!item.has("appliedDpi")) return@runCatching JournalLoadResult.Corrupt
                val appliedDpi = item.optInt("appliedDpi", -1)
                if (!RecoveryCommands.isValidDpi(appliedDpi)) return@runCatching JournalLoadResult.Corrupt
                InnerDpiJournalEntry(original = original, appliedDpi = appliedDpi)
            } else {
                null
            }

            val journal = SessionRecoveryJournal(forceKeys = forceKeys, innerDpi = innerDpi)
            if (journal.isEmpty) JournalLoadResult.Empty else JournalLoadResult.Loaded(journal)
        }.getOrElse {
            JournalLoadResult.Corrupt
        }
    }

    @Synchronized
    override fun save(journal: SessionRecoveryJournal): Boolean {
        if (journal.isEmpty) return clear()
        return runCatching {
            if (!dir.exists() && !dir.mkdirs()) return@runCatching false

            val root = JSONObject().put("version", JOURNAL_VERSION)
            if (journal.forceKeys.isNotEmpty()) {
                val forceObj = JSONObject()
                journal.forceKeys.forEach { (key, entry) ->
                    if (!RecoveryCommands.isAllowedForceKey(key)) return@runCatching false
                    forceObj.put(
                        key,
                        JSONObject()
                            .put("original", entry.original.raw)
                            .put("applied", entry.applied.raw),
                    )
                }
                root.put("forceKeys", forceObj)
            }
            journal.innerDpi?.let { entry ->
                if (!RecoveryCommands.isValidDpi(entry.appliedDpi)) return@runCatching false
                val dpiObj = JSONObject().put("appliedDpi", entry.appliedDpi)
                when (val orig = entry.original) {
                    DensityOriginal.Default -> dpiObj.put("originalType", "default")
                    is DensityOriginal.Override -> {
                        if (!RecoveryCommands.isValidDpi(orig.dpi)) return@runCatching false
                        dpiObj.put("originalType", "override").put("originalDpi", orig.dpi)
                    }
                }
                root.put("innerDpi", dpiObj)
            }

            val bytes = root.toString().toByteArray(StandardCharsets.UTF_8)
            FileOutputStream(tempFile).use { fos ->
                fos.write(bytes)
                fos.flush()
                fos.fd.sync()
            }
            moveAtomically(tempFile, journalFile)
            true
        }.getOrElse {
            runCatching { if (tempFile.exists()) tempFile.delete() }
            false
        }
    }

    @Synchronized
    override fun clear(): Boolean {
        return runCatching {
            if (tempFile.exists()) tempFile.delete()
            !journalFile.exists() || journalFile.delete()
        }.getOrDefault(false)
    }

    private fun moveAtomically(src: File, dst: File) {
        atomicMover(src, dst)
    }

    private companion object {
        const val JOURNAL_FILE_NAME = "session_recovery_journal.json"
        const val JOURNAL_VERSION = 1

        fun defaultAtomicMove(src: File, dst: File) {
            Files.move(
                src.toPath(),
                dst.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }
}

internal class SessionRecoveryEngine(
    private val store: SessionRecoveryStore,
    private val shell: RecoveryShell,
) {
    fun inspectState(): SessionRecoveryState {
        return when (val loaded = store.load()) {
            JournalLoadResult.Empty -> SessionRecoveryState()
            JournalLoadResult.Corrupt -> corruptState()
            is JournalLoadResult.Loaded -> SessionRecoveryState(
                status = RecoveryStatus.PENDING_RETRY,
                hasPendingRecovery = true,
                pendingItemsCount = loaded.journal.itemCount,
                failureReason = RecoveryFailureReason.NONE,
                lastErrorMessage = "Còn ${loaded.journal.itemCount} thiết lập phiên trước chưa được khôi phục.",
                canRetry = true,
            )
        }
    }

    fun applySession(
        forceDesktop: Boolean,
        matchInnerDpi: Boolean,
        innerDpi: Int,
    ): SessionRecoveryState {
        val loaded = store.load()
        if (loaded is JournalLoadResult.Corrupt) {
            return corruptState()
        }
        val base = (loaded as? JournalLoadResult.Loaded)?.journal ?: SessionRecoveryJournal()
        val workingForceKeys = base.forceKeys.toMutableMap()
        var workingInnerDpi = base.innerDpi

        var lastFailure = RecoveryFailureReason.NONE

        if (forceDesktop) {
            for (key in RecoveryCommands.ALLOWED_FORCE_KEYS) {
                val readResult = readSetting(key)
                if (readResult !is ParsedResult.Ok) {
                    lastFailure = mergeFailure(lastFailure, (readResult as ParsedResult.Fail).reason)
                    continue
                }
                val current = readResult.value
                val existingEntry = workingForceKeys[key]

                // If we previously applied this key and it was changed externally, preserve the external change.
                if (existingEntry != null && current != existingEntry.applied) {
                    continue
                }

                // If user already had this key set to 1 and we have no prior snapshot, leave untouched.
                if (existingEntry == null && current == SettingValue.ONE) {
                    continue
                }

                // Preserve existing original snapshot on repeated start.
                val entry = existingEntry?.copy(applied = SettingValue.ONE)
                    ?: ForceKeyJournalEntry(original = current, applied = SettingValue.ONE)

                if (existingEntry != entry) {
                    workingForceKeys[key] = entry
                    if (!store.save(SessionRecoveryJournal(workingForceKeys.toMap(), workingInnerDpi))) {
                        if (existingEntry == null) {
                            workingForceKeys.remove(key)
                        } else {
                            workingForceKeys[key] = existingEntry
                        }
                        lastFailure = mergeFailure(lastFailure, RecoveryFailureReason.JOURNAL_SAVE_FAILED)
                        continue
                    }
                }

                if (current != SettingValue.ONE) {
                    val writeExec = shell.exec(RecoveryCommands.writeGlobalSetting(key, SettingValue.ONE))
                    if (writeExec !is ShellExecResult.Output) {
                        lastFailure = mergeFailure(lastFailure, failureFromExec(writeExec))
                        continue
                    }
                    val verifyResult = readSetting(key)
                    when (verifyResult) {
                        is ParsedResult.Ok -> {
                            if (verifyResult.value != SettingValue.ONE) {
                                lastFailure = mergeFailure(lastFailure, RecoveryFailureReason.VERIFICATION_FAILED)
                                if (existingEntry == null && verifyResult.value == current) {
                                    // Write provably had no effect; remove newly added entry if store allows.
                                    workingForceKeys.remove(key)
                                    store.save(SessionRecoveryJournal(workingForceKeys.toMap(), workingInnerDpi))
                                }
                            }
                        }
                        is ParsedResult.Fail -> {
                            lastFailure = mergeFailure(lastFailure, verifyResult.reason)
                        }
                    }
                }
            }
        }

        if (matchInnerDpi && RecoveryCommands.isValidDpi(innerDpi)) {
            val readResult = readDensity()
            if (readResult !is ParsedResult.Ok) {
                lastFailure = mergeFailure(lastFailure, (readResult as ParsedResult.Fail).reason)
            } else {
                val current = readResult.value
                val existingEntry = workingInnerDpi
                val alreadyMatches = (current.override ?: current.physical) == innerDpi

                if (existingEntry != null) {
                    if (current.override != existingEntry.appliedDpi) {
                        // Density was externally modified since we applied it; preserve the external change.
                    } else if (innerDpi != existingEntry.appliedDpi) {
                        // Never replace prior appliedDpi until the original density is restored.
                        val restoreOutcome = recoverInnerDpiEntry(existingEntry)
                        if (restoreOutcome != RecoveryFailureReason.NONE) {
                            lastFailure = mergeFailure(lastFailure, restoreOutcome)
                        } else {
                            val matchesOriginal = when (val orig = existingEntry.original) {
                                DensityOriginal.Default -> current.physical == innerDpi
                                is DensityOriginal.Override -> orig.dpi == innerDpi
                            }
                            if (matchesOriginal) {
                                workingInnerDpi = null
                                if (!store.save(SessionRecoveryJournal(workingForceKeys.toMap(), null))) {
                                    workingInnerDpi = existingEntry
                                    lastFailure = mergeFailure(lastFailure, RecoveryFailureReason.JOURNAL_SAVE_FAILED)
                                }
                            } else {
                                val entry = InnerDpiJournalEntry(
                                    original = existingEntry.original,
                                    appliedDpi = innerDpi,
                                )
                                workingInnerDpi = entry
                                if (!store.save(SessionRecoveryJournal(workingForceKeys.toMap(), workingInnerDpi))) {
                                    workingInnerDpi = existingEntry
                                    lastFailure = mergeFailure(lastFailure, RecoveryFailureReason.JOURNAL_SAVE_FAILED)
                                } else {
                                    val writeFailure = applyAndVerifyInnerDpi(
                                        innerDpi = innerDpi,
                                        isUnchanged = { verify ->
                                            when (val orig = existingEntry.original) {
                                                DensityOriginal.Default -> verify.override == null
                                                is DensityOriginal.Override -> verify.override == orig.dpi
                                            }
                                        },
                                        onNoOp = {
                                            workingInnerDpi = null
                                            store.save(SessionRecoveryJournal(workingForceKeys.toMap(), null))
                                        },
                                    )
                                    lastFailure = mergeFailure(lastFailure, writeFailure)
                                }
                            }
                        }
                    }
                } else if (!alreadyMatches) {
                    val original = current.override?.let { DensityOriginal.Override(it) }
                        ?: DensityOriginal.Default
                    val entry = InnerDpiJournalEntry(original = original, appliedDpi = innerDpi)
                    workingInnerDpi = entry
                    if (!store.save(SessionRecoveryJournal(workingForceKeys.toMap(), workingInnerDpi))) {
                        workingInnerDpi = null
                        lastFailure = mergeFailure(lastFailure, RecoveryFailureReason.JOURNAL_SAVE_FAILED)
                    } else {
                        val writeFailure = applyAndVerifyInnerDpi(
                            innerDpi = innerDpi,
                            isUnchanged = { verify -> verify == current },
                            onNoOp = {
                                workingInnerDpi = null
                                store.save(SessionRecoveryJournal(workingForceKeys.toMap(), null))
                            },
                        )
                        lastFailure = mergeFailure(lastFailure, writeFailure)
                    }
                }
            }
        }

        val finalJournal = SessionRecoveryJournal(workingForceKeys.toMap(), workingInnerDpi)
        return when {
            lastFailure == RecoveryFailureReason.JOURNAL_SAVE_FAILED -> SessionRecoveryState(
                status = RecoveryStatus.FAILED,
                hasPendingRecovery = !finalJournal.isEmpty,
                pendingItemsCount = finalJournal.itemCount,
                failureReason = RecoveryFailureReason.JOURNAL_SAVE_FAILED,
                lastErrorMessage = messageFor(RecoveryFailureReason.JOURNAL_SAVE_FAILED),
                canRetry = !finalJournal.isEmpty,
            )
            lastFailure != RecoveryFailureReason.NONE -> SessionRecoveryState(
                status = if (finalJournal.isEmpty) RecoveryStatus.FAILED else RecoveryStatus.PENDING_RETRY,
                hasPendingRecovery = !finalJournal.isEmpty,
                pendingItemsCount = finalJournal.itemCount,
                failureReason = lastFailure,
                lastErrorMessage = messageFor(lastFailure),
                canRetry = !finalJournal.isEmpty,
            )
            else -> SessionRecoveryState(
                status = RecoveryStatus.IDLE,
                hasPendingRecovery = !finalJournal.isEmpty,
                pendingItemsCount = finalJournal.itemCount,
                failureReason = RecoveryFailureReason.NONE,
                lastErrorMessage = null,
                canRetry = false,
            )
        }
    }

    fun recoverAll(): SessionRecoveryState = recoverInternal(includeForceKeys = true, includeInnerDpi = true)

    fun recoverInnerDpiOnly(): SessionRecoveryState = recoverInternal(includeForceKeys = false, includeInnerDpi = true)

    private fun recoverInternal(
        includeForceKeys: Boolean,
        includeInnerDpi: Boolean,
    ): SessionRecoveryState {
        val loaded = store.load()
        return when (loaded) {
            JournalLoadResult.Empty -> SessionRecoveryState()
            JournalLoadResult.Corrupt -> corruptState()
            is JournalLoadResult.Loaded -> {
                val journal = loaded.journal
                val remainingForceKeys = journal.forceKeys.toMutableMap()
                var remainingInnerDpi = journal.innerDpi
                var lastFailure = RecoveryFailureReason.NONE

                if (includeInnerDpi && remainingInnerDpi != null) {
                    val outcome = recoverInnerDpiEntry(remainingInnerDpi)
                    if (outcome == RecoveryFailureReason.NONE) {
                        remainingInnerDpi = null
                    } else {
                        lastFailure = mergeFailure(lastFailure, outcome)
                    }
                }

                if (includeForceKeys) {
                    for ((key, entry) in journal.forceKeys) {
                        val outcome = recoverForceKeyEntry(key, entry)
                        if (outcome == RecoveryFailureReason.NONE) {
                            remainingForceKeys.remove(key)
                        } else {
                            lastFailure = mergeFailure(lastFailure, outcome)
                        }
                    }
                }

                val updated = SessionRecoveryJournal(remainingForceKeys.toMap(), remainingInnerDpi)
                if (updated.isEmpty) {
                    if (!store.clear()) {
                        return SessionRecoveryState(
                            status = RecoveryStatus.PENDING_RETRY,
                            hasPendingRecovery = true,
                            pendingItemsCount = journal.itemCount,
                            failureReason = RecoveryFailureReason.JOURNAL_SAVE_FAILED,
                            lastErrorMessage = messageFor(RecoveryFailureReason.JOURNAL_SAVE_FAILED),
                            canRetry = true,
                        )
                    }
                    SessionRecoveryState()
                } else {
                    if (updated != journal && !store.save(updated)) {
                        lastFailure = mergeFailure(lastFailure, RecoveryFailureReason.JOURNAL_SAVE_FAILED)
                    }
                    val hasUnrestoredTargeted = (includeInnerDpi && remainingInnerDpi != null) ||
                        (includeForceKeys && remainingForceKeys.isNotEmpty())
                    val failure = if (lastFailure != RecoveryFailureReason.NONE) {
                        lastFailure
                    } else if (hasUnrestoredTargeted) {
                        RecoveryFailureReason.SHELL_ERROR
                    } else {
                        RecoveryFailureReason.NONE
                    }
                    SessionRecoveryState(
                        status = if (hasUnrestoredTargeted || failure != RecoveryFailureReason.NONE) {
                            RecoveryStatus.PENDING_RETRY
                        } else {
                            RecoveryStatus.IDLE
                        },
                        hasPendingRecovery = true,
                        pendingItemsCount = updated.itemCount,
                        failureReason = failure,
                        lastErrorMessage = if (failure != RecoveryFailureReason.NONE) messageFor(failure) else null,
                        canRetry = hasUnrestoredTargeted || failure != RecoveryFailureReason.NONE,
                    )
                }
            }
        }
    }

    private fun recoverForceKeyEntry(key: String, entry: ForceKeyJournalEntry): RecoveryFailureReason {
        if (!RecoveryCommands.isAllowedForceKey(key)) return RecoveryFailureReason.JOURNAL_CORRUPT
        val readResult = readSetting(key)
        if (readResult !is ParsedResult.Ok) {
            return (readResult as ParsedResult.Fail).reason
        }
        val current = readResult.value
        // Only revert if the current value is still what the app applied; preserve external changes.
        if (current != entry.applied) {
            return RecoveryFailureReason.NONE
        }
        val writeExec = shell.exec(RecoveryCommands.writeGlobalSetting(key, entry.original))
        if (writeExec !is ShellExecResult.Output) {
            return failureFromExec(writeExec)
        }
        val verifyResult = readSetting(key)
        return when (verifyResult) {
            is ParsedResult.Ok -> {
                if (verifyResult.value == entry.original) {
                    RecoveryFailureReason.NONE
                } else {
                    RecoveryFailureReason.VERIFICATION_FAILED
                }
            }
            is ParsedResult.Fail -> verifyResult.reason
        }
    }

    private fun recoverInnerDpiEntry(entry: InnerDpiJournalEntry): RecoveryFailureReason {
        val readResult = readDensity()
        if (readResult !is ParsedResult.Ok) {
            return (readResult as ParsedResult.Fail).reason
        }
        val current = readResult.value
        // Only revert if the current override is still the value applied by the app.
        if (current.override != entry.appliedDpi) {
            return RecoveryFailureReason.NONE
        }
        val cmd = when (val orig = entry.original) {
            DensityOriginal.Default -> RecoveryCommands.resetDefaultDisplayDensity()
            is DensityOriginal.Override -> RecoveryCommands.setDefaultDisplayDensity(orig.dpi)
        }
        val writeExec = shell.exec(cmd)
        if (writeExec !is ShellExecResult.Output) {
            return failureFromExec(writeExec)
        }
        val verifyResult = readDensity()
        return when (verifyResult) {
            is ParsedResult.Ok -> {
                val verified = when (val orig = entry.original) {
                    DensityOriginal.Default -> verifyResult.value.override == null
                    is DensityOriginal.Override -> verifyResult.value.override == orig.dpi
                }
                if (verified) RecoveryFailureReason.NONE else RecoveryFailureReason.VERIFICATION_FAILED
            }
            is ParsedResult.Fail -> verifyResult.reason
        }
    }

    private fun applyAndVerifyInnerDpi(
        innerDpi: Int,
        isUnchanged: (DensityReading) -> Boolean,
        onNoOp: () -> Unit,
    ): RecoveryFailureReason {
        val writeExec = shell.exec(RecoveryCommands.setDefaultDisplayDensity(innerDpi))
        if (writeExec !is ShellExecResult.Output) {
            return failureFromExec(writeExec)
        }
        return when (val verifyResult = readDensity()) {
            is ParsedResult.Ok -> {
                if (verifyResult.value.override != innerDpi) {
                    if (isUnchanged(verifyResult.value)) {
                        onNoOp()
                    }
                    RecoveryFailureReason.VERIFICATION_FAILED
                } else {
                    RecoveryFailureReason.NONE
                }
            }
            is ParsedResult.Fail -> verifyResult.reason
        }
    }

    private fun readSetting(key: String): ParsedResult<SettingValue> {
        return when (val res = shell.exec(RecoveryCommands.readGlobalSetting(key))) {
            is ShellExecResult.Output -> {
                val parsed = RecoveryParser.parseGlobalSetting(res.text)
                if (parsed != null) ParsedResult.Ok(parsed) else ParsedResult.Fail(RecoveryFailureReason.SHELL_ERROR)
            }
            else -> ParsedResult.Fail(failureFromExec(res))
        }
    }

    private fun readDensity(): ParsedResult<DensityReading> {
        return when (val res = shell.exec(RecoveryCommands.readDefaultDisplayDensity())) {
            is ShellExecResult.Output -> {
                val parsed = RecoveryParser.parseDensity(res.text)
                if (parsed != null) ParsedResult.Ok(parsed) else ParsedResult.Fail(RecoveryFailureReason.SHELL_ERROR)
            }
            else -> ParsedResult.Fail(failureFromExec(res))
        }
    }

    private fun failureFromExec(res: ShellExecResult): RecoveryFailureReason = when (res) {
        is ShellExecResult.Output -> RecoveryFailureReason.NONE
        ShellExecResult.Unavailable -> RecoveryFailureReason.HELPER_UNAVAILABLE
        ShellExecResult.PermissionDenied -> RecoveryFailureReason.PERMISSION_LOST
        ShellExecResult.Error -> RecoveryFailureReason.SHELL_ERROR
    }

    private fun mergeFailure(
        current: RecoveryFailureReason,
        next: RecoveryFailureReason,
    ): RecoveryFailureReason {
        if (next == RecoveryFailureReason.NONE) return current
        if (current == RecoveryFailureReason.NONE) return next
        // Prioritize permission/helper/save failures over generic shell/verification errors.
        val priority = mapOf(
            RecoveryFailureReason.JOURNAL_CORRUPT to 6,
            RecoveryFailureReason.JOURNAL_SAVE_FAILED to 5,
            RecoveryFailureReason.PERMISSION_LOST to 4,
            RecoveryFailureReason.HELPER_UNAVAILABLE to 3,
            RecoveryFailureReason.TIMEOUT to 2,
            RecoveryFailureReason.VERIFICATION_FAILED to 1,
            RecoveryFailureReason.SHELL_ERROR to 1,
        )
        return if ((priority[next] ?: 0) >= (priority[current] ?: 0)) next else current
    }

    private fun corruptState(): SessionRecoveryState = SessionRecoveryState(
        status = RecoveryStatus.FAILED,
        hasPendingRecovery = true,
        pendingItemsCount = 0,
        failureReason = RecoveryFailureReason.JOURNAL_CORRUPT,
        lastErrorMessage = messageFor(RecoveryFailureReason.JOURNAL_CORRUPT),
        canRetry = false,
    )

    private sealed class ParsedResult<out T> {
        data class Ok<T>(val value: T) : ParsedResult<T>()
        data class Fail(val reason: RecoveryFailureReason) : ParsedResult<Nothing>()
    }

    companion object {
        fun messageFor(reason: RecoveryFailureReason): String = when (reason) {
            RecoveryFailureReason.NONE -> ""
            RecoveryFailureReason.JOURNAL_SAVE_FAILED -> "Không lưu được nhật ký khôi phục; đã bỏ qua thay đổi hệ thống."
            RecoveryFailureReason.JOURNAL_CORRUPT -> "Nhật ký khôi phục bị hỏng; không thể tự động hoàn tác."
            RecoveryFailureReason.HELPER_UNAVAILABLE -> "Dịch vụ Shizuku bị ngắt; giữ lại nhật ký để thử khôi phục lại."
            RecoveryFailureReason.PERMISSION_LOST -> "Mất quyền Shizuku; cấp quyền lại rồi thử khôi phục."
            RecoveryFailureReason.SHELL_ERROR -> "Không đọc hoặc áp dụng được thiết lập hệ thống."
            RecoveryFailureReason.VERIFICATION_FAILED -> "Xác minh thiết lập sau khi khôi phục thất bại."
            RecoveryFailureReason.TIMEOUT -> "Hết thời gian chờ khôi phục (5 giây); giữ lại nhật ký để thử lại."
        }
    }
}
