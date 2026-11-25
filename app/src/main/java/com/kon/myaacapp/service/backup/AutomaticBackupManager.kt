package com.kon.myaacapp.service.backup

import android.content.Context
import android.util.Log
import androidx.annotation.StringRes
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.kon.myaacapp.BuildConfig
import com.kon.myaacapp.R
import com.kon.myaacapp.core.locale.LocaleHelper
import com.kon.myaacapp.data.repository.AACRepository
import com.kon.myaacapp.data.repository.ProfileRepository
import com.kon.myaacapp.data.repository.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class AutomaticBackupSnapshot(
    val file: File,
    val fileName: String,
    val timestampEpochMs: Long,
    val formattedTimestamp: String,
    val sizeBytes: Long,
)

enum class AutomaticBackupOutcome {
    CREATED,
    NO_CHANGES,
    FAILED,
    RESTORED,
    RESTORE_FAILED,
    BUSY,
}

data class AutomaticBackupRunResult(
    val snapshot: AutomaticBackupSnapshot,
    val createdNewSnapshot: Boolean,
    val fingerprintSha256: String,
    val message: String,
)

data class AutomaticBackupState(
    val isEnabled: Boolean = false,
    val isBackingUp: Boolean = false,
    val isRestoring: Boolean = false,
    val snapshots: List<AutomaticBackupSnapshot> = emptyList(),
    val lastCheckedEpochMs: Long? = null,
    val formattedLastChecked: String? = null,
    val lastOperationOutcome: AutomaticBackupOutcome? = null,
    val lastOperationMessage: String? = null,
    val isLastOperationSuccess: Boolean? = null,
)

