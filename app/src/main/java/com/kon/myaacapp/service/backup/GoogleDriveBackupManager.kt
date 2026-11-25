package com.kon.myaacapp.service.backup

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.annotation.StringRes
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.Scope
import com.kon.myaacapp.BuildConfig
import com.kon.myaacapp.R
import com.kon.myaacapp.core.locale.LocaleHelper
import com.kon.myaacapp.data.repository.DriveBackupRole
import com.kon.myaacapp.data.repository.SettingsRepository
import kotlinx.coroutines.CancellationException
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
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class GoogleDriveBackupState(
    val role: DriveBackupRole = DriveBackupRole.NONE,
    val connectedAccountEmail: String? = null,
    val isUploading: Boolean = false,
    val isChecking: Boolean = false,
    val isDownloading: Boolean = false,
    val lastUploadEpochMs: Long? = null,
    val formattedLastUpload: String? = null,
    val lastUploadedFingerprint: String? = null,
    val pendingUploadPath: String? = null,
    val downloadedSnapshot: AutomaticBackupSnapshot? = null,
    val downloadedSnapshotTimestampMs: Long? = null,
    val formattedDownloadedSnapshotTimestamp: String? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
) {
    val isConnected: Boolean
        get() = !connectedAccountEmail.isNullOrBlank()

    val hasPendingRestore: Boolean
        get() = downloadedSnapshot != null && downloadedSnapshot.file.exists()
}

