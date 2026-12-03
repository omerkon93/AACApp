package com.kon.myaacapp.service.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.annotation.StringRes
import androidx.core.net.toUri
import com.kon.myaacapp.R
import com.kon.myaacapp.core.locale.LocaleHelper
import com.kon.myaacapp.data.repository.SettingsRepository
import com.kon.myaacapp.domain.entitlement.FamilyEntitlementProvider
import com.kon.myaacapp.domain.role.AppActorRole
import com.kon.myaacapp.domain.role.RoleAccessDeniedException
import com.kon.myaacapp.domain.role.RoleSessionManager
import com.kon.myaacapp.service.backup.onedrive.OneDriveSignInRequiredException
import com.kon.myaacapp.service.backup.onedrive.OneDriveWritePermissionDeniedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Serializable
data class SharedFolderCompletionMarker(
    val zipFileName: String,
    val fingerprintSha256: String,
    val timestampEpochMs: Long,
    val sizeBytes: Long,
)

data class SharedFolderCapabilityCheckReport(
    val providerAuthority: String,
    val folderDisplayName: String,
    val permissionPersisted: Boolean,
    val testWriteSucceeded: Boolean,
    val testReadVerified: Boolean,
    val testPayload: String,
    val errorMessage: String? = null,
)

data class SharedFolderBackupState(
    val folderUri: String? = null,
    val folderDisplayName: String? = null,
    val isAccessRevoked: Boolean = false,
    val isCopying: Boolean = false,
    val isChecking: Boolean = false,
    val isDownloading: Boolean = false,
    val lastCopyEpochMs: Long? = null,
    val formattedLastCopy: String? = null,
    val lastCopiedFingerprint: String? = null,
    val pendingCopyPath: String? = null,
    val downloadedSnapshot: AutomaticBackupSnapshot? = null,
    val downloadedSnapshotTimestampMs: Long? = null,
    val formattedDownloadedSnapshotTimestamp: String? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
) {
    val isConfigured: Boolean
        get() = !folderUri.isNullOrBlank() && !isAccessRevoked

    val hasPendingRestore: Boolean
        get() = downloadedSnapshot != null && downloadedSnapshot.file.exists()
}