open class AutomaticBackupManager(
    private val context: Context,
    private val backupService: BackupService,
    private val profileRepository: ProfileRepository,
    private val aacRepository: AACRepository,
    private val settingsRepository: SettingsRepository,
    private val scope: CoroutineScope,
) {
    companion object {
        private const val TAG = "AutoBackupManager"
        const val PERIODIC_WORK_NAME = "myaac_automatic_backup_daily"
        const val ONE_TIME_WORK_NAME = "myaac_automatic_backup_one_time"
        const val MAX_SNAPSHOTS_TO_KEEP = 3
        const val BACKUP_DIR_NAME = "automatic_backups"
        const val SNAPSHOT_PREFIX = "auto_backup_"
        const val SNAPSHOT_SUFFIX = ".zip"
        const val TMP_SUFFIX = ".tmp"
    }

    private val operationMutex = Mutex()
    private val backupDir: File
        get() = File(context.filesDir, BACKUP_DIR_NAME)

    private val snapshotCreatedListeners = java.util.concurrent.CopyOnWriteArrayList<(AutomaticBackupSnapshot) -> Unit>()

    fun setSnapshotCreatedListener(listener: ((AutomaticBackupSnapshot) -> Unit)?) {
        snapshotCreatedListeners.clear()
        if (listener != null) {
            snapshotCreatedListeners.add(listener)
        }
    }

    fun addSnapshotCreatedListener(listener: (AutomaticBackupSnapshot) -> Unit) {
        snapshotCreatedListeners.add(listener)
    }

    private val _state = MutableStateFlow(AutomaticBackupState())
    val state: StateFlow<AutomaticBackupState> = _state.asStateFlow()

    init {
        scope.launch(Dispatchers.IO) {
            operationMutex.withLock {
                refreshSnapshotsListLocked()
            }
            settingsRepository.automaticBackupsEnabledFlow.collect { enabled ->
                _state.update { it.copy(isEnabled = enabled) }
                if (BuildConfig.DEBUG && enabled) {
                    schedulePeriodicWork()
                } else {
                    cancelPeriodicWork()
                }
            }
        }

        scope.launch(Dispatchers.IO) {
            settingsRepository.automaticBackupLastCheckedEpochMsFlow.collect { lastCheckedMs ->
                _state.update {
                    it.copy(
                        lastCheckedEpochMs = lastCheckedMs,
                        formattedLastChecked = lastCheckedMs?.let(::formatTimestamp),
                    )
                }
            }
        }
    }

    fun isOperationRunning(): Boolean {
        return operationMutex.isLocked || _state.value.isBackingUp || _state.value.isRestoring
    }

    fun setAutomaticBackupsEnabled(enabled: Boolean) {
        scope.launch(Dispatchers.IO) {
            settingsRepository.updateAutomaticBackupsEnabled(enabled)
            if (BuildConfig.DEBUG && enabled) {
                schedulePeriodicWork()
            } else {
                cancelPeriodicWork()
            }
        }
    }

    open suspend fun runBackup(simulateFailure: Boolean = false): Result<AutomaticBackupRunResult> =
        withContext(Dispatchers.IO) {
            val acquired = withTimeoutOrNull(3000L) {
                while (!operationMutex.tryLock()) {
                    delay(25)
                }
                true
            } ?: false

            if (!acquired) {
                val busyMessage = resolveLocalizedString(R.string.auto_backup_in_progress)
                val error = IllegalStateException(busyMessage)
                _state.update {
                    it.copy(
                        lastOperationOutcome = AutomaticBackupOutcome.BUSY,
                        isLastOperationSuccess = false,
                        lastOperationMessage = busyMessage,
                    )
                }
                return@withContext Result.failure(error)
            }

            try {
                _state.update {
                    it.copy(
                        isBackingUp = true,
                        lastOperationOutcome = null,
                        lastOperationMessage = null,
                        isLastOperationSuccess = null,
                    )
                }

                if (!backupDir.exists()) {
                    backupDir.mkdirs()
                }
                cleanOrphanedTmpFiles()

                val timestamp = generateUniqueSnapshotTimestamp()
                val tempFile = File(backupDir, "${SNAPSHOT_PREFIX}${timestamp}${SNAPSHOT_SUFFIX}${TMP_SUFFIX}")
                val publishedFile = File(backupDir, "${SNAPSHOT_PREFIX}${timestamp}${SNAPSHOT_SUFFIX}")

                try {
                    if (simulateFailure) {
                        tempFile.writeText("simulated_failure")
                        tempFile.delete()
                        throw IOException("Simulated backup failure")
                    }

                    val exportSuccess = backupService.exportDatabase(tempFile)
                    if (!exportSuccess || !tempFile.exists() || tempFile.length() <= 0L) {
                        tempFile.delete()
                        throw IOException("Backup export failed to produce a valid archive")
                    }

                    val candidateFingerprint = BackupFingerprintCalculator.computeZipFingerprint(tempFile)
                    val existingSnapshots = readSnapshotsFromDisk()
                    val latestSnapshot = existingSnapshots.firstOrNull()
                    val latestFingerprint = latestSnapshot?.let { snapshot ->
                        runCatching {
                            BackupFingerprintCalculator.computeZipFingerprint(snapshot.file)
                        }.onFailure { err ->
                            Log.w(
                                TAG,
                                "Failed to fingerprint existing snapshot ${snapshot.fileName}; treating as changed",
                                err,
                            )
                        }.getOrNull()
                    }

                    if (latestSnapshot != null && latestFingerprint == candidateFingerprint) {
                        tempFile.delete()
                        val checkedAtMs = System.currentTimeMillis()
                        settingsRepository.updateAutomaticBackupLastCheckedEpochMs(checkedAtMs)
                        val noChangesMessage = resolveLocalizedString(R.string.auto_backup_no_changes)

                        _state.update {
                            it.copy(
                                isBackingUp = false,
                                snapshots = existingSnapshots,
                                lastCheckedEpochMs = checkedAtMs,
                                formattedLastChecked = formatTimestamp(checkedAtMs),
                                lastOperationOutcome = AutomaticBackupOutcome.NO_CHANGES,
                                isLastOperationSuccess = true,
                                lastOperationMessage = noChangesMessage,
                            )
                        }

                        Log.i(
                            TAG,
                            "Backup skipped: no changes since latest snapshot (${latestSnapshot.fileName})",
                        )
                        return@withContext Result.success(
                            AutomaticBackupRunResult(
                                snapshot = latestSnapshot,
                                createdNewSnapshot = false,
                                fingerprintSha256 = candidateFingerprint,
                                message = noChangesMessage,
                            ),
                        )
                    }

                    val renamed = tempFile.renameTo(publishedFile)
                    if (!renamed) {
                        tempFile.delete()
                        throw IOException("Failed to publish complete snapshot")
                    }

                    pruneSnapshotsLocked(MAX_SNAPSHOTS_TO_KEEP)
                    val updatedSnapshots = readSnapshotsFromDisk()
                    val checkedAtMs = System.currentTimeMillis()
                    settingsRepository.updateAutomaticBackupLastCheckedEpochMs(checkedAtMs)
                    val successMessage = resolveLocalizedString(R.string.auto_backup_completed)

                    _state.update {
                        it.copy(
                            isBackingUp = false,
                            snapshots = updatedSnapshots,
                            lastCheckedEpochMs = checkedAtMs,
                            formattedLastChecked = formatTimestamp(checkedAtMs),
                            lastOperationOutcome = AutomaticBackupOutcome.CREATED,
                            isLastOperationSuccess = true,
                            lastOperationMessage = successMessage,
                        )
                    }

                    val createdSnapshot = updatedSnapshots.firstOrNull { it.file.name == publishedFile.name }
                        ?: createSnapshotFromFile(publishedFile)

                    Log.i(TAG, "Successfully created and published snapshot: ${publishedFile.name}")
                    snapshotCreatedListeners.forEach { it.invoke(createdSnapshot) }
                    Result.success(
                        AutomaticBackupRunResult(
                            snapshot = createdSnapshot,
                            createdNewSnapshot = true,
                            fingerprintSha256 = candidateFingerprint,
                            message = successMessage,
                        ),
                    )
                } catch (ce: CancellationException) {
                    Log.w(TAG, "Automatic backup cancelled", ce)
                    tempFile.delete()
                    _state.update { it.copy(isBackingUp = false) }
                    throw ce
                } catch (e: Throwable) {
                    Log.e(TAG, "Automatic backup failed", e)
                    tempFile.delete()
                    val failedMessage = e.message?.takeIf { it.isNotBlank() }
                        ?: resolveLocalizedString(R.string.auto_backup_failed)
                    _state.update {
                        it.copy(
                            isBackingUp = false,
                            lastOperationOutcome = AutomaticBackupOutcome.FAILED,
                            isLastOperationSuccess = false,
                            lastOperationMessage = failedMessage,
                        )
                    }
                    Result.failure(e)
                }
            } finally {
                operationMutex.unlock()
            }
        }

    open suspend fun restoreSnapshot(snapshot: AutomaticBackupSnapshot): Boolean =
        withContext(Dispatchers.IO) {
            val acquired = withTimeoutOrNull(3000L) {
                while (!operationMutex.tryLock()) {
                    delay(25)
                }
                true
            } ?: false

            if (!acquired) {
                Log.w(TAG, "Restore requested while another operation is in progress")
                return@withContext false
            }

            try {
                _state.update {
                    it.copy(
                        isRestoring = true,
                        lastOperationOutcome = null,
                        lastOperationMessage = null,
                        isLastOperationSuccess = null,
                    )
                }

                try {
                    if (!snapshot.file.exists() || snapshot.file.length() <= 0L) {
                        throw IOException("Snapshot archive file not found: ${snapshot.file.name}")
                    }

                    val report = backupService.importDatabaseWithReport(
                        file = snapshot.file,
                        onCommittedReload = {
                            reloadRestoredBoardAndAwaitReady()
                        },
                        onRollbackReload = {
                            reloadBoardAfterRollback()
                        },
                    )

                    val message = resolveLocalizedString(
                        if (report.success) {
                            R.string.auto_backup_restore_completed
                        } else {
                            R.string.auto_backup_restore_failed
                        },
                    )

                    _state.update {
                        it.copy(
                            isRestoring = false,
                            lastOperationOutcome = if (report.success) {
                                AutomaticBackupOutcome.RESTORED
                            } else {
                                AutomaticBackupOutcome.RESTORE_FAILED
                            },
                            isLastOperationSuccess = report.success,
                            lastOperationMessage = message,
                        )
                    }

                    Log.i(TAG, "Restore from ${snapshot.file.name} completed. Success: ${report.success}")
                    report.success
                } catch (ce: CancellationException) {
                    Log.w(TAG, "Restore from snapshot cancelled", ce)
                    _state.update { it.copy(isRestoring = false) }
                    throw ce
                } catch (e: Throwable) {
                    Log.e(TAG, "Restore from snapshot failed", e)
                    val failedMessage = e.message?.takeIf { it.isNotBlank() }
                        ?: resolveLocalizedString(R.string.auto_backup_restore_failed)
                    _state.update {
                        it.copy(
                            isRestoring = false,
                            lastOperationOutcome = AutomaticBackupOutcome.RESTORE_FAILED,
                            isLastOperationSuccess = false,
                            lastOperationMessage = failedMessage,
                        )
                    }
                    false
                }
            } finally {
                operationMutex.unlock()
            }
        }

    fun schedulePeriodicWork() {
        if (!BuildConfig.DEBUG) return
        runCatching {
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .build()

            val request = PeriodicWorkRequestBuilder<AutomaticBackupWorker>(
                24,
                TimeUnit.HOURS,
            )
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
            Log.d(TAG, "Scheduled daily WorkManager periodic backup")
        }
    }

    fun cancelPeriodicWork() {
        runCatching {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_WORK_NAME)
            Log.d(TAG, "Canceled daily WorkManager periodic backup")
        }
    }

    fun triggerOneTimeWorkNow() {
        if (!BuildConfig.DEBUG) return
        val request = OneTimeWorkRequestBuilder<AutomaticBackupWorker>()
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            ONE_TIME_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request,
        )
        Log.d(TAG, "Triggered one-time WorkManager backup job")
    }

    private fun generateUniqueSnapshotTimestamp(): Long {
        val latestTimestamp = readSnapshotsFromDisk().firstOrNull()?.timestampEpochMs ?: 0L
        return maxOf(System.currentTimeMillis(), latestTimestamp + 1L)
    }

    private fun cleanOrphanedTmpFiles() {
        backupDir.listFiles { file ->
            file.isFile && file.name.endsWith(TMP_SUFFIX, ignoreCase = true)
        }?.forEach { tmpFile ->
            tmpFile.delete()
        }
    }

    private fun pruneSnapshotsLocked(keepCount: Int) {
        val existing = readSnapshotsFromDisk()
        if (existing.size > keepCount) {
            val toDelete = existing.drop(keepCount)
            toDelete.forEach { snapshot ->
                Log.d(TAG, "Pruning old snapshot: ${snapshot.fileName}")
                snapshot.file.delete()
            }
        }
    }

    private fun refreshSnapshotsListLocked() {
        if (!backupDir.exists()) {
            backupDir.mkdirs()
        }
        cleanOrphanedTmpFiles()
        pruneSnapshotsLocked(MAX_SNAPSHOTS_TO_KEEP)
        val snapshots = readSnapshotsFromDisk()
        _state.update { it.copy(snapshots = snapshots) }
    }

    open fun getSnapshots(): List<AutomaticBackupSnapshot> = readSnapshotsFromDisk()

    private fun readSnapshotsFromDisk(): List<AutomaticBackupSnapshot> {
        if (!backupDir.exists()) return emptyList()

        val files = backupDir.listFiles { file ->
            file.isFile &&
                file.name.startsWith(SNAPSHOT_PREFIX) &&
                file.name.endsWith(SNAPSHOT_SUFFIX) &&
                !file.name.endsWith(TMP_SUFFIX)
        } ?: return emptyList()

        return files.map { file ->
            createSnapshotFromFile(file)
        }.sortedByDescending { it.timestampEpochMs }
    }

    private fun createSnapshotFromFile(file: File): AutomaticBackupSnapshot {
        val rawTimestamp = file.name
            .removePrefix(SNAPSHOT_PREFIX)
            .removeSuffix(SNAPSHOT_SUFFIX)
            .toLongOrNull() ?: file.lastModified()

        return AutomaticBackupSnapshot(
            file = file,
            fileName = file.name,
            timestampEpochMs = rawTimestamp,
            formattedTimestamp = formatTimestamp(rawTimestamp),
            sizeBytes = file.length(),
        )
    }

    private fun formatTimestamp(epochMs: Long): String {
        val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        return dateFormat.format(Date(epochMs))
    }

    private suspend fun resolveLocalizedString(@StringRes resId: Int): String {
        return runCatching {
            val localizedContext = if (settingsRepository.hasExplicitInterfaceLanguagePreference()) {
                LocaleHelper.createLocalizedContext(
                    context,
                    settingsRepository.interfaceLanguageCodeFlow.first(),
                )
            } else {
                context
            }
            localizedContext.getString(resId) ?: "Resource $resId"
        }.getOrDefault("Resource $resId")
    }

    private suspend fun reloadRestoredBoardAndAwaitReady() {
        profileRepository.reload()
        aacRepository.completeLegacyMigration()
        profileRepository.reload()
        aacRepository.reload()

        val availableProfileIds = profileRepository.profiles.value
            .map { it.profileId }
            .toSet()

        if (availableProfileIds.isNotEmpty()) {
            profileRepository.activeProfile
                .filterNotNull()
                .first { profile ->
                    profile.profileId in availableProfileIds
                }
        }
    }

    private suspend fun reloadBoardAfterRollback() {
        profileRepository.reload()
        aacRepository.reload()
    }
}