class GoogleDriveBackupManager(
    private val context: Context,
    private val googleDriveClient: GoogleDriveClient,
    private val automaticBackupManager: AutomaticBackupManager,
    private val settingsRepository: SettingsRepository,
    private val scope: CoroutineScope,
    private val ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
) {
    companion object {
        private const val TAG = "GoogleDriveBackupMgr"
        const val MAX_CLOUD_RECOVERY_POINTS = 3
        const val CLOUD_INCOMING_DIR = "automatic_backups/cloud_incoming"
    }

    private val uploadMutex = Mutex()
    private val receiveMutex = Mutex()

    private val _state = MutableStateFlow(GoogleDriveBackupState())
    val state: StateFlow<GoogleDriveBackupState> = _state.asStateFlow()

    init {
        scope.launch(ioDispatcher) {
            settingsRepository.driveBackupRoleFlow.collect { role ->
                _state.update { it.copy(role = role) }
            }
        }

        scope.launch(ioDispatcher) {
            settingsRepository.driveAccountEmailFlow.collect { email ->
                googleDriveClient.setAccountEmail(email)
                _state.update { it.copy(connectedAccountEmail = email) }
            }
        }

        scope.launch(ioDispatcher) {
            settingsRepository.drivePendingUploadPathFlow.collect { path ->
                _state.update { it.copy(pendingUploadPath = path) }
            }
        }

        scope.launch(ioDispatcher) {
            settingsRepository.driveLastUploadedEpochMsFlow.collect { epochMs ->
                _state.update {
                    it.copy(
                        lastUploadEpochMs = epochMs,
                        formattedLastUpload = epochMs?.let(::formatTimestamp),
                    )
                }
            }
        }

        scope.launch(ioDispatcher) {
            settingsRepository.driveLastUploadedFingerprintFlow.collect { fp ->
                _state.update { it.copy(lastUploadedFingerprint = fp) }
            }
        }

        scope.launch(ioDispatcher) {
            settingsRepository.driveDownloadedSnapshotPathFlow.collect { path ->
                val file = path?.let { File(it) }
                if (file != null && file.exists()) {
                    val ts = settingsRepository.driveDownloadedSnapshotTimestampFlow.first()
                        ?: file.lastModified()
                    val snapshot = AutomaticBackupSnapshot(
                        file = file,
                        fileName = file.name.removePrefix("cloud_ready_"),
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
            settingsRepository.driveLastStatusMessageFlow.collect { msg ->
                _state.update { it.copy(statusMessage = msg) }
            }
        }

        scope.launch(ioDispatcher) {
            settingsRepository.driveLastErrorMessageFlow.collect { err ->
                _state.update { it.copy(errorMessage = err) }
            }
        }

        // Register callback with AutomaticBackupManager to react to new snapshots
        automaticBackupManager.addSnapshotCreatedListener { snapshot ->
            onNewSnapshotCreated(snapshot)
        }
    }

    fun getSignInIntent(): Intent {
        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestScopes(Scope(GoogleDriveClientImpl.DRIVE_APPDATA_SCOPE))
            .build()
        return GoogleSignIn.getClient(context, gso).signInIntent
    }

    fun setRole(role: DriveBackupRole) {
        _state.update { it.copy(role = role) }
        scope.launch(ioDispatcher) {
            settingsRepository.updateDriveBackupRole(role)
            if (role == DriveBackupRole.SENDER && _state.value.isConnected) {
                val pending = settingsRepository.drivePendingUploadPathFlow.first()
                if (pending == null || !File(pending).exists()) {
                    queueLatestLocalSnapshotForUpload()
                } else {
                    DriveBackupUploadWorker.enqueue(context)
                    launch { uploadPendingSnapshotInternal() }
                }
            } else if (role == DriveBackupRole.RECEIVER && _state.value.isConnected) {
                checkForIncomingBackups()
            }
        }
    }

    fun onAccountConnected(email: String) {
        _state.update { it.copy(connectedAccountEmail = email) }
        scope.launch(ioDispatcher) {
            settingsRepository.updateDriveAccountEmail(email)
            googleDriveClient.setAccountEmail(email)
            val connectedMsg = resolveLocalizedString(R.string.drive_backup_connected_as, email)
            settingsRepository.updateDriveSyncStatus(statusMessage = connectedMsg, errorMessage = null)
            _state.update {
                it.copy(
                    statusMessage = connectedMsg,
                    errorMessage = null,
                )
            }
            if (_state.value.role == DriveBackupRole.SENDER) {
                queueLatestLocalSnapshotForUpload()
            } else if (_state.value.role == DriveBackupRole.RECEIVER) {
                checkForIncomingBackups()
            }
        }
    }

    fun disconnect() {
        scope.launch(ioDispatcher) {
            googleDriveClient.signOut()
            settingsRepository.updateDriveAccountEmail(null)
            val notConnectedMsg = resolveLocalizedString(R.string.drive_backup_not_connected)
            settingsRepository.updateDriveSyncStatus(statusMessage = notConnectedMsg, errorMessage = null)
            _state.update {
                it.copy(
                    connectedAccountEmail = null,
                    statusMessage = notConnectedMsg,
                    errorMessage = null,
                )
            }
        }
    }

    fun onAppOpened() {
        if (!BuildConfig.DEBUG) return
        scope.launch(ioDispatcher) {
            val email = settingsRepository.driveAccountEmailFlow.first()
            val role = settingsRepository.driveBackupRoleFlow.first()
            if (email.isNullOrBlank()) return@launch

            if (role == DriveBackupRole.RECEIVER) {
                Log.d(TAG, "App opened in RECEIVER mode; checking Drive for new backups...")
                checkForIncomingBackups()
            } else if (role == DriveBackupRole.SENDER) {
                val pendingPath = settingsRepository.drivePendingUploadPathFlow.first()
                if (pendingPath != null && File(pendingPath).exists()) {
                    Log.d(TAG, "App opened in SENDER mode with pending upload; triggering upload...")
                    DriveBackupUploadWorker.enqueue(context)
                    uploadPendingSnapshotInternal()
                }
            }
        }
    }

    fun onNewSnapshotCreated(snapshot: AutomaticBackupSnapshot) {
        if (!BuildConfig.DEBUG) return
        val path = snapshot.file.absolutePath
        val role = _state.value.role
        val isConnected = _state.value.isConnected
        if (role == DriveBackupRole.SENDER && isConnected) {
            _state.update { it.copy(pendingUploadPath = path) }
        }
        scope.launch(ioDispatcher) {
            val currentRole = _state.value.role.takeIf { it != DriveBackupRole.NONE }
                ?: settingsRepository.driveBackupRoleFlow.first()
            val email = _state.value.connectedAccountEmail
                ?: settingsRepository.driveAccountEmailFlow.first()
            if (currentRole != DriveBackupRole.SENDER || email.isNullOrBlank()) {
                Log.d(TAG, "Snapshot created but device is not configured as SENDER with connected Drive; skipping upload.")
                return@launch
            }
            Log.i(TAG, "New snapshot created (${snapshot.fileName}); queueing for background upload.")
            queueSnapshotForUpload(path)
        }
    }

    fun queueLatestLocalSnapshotForUpload() {
        scope.launch(ioDispatcher) {
            val role = settingsRepository.driveBackupRoleFlow.first()
            val email = settingsRepository.driveAccountEmailFlow.first()
            if (role != DriveBackupRole.SENDER || email.isNullOrBlank()) {
                return@launch
            }

            val existingSnapshots = automaticBackupManager.getSnapshots()
            val latest = existingSnapshots.firstOrNull()
            if (latest != null) {
                Log.i(TAG, "Queueing latest existing local snapshot (${latest.fileName}) for cloud upload.")
                queueSnapshotForUpload(latest.file.absolutePath)
            }
        }
    }

    fun queueSnapshotForUpload(filePath: String) {
        _state.update { it.copy(pendingUploadPath = filePath) }
        scope.launch(ioDispatcher) {
            settingsRepository.updateDrivePendingUploadPath(filePath)
            DriveBackupUploadWorker.enqueue(context)
            launch {
                uploadPendingSnapshotInternal()
            }
        }
    }

    suspend fun uploadPendingSnapshotInternal(): Result<DriveSnapshotMetadata?> = withContext(ioDispatcher) {
        uploadMutex.lock()
        try {
            val role = _state.value.role.takeIf { it != DriveBackupRole.NONE }
                ?: settingsRepository.driveBackupRoleFlow.first()
            val email = _state.value.connectedAccountEmail
                ?: settingsRepository.driveAccountEmailFlow.first()
            if (role != DriveBackupRole.SENDER || email.isNullOrBlank()) {
                return@withContext Result.success(null)
            }

            val pendingPath = _state.value.pendingUploadPath
                ?: settingsRepository.drivePendingUploadPathFlow.first()
            if (pendingPath.isNullOrBlank()) {
                return@withContext Result.success(null)
            }

            val file = File(pendingPath)
            if (!file.exists() || file.length() <= 0L) {
                Log.w(TAG, "Pending upload file $pendingPath does not exist or is empty; clearing pending state")
                settingsRepository.updateDrivePendingUploadPath(null)
                _state.update { it.copy(pendingUploadPath = null) }
                return@withContext Result.success(null)
            }

            val candidateFingerprint = runCatching {
                BackupFingerprintCalculator.computeZipFingerprint(file)
            }.getOrElse { err ->
                Log.e(TAG, "Failed to compute fingerprint for candidate upload file", err)
                return@withContext Result.failure(err)
            }

            _state.update {
                it.copy(
                    isUploading = true,
                    statusMessage = resolveLocalizedString(R.string.drive_backup_uploading),
                    errorMessage = null,
                )
            }

            // 1. Idempotency check: check if this file/fingerprint already exists in Drive appDataFolder
            val listResult = googleDriveClient.listSnapshots()
            if (listResult.isFailure) {
                val error = listResult.exceptionOrNull()
                handleError(error)
                return@withContext Result.failure(error ?: IOException("Failed to list cloud snapshots"))
            }

            val remoteList = listResult.getOrThrow()
            val existingRemote = remoteList.firstOrNull {
                it.fingerprint == candidateFingerprint || it.fileName == file.name
            }

            if (existingRemote != null) {
                Log.i(TAG, "Snapshot already exists in cloud (id: ${existingRemote.fileId}); idempotency check satisfied.")
                val now = System.currentTimeMillis()
                settingsRepository.updateDrivePendingUploadPath(null)
                settingsRepository.updateDriveLastUploadedSnapshot(candidateFingerprint, now)
                val upToDateMsg = resolveLocalizedString(R.string.drive_backup_status_up_to_date)
                settingsRepository.updateDriveSyncStatus(statusMessage = upToDateMsg, errorMessage = null)
                _state.update {
                    it.copy(
                        isUploading = false,
                        pendingUploadPath = null,
                        lastUploadEpochMs = now,
                        formattedLastUpload = formatTimestamp(now),
                        lastUploadedFingerprint = candidateFingerprint,
                        statusMessage = upToDateMsg,
                        errorMessage = null,
                    )
                }
                return@withContext Result.success(existingRemote)
            }

            // 2. Upload snapshot
            val timestamp = extractSnapshotTimestamp(file.name)
            val uploadResult = googleDriveClient.uploadSnapshot(
                file = file,
                fileName = file.name,
                fingerprint = candidateFingerprint,
                timestampEpochMs = timestamp,
            )

            if (uploadResult.isFailure) {
                val error = uploadResult.exceptionOrNull()
                handleError(error)
                return@withContext Result.failure(error ?: IOException("Failed to upload snapshot to Drive"))
            }

            val metadata = uploadResult.getOrThrow()
            Log.i(TAG, "Uploaded snapshot to cloud successfully: ${metadata.fileName} (id: ${metadata.fileId})")

            val uploadTime = System.currentTimeMillis()
            settingsRepository.updateDrivePendingUploadPath(null)
            settingsRepository.updateDriveLastUploadedSnapshot(candidateFingerprint, uploadTime)
            val formatted = formatTimestamp(uploadTime)
            val completedMsg = resolveLocalizedString(R.string.drive_backup_last_upload, formatted)
            settingsRepository.updateDriveSyncStatus(statusMessage = completedMsg, errorMessage = null)

            _state.update {
                it.copy(
                    isUploading = false,
                    pendingUploadPath = null,
                    lastUploadEpochMs = uploadTime,
                    formattedLastUpload = formatted,
                    lastUploadedFingerprint = candidateFingerprint,
                    statusMessage = completedMsg,
                    errorMessage = null,
                )
            }

            // 3. Prune cloud recovery points, keeping max 3 most recent
            pruneCloudSnapshots(MAX_CLOUD_RECOVERY_POINTS)

            Result.success(metadata)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            Log.e(TAG, "Exception during snapshot upload", e)
            handleError(e)
            Result.failure(e)
        } finally {
            _state.update { it.copy(isUploading = false) }
            uploadMutex.unlock()
        }
    }

    private suspend fun pruneCloudSnapshots(keepCount: Int) {
        val listResult = googleDriveClient.listSnapshots()
        if (listResult.isFailure) return
        val snapshots = listResult.getOrThrow()
        if (snapshots.size > keepCount) {
            val toDelete = snapshots.drop(keepCount)
            for (snapshot in toDelete) {
                Log.i(TAG, "Pruning old cloud snapshot: ${snapshot.fileName} (id: ${snapshot.fileId})")
                googleDriveClient.deleteSnapshot(snapshot.fileId)
            }
        }
    }

    suspend fun checkForIncomingBackups() = withContext(ioDispatcher) {
        receiveMutex.lock()
        try {
            val role = _state.value.role.takeIf { it != DriveBackupRole.NONE }
                ?: settingsRepository.driveBackupRoleFlow.first()
            val email = _state.value.connectedAccountEmail
                ?: settingsRepository.driveAccountEmailFlow.first()
            if (role != DriveBackupRole.RECEIVER || email.isNullOrBlank()) {
                return@withContext
            }

            _state.update {
                it.copy(
                    isChecking = true,
                    statusMessage = resolveLocalizedString(R.string.drive_backup_checking),
                    errorMessage = null,
                )
            }

            val listResult = googleDriveClient.listSnapshots()
            if (listResult.isFailure) {
                val error = listResult.exceptionOrNull()
                handleError(error)
                return@withContext
            }

            val cloudSnapshots = listResult.getOrThrow()
            if (cloudSnapshots.isEmpty()) {
                val emptyMsg = resolveLocalizedString(R.string.drive_backup_status_no_cloud_backups)
                settingsRepository.updateDriveSyncStatus(statusMessage = emptyMsg, errorMessage = null)
                _state.update { it.copy(statusMessage = emptyMsg, isChecking = false) }
                return@withContext
            }

            val latestCloud = cloudSnapshots.first()
            val lastDownloadedId = settingsRepository.driveLastDownloadedFileIdFlow.first()
            val currentDownloadedPath = settingsRepository.driveDownloadedSnapshotPathFlow.first()

            if (latestCloud.fileId == lastDownloadedId &&
                currentDownloadedPath != null &&
                File(currentDownloadedPath).exists()
            ) {
                val readyMsg = resolveLocalizedString(
                    R.string.drive_backup_ready_desc,
                    formatTimestamp(latestCloud.timestampEpochMs),
                )
                val snapshot = AutomaticBackupSnapshot(
                    file = File(currentDownloadedPath),
                    fileName = latestCloud.fileName,
                    timestampEpochMs = latestCloud.timestampEpochMs,
                    formattedTimestamp = formatTimestamp(latestCloud.timestampEpochMs),
                    sizeBytes = File(currentDownloadedPath).length(),
                )
                _state.update {
                    it.copy(
                        isChecking = false,
                        downloadedSnapshot = snapshot,
                        downloadedSnapshotTimestampMs = latestCloud.timestampEpochMs,
                        formattedDownloadedSnapshotTimestamp = formatTimestamp(latestCloud.timestampEpochMs),
                        statusMessage = readyMsg,
                        errorMessage = null,
                    )
                }
                return@withContext
            }

            // Download latest completed snapshot to a temporary file
            _state.update {
                it.copy(
                    isChecking = false,
                    isDownloading = true,
                    statusMessage = resolveLocalizedString(R.string.drive_backup_downloading),
                )
            }

            val incomingDir = File(context.filesDir, CLOUD_INCOMING_DIR).apply { mkdirs() }
            incomingDir.listFiles { f -> f.name.endsWith(".tmp") }?.forEach { it.delete() }

            val tempFile = File(incomingDir, "cloud_download_${latestCloud.timestampEpochMs}.zip.tmp")
            val targetFile = File(incomingDir, "cloud_ready_${latestCloud.fileName}")

            val downloadResult = googleDriveClient.downloadSnapshot(latestCloud.fileId, tempFile)
            if (downloadResult.isFailure) {
                tempFile.delete()
                val error = downloadResult.exceptionOrNull()
                handleError(error)
                return@withContext
            }

            // Verify archive integrity before exposing for restore
            val verifiedFingerprint = runCatching {
                BackupFingerprintCalculator.computeZipFingerprint(tempFile)
            }.getOrNull()

            if (verifiedFingerprint == null || tempFile.length() <= 0L) {
                tempFile.delete()
                val invalidErr = resolveLocalizedString(R.string.drive_backup_error_download)
                settingsRepository.updateDriveSyncStatus(statusMessage = null, errorMessage = invalidErr)
                _state.update { it.copy(isDownloading = false, errorMessage = invalidErr) }
                return@withContext
            }

            if (targetFile.exists()) {
                targetFile.delete()
            }
            val renamed = tempFile.renameTo(targetFile)
            if (!renamed) {
                tempFile.delete()
                throw IOException("Failed to rename temporary download to target snapshot file")
            }

            settingsRepository.updateDriveDownloadedSnapshot(
                path = targetFile.absolutePath,
                timestampMs = latestCloud.timestampEpochMs,
                fingerprint = verifiedFingerprint,
                fileId = latestCloud.fileId,
            )

            val readyMsg = resolveLocalizedString(
                R.string.drive_backup_ready_desc,
                formatTimestamp(latestCloud.timestampEpochMs),
            )
            settingsRepository.updateDriveSyncStatus(statusMessage = readyMsg, errorMessage = null)

            val snapshot = AutomaticBackupSnapshot(
                file = targetFile,
                fileName = latestCloud.fileName,
                timestampEpochMs = latestCloud.timestampEpochMs,
                formattedTimestamp = formatTimestamp(latestCloud.timestampEpochMs),
                sizeBytes = targetFile.length(),
            )

            _state.update {
                it.copy(
                    isDownloading = false,
                    downloadedSnapshot = snapshot,
                    downloadedSnapshotTimestampMs = latestCloud.timestampEpochMs,
                    formattedDownloadedSnapshotTimestamp = formatTimestamp(latestCloud.timestampEpochMs),
                    statusMessage = readyMsg,
                    errorMessage = null,
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            Log.e(TAG, "Exception checking or downloading cloud backups", e)
            handleError(e)
        } finally {
            _state.update { it.copy(isChecking = false, isDownloading = false) }
            receiveMutex.unlock()
        }
    }

    suspend fun restoreDownloadedSnapshot(): Boolean = withContext(ioDispatcher) {
        val currentSnapshot = _state.value.downloadedSnapshot
            ?: return@withContext false

        val success = automaticBackupManager.restoreSnapshot(currentSnapshot)
        if (success) {
            settingsRepository.updateDriveDownloadedSnapshot(
                path = null,
                timestampMs = null,
                fingerprint = null,
                fileId = _state.value.downloadedSnapshot?.fileName,
            )
            val successMsg = resolveLocalizedString(R.string.auto_backup_restore_completed)
            settingsRepository.updateDriveSyncStatus(statusMessage = successMsg, errorMessage = null)
            _state.update {
                it.copy(
                    downloadedSnapshot = null,
                    downloadedSnapshotTimestampMs = null,
                    formattedDownloadedSnapshotTimestamp = null,
                    statusMessage = successMsg,
                    errorMessage = null,
                )
            }
            true
        } else {
            // Keep the downloaded snapshot available for retry!
            val retryMsg = resolveLocalizedString(R.string.drive_backup_restore_failed_retry)
            settingsRepository.updateDriveSyncStatus(statusMessage = null, errorMessage = retryMsg)
            _state.update {
                it.copy(errorMessage = retryMsg)
            }
            false
        }
    }

    fun isRetryableError(throwable: Throwable?): Boolean {
        if (throwable == null) return false
        return throwable is UnknownHostException ||
            throwable is SocketTimeoutException ||
            throwable is ConnectException ||
            (throwable is IOException && throwable.message?.contains("401") != true)
    }

    private suspend fun handleError(throwable: Throwable?) {
        val errorMsg = if (isRetryableError(throwable)) {
            resolveLocalizedString(R.string.drive_backup_error_network)
        } else if (throwable?.message?.contains("auth", ignoreCase = true) == true ||
            throwable?.message?.contains("401") == true ||
            throwable?.message?.contains("Google account", ignoreCase = true) == true
        ) {
            resolveLocalizedString(R.string.drive_backup_error_auth)
        } else {
            throwable?.message ?: resolveLocalizedString(R.string.auto_backup_failed)
        }

        settingsRepository.updateDriveSyncStatus(statusMessage = null, errorMessage = errorMsg)
        _state.update {
            it.copy(
                isUploading = false,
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

    private fun formatTimestamp(epochMs: Long): String {
        val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        return dateFormat.format(Date(epochMs))
    }

    private suspend fun resolveLocalizedString(@StringRes resId: Int, vararg args: Any): String {
        return runCatching {
            val localizedContext = if (settingsRepository.hasExplicitInterfaceLanguagePreference()) {
                LocaleHelper.createLocalizedContext(
                    context,
                    settingsRepository.interfaceLanguageCodeFlow.first(),
                )
            } else {
                context
            }
            if (args.isEmpty()) {
                localizedContext.getString(resId) ?: "StringRes $resId"
            } else {
                localizedContext.getString(resId, *args) ?: "StringRes $resId"
            }
        }.getOrDefault("StringRes $resId")
    }
}