class SharedFolderBackupManager(
    private val context: Context,
    private val storageClient: SharedFolderStorageClient,
    private val automaticBackupManager: AutomaticBackupManager,
    private val settingsRepository: SettingsRepository,
    private val scope: CoroutineScope,
    private val familyEntitlementProvider: FamilyEntitlementProvider,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val uriParser: (String) -> Uri = { it.toUri() },
    private val roleSessionManager: RoleSessionManager? = null,
) {
    companion object {
        private const val TAG = "SharedFolderBackupMgr"
        const val MARKER_SUFFIX = ".done.json"
        const val MAX_SHARED_RECOVERY_POINTS = 3
        const val SHARED_INCOMING_DIR = "automatic_backups/shared_incoming"
        const val CAPABILITY_PROBE_FILE_NAME = "myaac_saf_capability_probe.txt"
        private const val CAPABILITY_PROBE_PREFIX = "MYAAC_SAF_PROBE_"
    }

    private val copyMutex = Mutex()
    private val receiveMutex = Mutex()

    private val markerJson = Json {
        ignoreUnknownKeys = true
        prettyPrint = false
    }

    private val _state = MutableStateFlow(SharedFolderBackupState())
    val state: StateFlow<SharedFolderBackupState> = _state.asStateFlow()
    val canUseSharedFolder: Boolean
        get() = familyEntitlementProvider.currentEntitlement().hasFamilyEntitlement

    init {
        scope.launch(ioDispatcher) {
            settingsRepository.sharedFolderUriFlow.collect { uri ->
                _state.update { it.copy(folderUri = uri) }
            }
        }

        scope.launch(ioDispatcher) {
            settingsRepository.sharedFolderDisplayNameFlow.collect { name ->
                _state.update { it.copy(folderDisplayName = name) }
            }
        }

        scope.launch(ioDispatcher) {
            settingsRepository.sharedFolderAccessRevokedFlow.collect { revoked ->
                _state.update { it.copy(isAccessRevoked = revoked) }
            }
        }

        scope.launch(ioDispatcher) {
            settingsRepository.sharedFolderPendingCopyPathFlow.collect { path ->
                _state.update { it.copy(pendingCopyPath = path) }
            }
        }

        scope.launch(ioDispatcher) {
            settingsRepository.sharedFolderLastCopiedEpochMsFlow.collect { epochMs ->
                _state.update {
                    it.copy(
                        lastCopyEpochMs = epochMs,
                        formattedLastCopy = epochMs?.let(::formatTimestamp),
                    )
                }
            }
        }

        scope.launch(ioDispatcher) {
            settingsRepository.sharedFolderLastCopiedFingerprintFlow.collect { fp ->
                _state.update { it.copy(lastCopiedFingerprint = fp) }
            }
        }

        scope.launch(ioDispatcher) {
            settingsRepository.sharedFolderDownloadedSnapshotPathFlow.collect { path ->
                val file = path?.let { File(it) }
                if (file != null && file.exists()) {
                    val ts = settingsRepository.sharedFolderDownloadedSnapshotTimestampFlow.first()
                        ?: file.lastModified()
                    val snapshot = AutomaticBackupSnapshot(
                        file = file,
                        fileName = settingsRepository.sharedFolderLastDownloadedNameFlow.first()
                            ?: file.name.removePrefix("shared_ready_"),
                        timestampEpochMs = ts,
                        formattedTimestamp = formatTimestamp(ts),
                        sizeBytes = file.length(),
                    )
                    _state.update {
                        it.copy(
                            downloadedSnapshot = snapshot,
                            downloadedSnapshotTimestampMs = ts,
                            formattedDownloadedSnapshotTimestamp = formatTimestamp(ts),
                        )
                    }
                } else {
                    _state.update {
                        it.copy(
                            downloadedSnapshot = null,
                            downloadedSnapshotTimestampMs = null,
                            formattedDownloadedSnapshotTimestamp = null,
                        )
                    }
                }
            }
        }

        scope.launch(ioDispatcher) {
            settingsRepository.sharedFolderLastStatusMessageFlow.collect { msg ->
                _state.update { it.copy(statusMessage = msg) }
            }
        }

        scope.launch(ioDispatcher) {
            settingsRepository.sharedFolderLastErrorMessageFlow.collect { err ->
                _state.update { it.copy(errorMessage = err) }
            }
        }
    }

    fun getChooseFolderIntent(): Intent {
        return Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            )
        }
    }

    fun onFolderSelected(treeUri: Uri) {
        scope.launch(ioDispatcher) {
            onFolderSelectedSuspend(treeUri)
        }
    }

    suspend fun onFolderSelectedSuspend(treeUri: Uri): Result<String> = withContext(ioDispatcher) {
        if (roleSessionManager?.isChild == true) {
            return@withContext Result.failure(
                RoleAccessDeniedException(
                    requiredRole = AppActorRole.CAREGIVER,
                    actualRole = AppActorRole.CHILD,
                    operation = "sharedFolderSetup",
                ),
            )
        }
        if (!canUseSharedFolder) {
            return@withContext Result.failure(IllegalStateException("Family entitlement required"))
        }
        _state.update {
            it.copy(isChecking = true, statusMessage = resolveLocalizedString(R.string.shared_folder_setup_checking), errorMessage = null)
        }
        try {
            val displayName = storageClient.takePersistableFolderPermission(treeUri).getOrThrow()
            check(storageClient.hasPersistedPermission(treeUri))
            requestFolderRefresh(treeUri)
            val probe = storageClient.readTextFile(treeUri, CAPABILITY_PROBE_FILE_NAME).getOrNull()
            val isExistingFolder = probe?.startsWith(CAPABILITY_PROBE_PREFIX) == true ||
                listCompletedMarkers(treeUri).getOrThrow().isNotEmpty()
            if (!isExistingFolder) {
                val report = runCapabilityCheck(treeUri).getOrThrow()
                check(report.permissionPersisted && report.testReadVerified)
            }

            val uriStr = treeUri.toString()
            val selectedMsg = resolveLocalizedString(
                if (isExistingFolder) R.string.shared_folder_setup_verified else R.string.shared_folder_setup_ready,
                displayName,
            )
            copyMutex.withLock {
                if (settingsRepository.sharedFolderUriFlow.first() != uriStr) {
                    settingsRepository.updateSharedFolderPendingCopyPath(null)
                    settingsRepository.updateSharedFolderLastCopiedSnapshot(null, null)
                    _state.update {
                        it.copy(
                            pendingCopyPath = null,
                            lastCopiedFingerprint = null,
                            lastCopyEpochMs = null,
                            formattedLastCopy = null,
                        )
                    }
                }
                settingsRepository.updateSharedFolderConfig(uriStr, displayName, accessRevoked = false)
            }
            settingsRepository.updateSharedFolderSyncStatus(statusMessage = selectedMsg, errorMessage = null)
            _state.update {
                it.copy(
                    folderUri = uriStr,
                    folderDisplayName = displayName,
                    isAccessRevoked = false,
                    statusMessage = selectedMsg,
                    errorMessage = null,
                )
            }
            Result.success(displayName)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.d(TAG, "Could not verify the selected backup folder", error)
            val message = when (error) {
                is OneDriveSignInRequiredException ->
                    resolveLocalizedString(R.string.shared_folder_onedrive_sign_in_required)
                is OneDriveWritePermissionDeniedException ->
                    resolveLocalizedString(R.string.onedrive_folder_write_permission_required)
                else ->
                    resolveLocalizedString(R.string.shared_folder_setup_error)
            }
            settingsRepository.updateSharedFolderSyncStatus(statusMessage = null, errorMessage = message)
            _state.update { it.copy(statusMessage = null, errorMessage = message) }
            Result.failure(error)
        } finally {
            _state.update { it.copy(isChecking = false) }
        }
    }

    fun clearSelectedFolder() {
        if (roleSessionManager?.isChild == true) return
        if (!canUseSharedFolder) return
        _state.update {
            it.copy(
                folderUri = null,
                folderDisplayName = null,
                isAccessRevoked = false,
            )
        }
        scope.launch(ioDispatcher) {
            settingsRepository.updateSharedFolderConfig(uri = null, displayName = null, accessRevoked = false)
            val notSelectedMsg = resolveLocalizedString(R.string.shared_folder_not_selected)
            settingsRepository.updateSharedFolderSyncStatus(statusMessage = notSelectedMsg, errorMessage = null)
            _state.update {
                it.copy(
                    statusMessage = notSelectedMsg,
                    errorMessage = null,
                )
            }
        }
    }

    fun onAppForegrounded() {
        if (!canUseSharedFolder) return
        scope.launch(ioDispatcher) {
            if (settingsRepository.sharedFolderPendingCopyPathFlow.first() != null) {
                SharedFolderBackupCopyWorker.enqueue(context)
                copyPendingSnapshotInternal()
            }
        }
    }

    suspend fun backUpToSharedFolder(): Result<AutomaticBackupRunResult> = withContext(ioDispatcher) {
        if (roleSessionManager?.isChild == true) {
            return@withContext Result.failure(
                RoleAccessDeniedException(
                    requiredRole = AppActorRole.CAREGIVER,
                    actualRole = AppActorRole.CHILD,
                    operation = "backUpToSharedFolder",
                ),
            )
        }
        if (!canUseSharedFolder) {
            return@withContext Result.failure(IllegalStateException("Family entitlement required"))
        }
        val uri = settingsRepository.sharedFolderUriFlow.first()
        if (uri.isNullOrBlank()) {
            return@withContext Result.failure(IllegalStateException())
        }
        val treeUri = uriParser(uri)
        if (!storageClient.hasPersistedPermission(treeUri)) {
            val signInNeeded = storageClient.isSignInRequired(treeUri, writeRequired = true)
            val msg = markAccessRevoked(signInRequired = signInNeeded)
            return@withContext Result.failure(
                if (signInNeeded) {
                    OneDriveSignInRequiredException(msg)
                } else {
                    SharedFolderAccessRevokedException(msg)
                },
            )
        }

        val backup = automaticBackupManager.runBackup()
        val snapshot = backup.getOrNull()?.snapshot ?: return@withContext backup
        copyMutex.withLock {
            val path = snapshot.file.absolutePath
            settingsRepository.updateSharedFolderPendingCopyPath(path)
            _state.update { it.copy(pendingCopyPath = path) }
        }
        SharedFolderBackupCopyWorker.enqueue(context)
        scope.launch(ioDispatcher) { copyPendingSnapshotInternal() }
        backup
    }

    suspend fun copyPendingSnapshotInternal(): Result<SharedFolderCompletionMarker?> = withContext(ioDispatcher) {
        copyMutex.lock()
        try {
            if (!canUseSharedFolder) return@withContext Result.success(null)
            val uriStr = _state.value.folderUri
                ?: settingsRepository.sharedFolderUriFlow.first()
            if (uriStr.isNullOrBlank()) {
                return@withContext Result.success(null)
            }

            val treeUri = uriParser(uriStr)
            if (!storageClient.hasPersistedPermission(treeUri)) {
                val signInNeeded = storageClient.isSignInRequired(treeUri, writeRequired = true)
                val err = if (signInNeeded) {
                    OneDriveSignInRequiredException("OneDrive sign-in is required")
                } else {
                    SharedFolderAccessRevokedException("Access to the backup folder was lost")
                }
                handleError(err)
                return@withContext Result.failure(err)
            }

            val pendingPath = _state.value.pendingCopyPath
                ?: settingsRepository.sharedFolderPendingCopyPathFlow.first()
            if (pendingPath.isNullOrBlank()) {
                return@withContext Result.success(null)
            }

            val file = File(pendingPath)
            if (!file.exists() || file.length() <= 0L) {
                Log.w(TAG, "Pending copy file $pendingPath does not exist or is empty; clearing pending state")
                settingsRepository.updateSharedFolderPendingCopyPath(null)
                _state.update { it.copy(pendingCopyPath = null) }
                return@withContext Result.success(null)
            }

            val candidateFingerprint = runCatching {
                BackupFingerprintCalculator.computeZipFingerprint(file)
            }.getOrElse { err ->
                Log.e(TAG, "Failed to compute fingerprint for candidate copy file", err)
                return@withContext Result.failure(err)
            }

            _state.update {
                it.copy(
                    isCopying = true,
                    statusMessage = resolveLocalizedString(R.string.shared_folder_copying),
                    errorMessage = null,
                )
            }

            // 1. Check existing completed markers in shared folder for deduplication
            val existingMarkersResult = listCompletedMarkers(treeUri)
            if (existingMarkersResult.isFailure) {
                val err = existingMarkersResult.exceptionOrNull()
                handleError(err)
                return@withContext Result.failure(err ?: IOException("Failed to list shared folder files"))
            }

            val existingMarkers = existingMarkersResult.getOrThrow()
            val matchingExisting = existingMarkers.firstOrNull {
                it.fingerprintSha256 == candidateFingerprint || it.zipFileName == file.name
            }

            if (matchingExisting != null) {
                Log.i(TAG, "Snapshot with same fingerprint already exists in shared folder (${matchingExisting.zipFileName}); skipping copy.")
                val now = System.currentTimeMillis()
                settingsRepository.updateSharedFolderPendingCopyPath(null)
                settingsRepository.updateSharedFolderLastCopiedSnapshot(candidateFingerprint, now)
                val upToDateMsg = resolveLocalizedString(R.string.shared_folder_status_up_to_date)
                settingsRepository.updateSharedFolderSyncStatus(statusMessage = upToDateMsg, errorMessage = null)
                _state.update {
                    it.copy(
                        isCopying = false,
                        pendingCopyPath = null,
                        lastCopyEpochMs = now,
                        formattedLastCopy = formatTimestamp(now),
                        lastCopiedFingerprint = candidateFingerprint,
                        statusMessage = upToDateMsg,
                        errorMessage = null,
                    )
                }
                return@withContext Result.success(matchingExisting)
            }

            // 2. Remove any old completion marker for this filename before writing the ZIP
            val markerFileName = "${file.name}${MARKER_SUFFIX}"
            storageClient.deleteFile(treeUri, markerFileName)

            // 3. Copy the backup ZIP to the shared folder
            val writeZipResult = storageClient.writeFileFromLocal(
                treeUri = treeUri,
                fileName = file.name,
                mimeType = "application/zip",
                sourceFile = file,
            )
            if (writeZipResult.isFailure) {
                val err = writeZipResult.exceptionOrNull()
                handleError(err)
                return@withContext Result.failure(err ?: IOException("Failed to copy backup ZIP to shared folder"))
            }

            // 4. Publish completion marker ONLY AFTER the ZIP finishes writing
            val timestamp = extractSnapshotTimestamp(file.name)
            val marker = SharedFolderCompletionMarker(
                zipFileName = file.name,
                fingerprintSha256 = candidateFingerprint,
                timestampEpochMs = timestamp,
                sizeBytes = file.length(),
            )
            val markerContent = markerJson.encodeToString(marker)
            val writeMarkerResult = storageClient.writeTextFile(
                treeUri = treeUri,
                fileName = markerFileName,
                mimeType = "application/json",
                content = markerContent,
            )
            if (writeMarkerResult.isFailure) {
                val err = writeMarkerResult.exceptionOrNull()
                handleError(err)
                return@withContext Result.failure(err ?: IOException("Failed to publish completion marker"))
            }

            val copyTime = System.currentTimeMillis()
            settingsRepository.updateSharedFolderPendingCopyPath(null)
            settingsRepository.updateSharedFolderLastCopiedSnapshot(candidateFingerprint, copyTime)
            val formatted = formatTimestamp(copyTime)
            val completedMsg = resolveLocalizedString(R.string.shared_folder_last_copy, formatted)
            settingsRepository.updateSharedFolderSyncStatus(statusMessage = completedMsg, errorMessage = null)

            _state.update {
                it.copy(
                    isCopying = false,
                    pendingCopyPath = null,
                    lastCopyEpochMs = copyTime,
                    formattedLastCopy = formatted,
                    lastCopiedFingerprint = candidateFingerprint,
                    statusMessage = completedMsg,
                    errorMessage = null,
                )
            }

            // 5. Prune older shared folder recovery points after successful copy + marker publish
            pruneSharedFolderSnapshots(treeUri, MAX_SHARED_RECOVERY_POINTS)

            Result.success(marker)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            Log.e(TAG, "Exception during shared folder backup copy", e)
            handleError(e)
            Result.failure(e)
        } finally {
            _state.update { it.copy(isCopying = false) }
            copyMutex.unlock()
        }
    }

    suspend fun checkForIncomingBackups(): AutomaticBackupSnapshot? = withContext(ioDispatcher) {
        receiveMutex.lock()
        try {
            if (!canUseSharedFolder) return@withContext null
            val uriStr = _state.value.folderUri
                ?: settingsRepository.sharedFolderUriFlow.first()
            if (uriStr.isNullOrBlank()) {
                return@withContext null
            }

            val treeUri = uriParser(uriStr)
            if (!storageClient.hasPersistedPermission(treeUri)) {
                val signInNeeded = storageClient.isSignInRequired(treeUri, writeRequired = true)
                markAccessRevoked(signInRequired = signInNeeded)
                return@withContext null
            }

            _state.update {
                it.copy(
                    isChecking = true,
                    statusMessage = resolveLocalizedString(R.string.shared_folder_checking),
                    errorMessage = null,
                )
            }

            requestFolderRefresh(treeUri)
            val completedResult = listCompletedMarkers(treeUri)
            if (completedResult.isFailure) {
                val err = completedResult.exceptionOrNull()
                handleError(err)
                return@withContext null
            }

            val completedMarkers = completedResult.getOrThrow()
            if (completedMarkers.isEmpty()) {
                val emptyMsg = resolveLocalizedString(R.string.shared_folder_status_no_backups)
                settingsRepository.updateSharedFolderSyncStatus(statusMessage = emptyMsg, errorMessage = null)
                _state.update { it.copy(statusMessage = emptyMsg, isChecking = false) }
                return@withContext null
            }

            val latestMarker = completedMarkers.first()
            val lastDownloadedFingerprint = settingsRepository.sharedFolderDownloadedSnapshotFingerprintFlow.first()
            val currentDownloadedPath = settingsRepository.sharedFolderDownloadedSnapshotPathFlow.first()

            if (latestMarker.fingerprintSha256 == lastDownloadedFingerprint &&
                currentDownloadedPath != null &&
                File(currentDownloadedPath).exists()
            ) {
                val readyMsg = resolveLocalizedString(
                    R.string.shared_folder_ready_desc,
                    formatTimestamp(latestMarker.timestampEpochMs),
                )
                val snapshot = AutomaticBackupSnapshot(
                    file = File(currentDownloadedPath),
                    fileName = latestMarker.zipFileName,
                    timestampEpochMs = latestMarker.timestampEpochMs,
                    formattedTimestamp = formatTimestamp(latestMarker.timestampEpochMs),
                    sizeBytes = File(currentDownloadedPath).length(),
                )
                _state.update {
                    it.copy(
                        isChecking = false,
                        downloadedSnapshot = snapshot,
                        downloadedSnapshotTimestampMs = latestMarker.timestampEpochMs,
                        formattedDownloadedSnapshotTimestamp = formatTimestamp(latestMarker.timestampEpochMs),
                        statusMessage = readyMsg,
                        errorMessage = null,
                    )
                }
                return@withContext snapshot
            }

            // Copy completed backup to app-private temporary storage
            _state.update {
                it.copy(
                    isChecking = false,
                    isDownloading = true,
                    statusMessage = resolveLocalizedString(R.string.shared_folder_downloading),
                )
            }

            val incomingDir = File(context.filesDir, SHARED_INCOMING_DIR).apply { mkdirs() }
            incomingDir.listFiles { f -> f.name.endsWith(".tmp") }?.forEach { it.delete() }

            val tempFile = File(incomingDir, "shared_download_${latestMarker.timestampEpochMs}.zip.tmp")
            val targetFile = File(incomingDir, "shared_ready_${latestMarker.zipFileName}")

            val copyResult = storageClient.readFileToLocal(
                treeUri = treeUri,
                fileName = latestMarker.zipFileName,
                destinationFile = tempFile,
            )
            if (copyResult.isFailure) {
                tempFile.delete()
                val err = copyResult.exceptionOrNull()
                handleError(err)
                return@withContext null
            }

            // Verify archive integrity and fingerprint match against completion marker
            val verifiedFingerprint = runCatching {
                BackupFingerprintCalculator.computeZipFingerprint(tempFile)
            }.getOrNull()

            if (verifiedFingerprint == null ||
                tempFile.length() <= 0L ||
                (latestMarker.fingerprintSha256.isNotBlank() && verifiedFingerprint != latestMarker.fingerprintSha256)
            ) {
                tempFile.delete()
                val invalidErr = resolveLocalizedString(R.string.shared_folder_error_download)
                settingsRepository.updateSharedFolderSyncStatus(statusMessage = null, errorMessage = invalidErr)
                _state.update { it.copy(isDownloading = false, errorMessage = invalidErr) }
                return@withContext null
            }

            if (targetFile.exists()) {
                targetFile.delete()
            }
            val renamed = tempFile.renameTo(targetFile)
            if (!renamed) {
                tempFile.delete()
                throw IOException("Failed to rename temporary download to target snapshot file")
            }

            settingsRepository.updateSharedFolderDownloadedSnapshot(
                path = targetFile.absolutePath,
                timestampMs = latestMarker.timestampEpochMs,
                fingerprint = verifiedFingerprint,
                fileName = latestMarker.zipFileName,
            )

            val readyMsg = resolveLocalizedString(
                R.string.shared_folder_ready_desc,
                formatTimestamp(latestMarker.timestampEpochMs),
            )
            settingsRepository.updateSharedFolderSyncStatus(statusMessage = readyMsg, errorMessage = null)

            val snapshot = AutomaticBackupSnapshot(
                file = targetFile,
                fileName = latestMarker.zipFileName,
                timestampEpochMs = latestMarker.timestampEpochMs,
                formattedTimestamp = formatTimestamp(latestMarker.timestampEpochMs),
                sizeBytes = targetFile.length(),
            )

            _state.update {
                it.copy(
                    isDownloading = false,
                    downloadedSnapshot = snapshot,
                    downloadedSnapshotTimestampMs = latestMarker.timestampEpochMs,
                    formattedDownloadedSnapshotTimestamp = formatTimestamp(latestMarker.timestampEpochMs),
                    statusMessage = readyMsg,
                    errorMessage = null,
                )
            }
            snapshot
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            Log.e(TAG, "Exception checking or copying shared folder backups", e)
            handleError(e)
            null
        } finally {
            _state.update { it.copy(isChecking = false, isDownloading = false) }
            receiveMutex.unlock()
        }
    }

    suspend fun restoreDownloadedSnapshot(): Boolean = withContext(ioDispatcher) {
        if (roleSessionManager?.isChild == true) {
            Log.w(TAG, "Blocked full shared-folder restore while in CHILD role")
            return@withContext false
        }
        if (!canUseSharedFolder) return@withContext false
        val snapshot = _state.value.downloadedSnapshot
        if (snapshot == null || !snapshot.file.exists()) {
            Log.w(TAG, "No downloaded shared folder snapshot available to restore")
            return@withContext false
        }

        val success = automaticBackupManager.restoreSnapshot(snapshot)
        if (success) {
            snapshot.file.delete()
            settingsRepository.updateSharedFolderDownloadedSnapshot(
                path = null,
                timestampMs = null,
                fingerprint = null,
                fileName = settingsRepository.sharedFolderLastDownloadedNameFlow.first(),
            )
            val completedMsg = resolveLocalizedString(R.string.auto_backup_restore_completed)
            settingsRepository.updateSharedFolderSyncStatus(statusMessage = completedMsg, errorMessage = null)
            _state.update {
                it.copy(
                    downloadedSnapshot = null,
                    downloadedSnapshotTimestampMs = null,
                    formattedDownloadedSnapshotTimestamp = null,
                    statusMessage = completedMsg,
                    errorMessage = null,
                )
            }
        } else {
            val failedRetryMsg = resolveLocalizedString(R.string.drive_backup_restore_failed_retry)
            settingsRepository.updateSharedFolderSyncStatus(statusMessage = null, errorMessage = failedRetryMsg)
            _state.update {
                it.copy(errorMessage = failedRetryMsg)
            }
        }
        success
    }

    /**
     * Runs the SAF capability check on the selected folder:
     * 1. Verifies persisted read/write URI permission.
     * 2. Writes a small test probe file.
     * 3. Lists and reads back the test file to verify contents.
     */
    suspend fun runCapabilityCheck(
        treeUri: Uri,
        testPayload: String = "$CAPABILITY_PROBE_PREFIX${System.currentTimeMillis()}",
    ): Result<SharedFolderCapabilityCheckReport> = withContext(ioDispatcher) {
        runCatching {
            check(canUseSharedFolder) { "Family entitlement required" }
            val authority = treeUri.authority ?: "unknown"
            val hasPerm = storageClient.hasPersistedPermission(treeUri)
            val displayName = storageClient.getFolderDisplayName(treeUri).getOrThrow()

            val writeEntry = storageClient.writeTextFile(
                treeUri = treeUri,
                fileName = CAPABILITY_PROBE_FILE_NAME,
                mimeType = "text/plain",
                content = testPayload,
            ).getOrThrow()

            val readBack = storageClient.readTextFile(
                treeUri = treeUri,
                fileName = CAPABILITY_PROBE_FILE_NAME,
            ).getOrThrow()

            val verified = readBack == testPayload && writeEntry.displayName == CAPABILITY_PROBE_FILE_NAME
            SharedFolderCapabilityCheckReport(
                providerAuthority = authority,
                folderDisplayName = displayName,
                permissionPersisted = hasPerm,
                testWriteSucceeded = true,
                testReadVerified = verified,
                testPayload = readBack,
            )
        }
    }

    private suspend fun requestFolderRefresh(treeUri: Uri) {
        try {
            storageClient.refreshFolder(treeUri)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.d(TAG, "Folder refresh unavailable; checking the provider listing", error)
        }
    }

    private suspend fun listCompletedMarkers(treeUri: Uri): Result<List<SharedFolderCompletionMarker>> = runCatching {
        val entries = storageClient.listFiles(treeUri).getOrThrow()
        val entryNames = entries.map { it.displayName }.toSet()
        val markerEntries = entries.filter { it.displayName.endsWith(MARKER_SUFFIX) }

        val completed = mutableListOf<SharedFolderCompletionMarker>()
        for (markerEntry in markerEntries) {
            val expectedZipName = markerEntry.displayName.removeSuffix(MARKER_SUFFIX)
            // A transfer is only considered complete if both the .done.json marker AND the .zip exist
            if (expectedZipName !in entryNames) {
                continue
            }
            val rawJson = storageClient.readTextFile(treeUri, markerEntry.displayName).getOrNull() ?: continue
            val parsed = runCatching {
                markerJson.decodeFromString<SharedFolderCompletionMarker>(rawJson)
            }.getOrNull() ?: continue

            if (parsed.zipFileName == expectedZipName) {
                completed.add(parsed)
            }
        }

        completed.sortedByDescending { it.timestampEpochMs }
    }

    private suspend fun pruneSharedFolderSnapshots(treeUri: Uri, keepCount: Int) {
        val completedResult = listCompletedMarkers(treeUri)
        if (completedResult.isFailure) return
        val completed = completedResult.getOrThrow()
        if (completed.size > keepCount) {
            val toDelete = completed.drop(keepCount)
            for (marker in toDelete) {
                Log.i(TAG, "Pruning old shared folder snapshot: ${marker.zipFileName}")
                storageClient.deleteFile(treeUri, "${marker.zipFileName}${MARKER_SUFFIX}")
                storageClient.deleteFile(treeUri, marker.zipFileName)
            }
        }
    }

    fun isRetryableError(throwable: Throwable?): Boolean {
        if (throwable == null) return false
        if (throwable is SharedFolderAccessRevokedException || throwable is SecurityException) {
            return false
        }
        return throwable is IOException
    }

    private suspend fun markAccessRevoked(signInRequired: Boolean = false): String {
        val revokedMsg = resolveLocalizedString(
            if (signInRequired) {
                R.string.shared_folder_onedrive_sign_in_required
            } else {
                R.string.shared_folder_error_revoked
            },
        )
        settingsRepository.updateSharedFolderAccessRevoked(true)
        settingsRepository.updateSharedFolderSyncStatus(statusMessage = null, errorMessage = revokedMsg)
        _state.update {
            it.copy(
                isAccessRevoked = true,
                isCopying = false,
                isChecking = false,
                isDownloading = false,
                errorMessage = revokedMsg,
            )
        }
        return revokedMsg
    }

    private suspend fun handleError(throwable: Throwable?) {
        if (throwable is OneDriveSignInRequiredException) {
            markAccessRevoked(signInRequired = true)
            return
        }
        if (throwable is SharedFolderAccessRevokedException || throwable is SecurityException) {
            markAccessRevoked(signInRequired = false)
            return
        }

        val errorMsg = if (isRetryableError(throwable)) {
            resolveLocalizedString(R.string.shared_folder_error_copy)
        } else {
            throwable?.message ?: resolveLocalizedString(R.string.auto_backup_failed)
        }

        settingsRepository.updateSharedFolderSyncStatus(statusMessage = null, errorMessage = errorMsg)
        _state.update {
            it.copy(
                isCopying = false,
                isChecking = false,
                isDownloading = false,
                errorMessage = errorMsg,
            )
        }
    }

    private fun extractSnapshotTimestamp(fileName: String): Long {
        val prefix = AutomaticBackupManager.SNAPSHOT_PREFIX
        val suffix = AutomaticBackupManager.SNAPSHOT_SUFFIX
        if (fileName.startsWith(prefix) && fileName.endsWith(suffix)) {
            val raw = fileName.removePrefix(prefix).removeSuffix(suffix)
            val parsed = raw.toLongOrNull()
            if (parsed != null) return parsed
        }
        return System.currentTimeMillis()
    }

    private suspend fun resolveLocalizedString(@StringRes resId: Int, vararg formatArgs: Any): String {
        return runCatching {
            val interfaceLang = settingsRepository.interfaceLanguageCodeFlow.first()
            val localizedContext = LocaleHelper.createLocalizedContext(context, interfaceLang)
            if (formatArgs.isEmpty()) {
                localizedContext.getString(resId)
            } else {
                localizedContext.getString(resId, *formatArgs)
            }
        }.getOrNull() ?: runCatching {
            if (formatArgs.isEmpty()) context.getString(resId) else context.getString(resId, *formatArgs)
        }.getOrNull() ?: "Shared Folder Sync"
    }

    private fun formatTimestamp(epochMs: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        return sdf.format(Date(epochMs))
    }
}
