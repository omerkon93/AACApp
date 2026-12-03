package com.kon.myaacapp.service.backup

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import android.util.Log
import androidx.annotation.StringRes
import com.kon.myaacapp.R
import com.kon.myaacapp.core.locale.LocaleHelper
import com.kon.myaacapp.data.repository.ProfileRepository
import com.kon.myaacapp.data.repository.SettingsRepository
import com.kon.myaacapp.domain.entitlement.FamilyEntitlementProvider
import com.kon.myaacapp.domain.model.UserProfile
import com.kon.myaacapp.domain.role.RoleAccessDeniedException
import com.kon.myaacapp.domain.role.RoleSessionManager
import com.kon.myaacapp.service.backup.onedrive.OneDriveSignInRequiredException
import com.kon.myaacapp.service.seat.CaregiverSeatManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/**
 * Orchestrates Milestone 1 & 2 Family Plus board sharing:
 * - Caregiver-only therapist profile import (for review without auto-publishing),
 *   single-profile export, explicit board publication (`BoardPublicationRecord`),
 *   and read-only child device folder + profile assignment.
 * - Child-accessible non-blocking "Get latest board" (`getLatestBoardForChild`)
 *   that strictly matches `profileId` + explicit publication revision and updates
 *   only the assigned profile while leaving other profiles, app settings, and
 *   active profile selection untouched.
 */
class BoardSharingManager(
    private val context: Context,
    private val storageClient: SharedFolderStorageClient,
    private val scopedProfilePackageService: ScopedProfilePackageService,
    private val profileRepository: ProfileRepository,
    private val settingsRepository: SettingsRepository,
    private val familyEntitlementProvider: FamilyEntitlementProvider,
    private val roleSessionManager: RoleSessionManager,
    private val caregiverSeatManager: CaregiverSeatManager? = null,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val uriParser: (String) -> Uri = { it.toUri() },
    private val nowEpochMsProvider: () -> Long = { System.currentTimeMillis() },
) {
    private val publishMutex = Mutex()
    private val childUpdateMutex = Mutex()
    private var offeredChildPublication: Pair<String, BoardPublicationRecord>? = null

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val _childState = MutableStateFlow(ChildBoardUiState())
    val childState: StateFlow<ChildBoardUiState> = _childState.asStateFlow()
    val familyEntitlementState = familyEntitlementProvider.entitlementState
    val canUseChildUpdates: Boolean
        get() = familyEntitlementState.value.hasFamilyEntitlement

    private val _caregiverState = MutableStateFlow(CaregiverBoardSharingState())
    val caregiverState: StateFlow<CaregiverBoardSharingState> = _caregiverState.asStateFlow()

    init {
        scope.launch(ioDispatcher) {
            combine(
                settingsRepository.childSharedFolderUriFlow,
                settingsRepository.childSharedFolderDisplayNameFlow,
                settingsRepository.childSharedFolderAccessRevokedFlow,
                settingsRepository.childAssignedProfileIdFlow,
                settingsRepository.childAssignedProfileNameFlow,
            ) { folderUri, folderName, revoked, assignedId, assignedName ->
                ChildConfigSnapshot(
                    folderUri = folderUri,
                    folderDisplayName = folderName,
                    isAccessRevoked = revoked,
                    assignedProfileId = assignedId,
                    assignedProfileName = assignedName,
                )
            }.collect { cfg ->
                val appliedMap = readAppliedPublicationsMap()
                val applied = cfg.assignedProfileId?.let { appliedMap[it] }
                _childState.update { current ->
                    val nextStatus = when {
                        cfg.folderUri.isNullOrBlank() || cfg.assignedProfileId.isNullOrBlank() ->
                            ChildBoardSyncStatus.NOT_CONFIGURED
                        cfg.isAccessRevoked ->
                            ChildBoardSyncStatus.ACCESS_REVOKED
                        current.syncStatus == ChildBoardSyncStatus.NOT_CONFIGURED ->
                            ChildBoardSyncStatus.IDLE
                        else -> current.syncStatus
                    }
                    current.copy(
                        folderUri = cfg.folderUri,
                        folderDisplayName = cfg.folderDisplayName,
                        isAccessRevoked = cfg.isAccessRevoked,
                        assignedProfileId = cfg.assignedProfileId,
                        assignedProfileName = cfg.assignedProfileName,
                        appliedRevision = applied?.appliedRevision,
                        syncStatus = nextStatus,
                    )
                }
            }
        }

        scope.launch(ioDispatcher) {
            settingsRepository.childAppliedPublicationsJsonFlow.collect {
                val assignedId = _childState.value.assignedProfileId
                val applied = assignedId?.let { id -> readAppliedPublicationsMap()[id] }
                _childState.update { it.copy(appliedRevision = applied?.appliedRevision) }
            }
        }

        scope.launch(ioDispatcher) {
            settingsRepository.localPublishedRevisionsJsonFlow.collect {
                val revisions = readLocalPublishedRevisionsMap()
                _caregiverState.update { it.copy(publishedRevisionsByProfile = revisions) }
            }
        }

        scope.launch(ioDispatcher) {
            combine(
                settingsRepository.localPublishedBoardsJsonFlow,
                settingsRepository.sharedFolderUriFlow,
                settingsRepository.sharedFolderAccessRevokedFlow,
                settingsRepository.googleDriveBoardUploadFlow,
            ) { _, folderUri, revoked, googleDrive ->
                (googleDrive.folderUri?.takeIf { googleDrive.allowMobileData } ?: folderUri?.takeUnless { revoked }) to googleDrive
            }.collect { (folderUri, googleDrive) ->
                _caregiverState.update {
                    it.copy(
                        googleDriveBoardFolderName = googleDrive.folderUri?.let(uriParser)?.getQueryParameter("name"),
                        allowGoogleDriveBoardMobileData = googleDrive.allowMobileData,
                    )
                }
                refreshCaregiverPublishedSummaries(folderUriStr = folderUri)
            }
        }

        scope.launch(ioDispatcher) {
            combine(
                settingsRepository.childSharedFolderUriFlow,
                settingsRepository.childSharedFolderAccessRevokedFlow,
            ) { folderUri, revoked ->
                folderUri to revoked
            }.collect { (folderUri, revoked) ->
                if (folderUri.isNullOrBlank() || revoked) {
                    _caregiverState.update {
                        it.copy(availablePublishedBoardsInChildFolder = emptyList())
                    }
                } else {
                    val treeUri = runCatching { uriParser(folderUri) }.getOrNull()
                    if (treeUri != null &&
                        runCatching {
                            storageClient.hasPersistedPermission(treeUri, writeRequired = false)
                        }.getOrDefault(false)
                    ) {
                        val boards = listPublishedBoardsInFolder(treeUri)
                        _caregiverState.update {
                            it.copy(availablePublishedBoardsInChildFolder = boards)
                        }
                    } else {
                        _caregiverState.update {
                            it.copy(availablePublishedBoardsInChildFolder = emptyList())
                        }
                    }
                }
            }
        }
    }

    private data class ChildConfigSnapshot(
        val folderUri: String?,
        val folderDisplayName: String?,
        val isAccessRevoked: Boolean,
        val assignedProfileId: String?,
        val assignedProfileName: String?,
    )

    /**
     * Launches the Android folder picker requesting ONLY read permission so child
     * devices stay read-only wherever the storage provider supports it.
     */
    fun getChildReadOnlyFolderIntent(): Intent {
        return Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
            )
        }
    }

    fun clearCaregiverMessages() {
        _caregiverState.update { it.copy(statusMessage = null, errorMessage = null) }
    }

    fun clearChildMessages() {
        _childState.update { it.copy(statusMessage = null, errorMessage = null) }
    }

    suspend fun importTherapistProfile(uri: Uri): Result<UserProfile> = withContext(ioDispatcher) {
        runCatching {
            roleSessionManager.requireCaregiver("importTherapistProfile")
            _caregiverState.update {
                it.copy(isImportingTherapistProfile = true, statusMessage = null, errorMessage = null)
            }
            try {
                val imported = context.contentResolver.openInputStream(uri)?.use { stream ->
                    scopedProfilePackageService.importProfileForCaregiverReview(
                        inputStream = stream,
                        fileNameHint = uri.lastPathSegment,
                    ).getOrThrow()
                } ?: throw IOException("Unable to open selected profile file")

                val msg = resolveLocalizedString(
                    R.string.board_sharing_import_review_ready,
                    imported.profileName,
                )
                _caregiverState.update { it.copy(statusMessage = msg, errorMessage = null) }
                imported
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val errMsg = if (t is RoleAccessDeniedException) {
                    resolveLocalizedString(R.string.board_sharing_caregiver_only)
                } else {
                    resolveLocalizedString(R.string.board_sharing_import_failed)
                }
                _caregiverState.update { it.copy(statusMessage = null, errorMessage = errMsg) }
                throw t
            } finally {
                _caregiverState.update { it.copy(isImportingTherapistProfile = false) }
            }
        }
    }

    suspend fun importTherapistProfileFromStream(
        inputStream: InputStream,
        fileNameHint: String? = null,
    ): Result<UserProfile> = withContext(ioDispatcher) {
        runCatching {
            roleSessionManager.requireCaregiver("importTherapistProfile")
            val imported = scopedProfilePackageService.importProfileForCaregiverReview(
                inputStream = inputStream,
                fileNameHint = fileNameHint,
            ).getOrThrow()
            val msg = resolveLocalizedString(
                R.string.board_sharing_import_review_ready,
                imported.profileName,
            )
            _caregiverState.update { it.copy(statusMessage = msg, errorMessage = null) }
            imported
        }
    }

    suspend fun exportProfilePackage(
        profileId: String,
        destinationUri: Uri,
    ): Result<UserProfile> = withContext(ioDispatcher) {
        runCatching {
            roleSessionManager.requireCaregiver("exportProfilePackage")
            val tempExport = File(context.cacheDir, "profile_export_${UUID.randomUUID()}.zip")
            try {
                val exported = scopedProfilePackageService.exportSingleProfileArchive(
                    profileId = profileId,
                    targetFile = tempExport,
                ).getOrThrow()
                context.contentResolver.openOutputStream(destinationUri)?.use { out ->
                    tempExport.inputStream().buffered().use { input ->
                        input.copyTo(out)
                    }
                    out.flush()
                } ?: throw IOException("Unable to open output stream for $destinationUri")

                val msg = resolveLocalizedString(
                    R.string.board_sharing_export_profile_success,
                    exported.profileName,
                )
                _caregiverState.update { it.copy(statusMessage = msg, errorMessage = null) }
                exported
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val errMsg = resolveLocalizedString(R.string.board_sharing_export_profile_failed)
                _caregiverState.update { it.copy(statusMessage = null, errorMessage = errMsg) }
                throw t
            } finally {
                tempExport.delete()
            }
        }
    }

    suspend fun shareProfilePackage(profileId: String, fileName: String): Result<Uri> = withContext(ioDispatcher) {
        runCatching {
            roleSessionManager.requireCaregiver("shareProfilePackage")
            val cacheRoot = File(context.cacheDir, "profile_shares")
            val expiration = System.currentTimeMillis() - 24 * 60 * 60 * 1_000L
            cacheRoot.listFiles()?.filter { it.lastModified() < expiration }?.forEach { it.deleteRecursively() }
            val shareDirectory = File(cacheRoot, UUID.randomUUID().toString()).apply { mkdirs() }
            try {
                val file = File(shareDirectory, File(fileName).name)
                scopedProfilePackageService.exportSingleProfileArchive(profileId, file).getOrThrow()
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            } catch (error: Exception) {
                shareDirectory.deleteRecursively()
                throw error
            }
        }
    }

    /**
     * Explicitly publishes an approved board for [profileId] to the caregiver's shared folder.
     *
     * Requires:
     * 1. Caregiver role (`AppActorRole.CAREGIVER`)
     * 2. Active Family Plus entitlement (owner or invited caregiver seat; verified against backend if configured)
     * 3. Read/write access to the caregiver shared folder
     */
    suspend fun publishBoard(profileId: String): Result<BoardPublicationRecord> =
        withContext(ioDispatcher) {
            publishMutex.withLock {
                runCatching {
                    ensureCaregiverPublishAuthorized()

                    val googleDrive = settingsRepository.googleDriveBoardUploadFlow.first()
                    val nativeFolderUri = settingsRepository.sharedFolderUriFlow.first()
                    val directFolderUri = googleDrive.folderUri?.takeIf { googleDrive.allowMobileData }
                    val folderUriStr = directFolderUri ?: nativeFolderUri
                    if (folderUriStr.isNullOrBlank()) {
                        val msg = resolveLocalizedString(R.string.board_sharing_publish_folder_required)
                        _caregiverState.update { it.copy(statusMessage = null, errorMessage = msg) }
                        throw IllegalStateException(msg)
                    }

                    val treeUri = uriParser(folderUriStr)
                    if (!storageClient.hasPersistedPermission(treeUri, writeRequired = true)) {
                        val signInNeeded = storageClient.isSignInRequired(treeUri, writeRequired = true)
                        settingsRepository.updateSharedFolderAccessRevoked(true)
                        val msg = resolveLocalizedString(
                            if (signInNeeded) {
                                R.string.shared_folder_onedrive_sign_in_required
                            } else {
                                R.string.shared_folder_error_revoked
                            },
                        )
                        settingsRepository.updateSharedFolderSyncStatus(statusMessage = null, errorMessage = msg)
                        _caregiverState.update { it.copy(statusMessage = null, errorMessage = msg) }
                        throw if (signInNeeded) {
                            OneDriveSignInRequiredException(msg)
                        } else {
                            SharedFolderAccessRevokedException(msg)
                        }
                    }

                    _caregiverState.update {
                        it.copy(
                            isPublishing = true,
                            statusMessage = resolveLocalizedString(R.string.board_sharing_publishing),
                            errorMessage = null,
                        )
                    }

                    val tempArchive = File(context.cacheDir, "publish_stage_${UUID.randomUUID()}.zip")
                    try {
                        runCatching { storageClient.refreshFolder(treeUri) }

                        val existingRemoteRecord = findRemotePublicationForProfile(treeUri, profileId)
                        val nativeRevision = if (directFolderUri != null && nativeFolderUri != null) {
                            try {
                                findRemotePublicationForProfile(uriParser(nativeFolderUri), profileId)?.revision
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                null
                            }
                        } else null
                        val localRevisions = readLocalPublishedRevisionsMap().toMutableMap()
                        val nextRevision = maxOf(
                            existingRemoteRecord?.revision ?: 0L,
                            localRevisions[profileId] ?: 0L,
                            nativeRevision ?: 0L,
                        ) + 1L

                        val nowMs = nowEpochMsProvider()
                        val publicationId = UUID.randomUUID().toString()
                        val profileSnapshot = profileRepository.profiles.value.firstOrNull {
                            it.profileId == profileId
                        } ?: run {
                            profileRepository.reload()
                            profileRepository.profiles.value.firstOrNull { it.profileId == profileId }
                        } ?: throw IllegalArgumentException("Profile not found: $profileId")

                        val manifest = PublishedProfileManifest(
                            publicationId = publicationId,
                            profileId = profileSnapshot.profileId,
                            profileName = profileSnapshot.profileName,
                            revision = nextRevision,
                            publishedAtEpochMs = nowMs,
                            activeLanguageCode = LocaleHelper.normalize(
                                profileSnapshot.activeLanguageCode.ifBlank { "he" },
                            ),
                        )

                        val exportedProfile = scopedProfilePackageService.exportSingleProfileArchive(
                            profileId = profileId,
                            targetFile = tempArchive,
                            manifest = manifest,
                        ).getOrThrow()

                        val archiveSha256 = ScopedProfilePackageService.computeFileSha256(tempArchive)
                        val contentFp = BackupFingerprintCalculator.computeZipFingerprint(tempArchive)
                        val archiveFileName = BoardPublicationRecord.archiveFileNameForProfile(
                            profileId = exportedProfile.profileId,
                            revision = nextRevision,
                            publishedAtEpochMs = nowMs,
                        )
                        val recordFileName = if (directFolderUri != null) {
                            val publisher = treeUri.getQueryParameter("account").orEmpty()
                            val publisherKey = UUID.nameUUIDFromBytes(publisher.toByteArray(Charsets.UTF_8))
                            BoardPublicationRecord.recordFileNameForProfile("${exportedProfile.profileId}:myaac:$publisherKey")
                        } else {
                            BoardPublicationRecord.recordFileNameForProfile(exportedProfile.profileId)
                        }

                        // 1. Upload the complete board archive ZIP first
                        storageClient.writeFileFromLocal(
                            treeUri = treeUri,
                            fileName = archiveFileName,
                            mimeType = "application/zip",
                            sourceFile = tempArchive,
                        ).getOrThrow()

                        // 2. Write the authoritative publication record ONLY AFTER the archive is written
                        val publisherRole = familyEntitlementProvider.currentEntitlement()
                            .caregiverSeatRole
                            .name
                        val publicationRecord = BoardPublicationRecord(
                            publicationId = publicationId,
                            profileId = exportedProfile.profileId,
                            profileName = exportedProfile.profileName,
                            revision = nextRevision,
                            publishedAtEpochMs = nowMs,
                            archiveFileName = archiveFileName,
                            archiveSizeBytes = tempArchive.length(),
                            archiveSha256 = archiveSha256,
                            contentFingerprintSha256 = contentFp,
                            publisherRole = publisherRole,
                        )
                        storageClient.writeTextFile(
                            treeUri = treeUri,
                            fileName = recordFileName,
                            mimeType = "application/json",
                            content = json.encodeToString(publicationRecord),
                        ).getOrThrow()

                        // 3. Persist local revision counter and prune older archives for this profile
                        childUpdateMutex.withLock {
                            // The publisher already has the board that produced this archive.
                            rememberLocalPublication(publicationRecord)
                        }
                        localRevisions[exportedProfile.profileId] = nextRevision
                        writeLocalPublishedRevisionsMap(localRevisions)
                        val publishedSummary = PublishedBoardSummary(
                            profileId = exportedProfile.profileId,
                            profileName = exportedProfile.profileName,
                            revision = nextRevision,
                            publishedAtEpochMs = nowMs,
                        )
                        val localBoards = readLocalPublishedBoardsMap().toMutableMap()
                        localBoards[exportedProfile.profileId] = publishedSummary
                        writeLocalPublishedBoardsMap(localBoards)
                        pruneOldPublishedArchives(treeUri, exportedProfile.profileId)

                        val successMsg = resolveLocalizedString(
                            R.string.board_sharing_publish_success,
                            exportedProfile.profileName,
                            nextRevision,
                        )
                        _caregiverState.update {
                            it.copy(
                                isPublishing = false,
                                publishedRevisionsByProfile = localRevisions,
                                publishedBoardsByProfile = it.publishedBoardsByProfile +
                                    (exportedProfile.profileId to publishedSummary),
                                statusMessage = successMsg,
                                errorMessage = null,
                            )
                        }
                        publicationRecord
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        Log.e(TAG, "Board publication failed for $profileId", t)
                        val errMsg = when (t) {
                            is RoleAccessDeniedException ->
                                resolveLocalizedString(R.string.board_sharing_caregiver_only)
                            is GoogleDriveBoardAuthorizationRequired ->
                                resolveLocalizedString(R.string.google_drive_board_authorization_required)
                            is OneDriveSignInRequiredException -> {
                                settingsRepository.updateSharedFolderAccessRevoked(true)
                                val m = resolveLocalizedString(R.string.shared_folder_onedrive_sign_in_required)
                                settingsRepository.updateSharedFolderSyncStatus(statusMessage = null, errorMessage = m)
                                m
                            }
                            is SharedFolderAccessRevokedException, is SecurityException -> {
                                settingsRepository.updateSharedFolderAccessRevoked(true)
                                val m = resolveLocalizedString(R.string.shared_folder_error_revoked)
                                settingsRepository.updateSharedFolderSyncStatus(statusMessage = null, errorMessage = m)
                                m
                            }
                            else -> t.message?.takeIf { it.isNotBlank() }
                                ?: resolveLocalizedString(R.string.board_sharing_publish_failed)
                        }
                        _caregiverState.update { it.copy(statusMessage = null, errorMessage = errMsg) }
                        throw t
                    } finally {
                        tempArchive.delete()
                        _caregiverState.update { it.copy(isPublishing = false) }
                    }
                }
            }
        }

    /**
     * Connects the child's device to a shared folder in read-only mode (`writeRequired = false`).
     * Strictly caregiver-only.
     */
    suspend fun onChildFolderSelected(treeUri: Uri): Result<String> = withContext(ioDispatcher) {
        runCatching {
            roleSessionManager.requireCaregiver("connectChildSharedFolder")
            check(canUseChildUpdates) { resolveLocalizedString(R.string.child_board_family_required) }
            _caregiverState.update {
                it.copy(isConfiguringChildFolder = true, statusMessage = null, errorMessage = null)
            }
            try {
                val displayName = storageClient.takePersistableFolderPermission(
                    treeUri = treeUri,
                    writeRequired = false,
                ).getOrThrow()
                check(storageClient.hasPersistedPermission(treeUri, writeRequired = false)) {
                    "Read permission was not persisted for child shared folder"
                }

                runCatching { storageClient.refreshFolder(treeUri) }
                val publishedBoards = listPublishedBoardsInFolder(treeUri)

                settingsRepository.updateChildSharedFolderConfig(
                    uri = treeUri.toString(),
                    displayName = displayName,
                    accessRevoked = false,
                )

                val connectedMsg = resolveLocalizedString(
                    R.string.board_sharing_child_folder_connected,
                    displayName,
                )
                _childState.update {
                    it.copy(
                        folderUri = treeUri.toString(),
                        folderDisplayName = displayName,
                        isAccessRevoked = false,
                        isSignInRequired = false,
                        errorMessage = null,
                    )
                }
                _caregiverState.update {
                    it.copy(
                        isConfiguringChildFolder = false,
                        availablePublishedBoardsInChildFolder = publishedBoards,
                        statusMessage = connectedMsg,
                        errorMessage = null,
                    )
                }

                if (!_childState.value.assignedProfileId.isNullOrBlank()) {
                    checkChildUpdateAvailability()
                }

                displayName
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val errMsg = when (t) {
                    is RoleAccessDeniedException ->
                        resolveLocalizedString(R.string.board_sharing_caregiver_only)
                    is OneDriveSignInRequiredException ->
                        resolveLocalizedString(R.string.shared_folder_onedrive_sign_in_required)
                    is SharedFolderAccessRevokedException ->
                        resolveLocalizedString(R.string.shared_folder_error_revoked)
                    else ->
                        resolveLocalizedString(R.string.shared_folder_setup_error)
                }
                _caregiverState.update { it.copy(statusMessage = null, errorMessage = errMsg) }
                throw t
            } finally {
                _caregiverState.update { it.copy(isConfiguringChildFolder = false) }
            }
        }
    }

    suspend fun refreshAvailablePublishedBoardsInChildFolder(): Result<List<PublishedBoardSummary>> =
        withContext(ioDispatcher) {
            runCatching {
                roleSessionManager.requireCaregiver("refreshChildFolderBoards")
                check(canUseChildUpdates) { resolveLocalizedString(R.string.child_board_family_required) }
                val folderUriStr = settingsRepository.childSharedFolderUriFlow.first()
                    ?.takeIf { it.isNotBlank() }
                    ?: run {
                        _caregiverState.update {
                            it.copy(availablePublishedBoardsInChildFolder = emptyList())
                        }
                        return@runCatching emptyList()
                    }
                val treeUri = uriParser(folderUriStr)
                if (!storageClient.hasPersistedPermission(treeUri, writeRequired = false)) {
                    val signInNeeded = storageClient.isSignInRequired(treeUri, writeRequired = false)
                    markChildAccessRevoked(signInRequired = signInNeeded)
                    _caregiverState.update {
                        it.copy(availablePublishedBoardsInChildFolder = emptyList())
                    }
                    return@runCatching emptyList()
                }
                runCatching { storageClient.refreshFolder(treeUri) }
                val boards = listPublishedBoardsInFolder(treeUri)
                _caregiverState.update {
                    it.copy(availablePublishedBoardsInChildFolder = boards)
                }
                boards
            }
        }

    suspend fun assignChildProfile(
        profileId: String,
        profileName: String,
    ): Result<Unit> = withContext(ioDispatcher) {
        runCatching {
            roleSessionManager.requireCaregiver("assignChildProfile")
            check(canUseChildUpdates) { resolveLocalizedString(R.string.child_board_family_required) }
            val trimmedId = profileId.trim()
            val trimmedName = profileName.trim().ifEmpty { trimmedId }
            require(trimmedId.isNotEmpty()) { "Assigned profileId must not be blank" }

            settingsRepository.updateChildAssignedProfile(
                profileId = trimmedId,
                profileName = trimmedName,
            )
            val applied = readAppliedPublicationsMap()[trimmedId]
            val folderUri = settingsRepository.childSharedFolderUriFlow.first()
            val setupDoneMsg = resolveLocalizedString(
                R.string.board_sharing_child_setup_complete,
                trimmedName,
            )
            _caregiverState.update { it.copy(statusMessage = setupDoneMsg, errorMessage = null) }
            _childState.update {
                it.copy(
                    assignedProfileId = trimmedId,
                    assignedProfileName = trimmedName,
                    appliedRevision = applied?.appliedRevision,
                    availableRemoteRevision = null,
                    syncStatus = if (!folderUri.isNullOrBlank()) {
                        ChildBoardSyncStatus.IDLE
                    } else {
                        ChildBoardSyncStatus.NOT_CONFIGURED
                    },
                    statusMessage = null,
                    errorMessage = null,
                )
            }
            if (!folderUri.isNullOrBlank()) {
                checkChildUpdateAvailability()
            }
        }
    }

    suspend fun clearChildSetup(): Result<Unit> = withContext(ioDispatcher) {
        runCatching {
            roleSessionManager.requireCaregiver("clearChildSetup")
            settingsRepository.updateChildSharedFolderConfig(
                uri = null,
                displayName = null,
                accessRevoked = false,
            )
            settingsRepository.updateChildAssignedProfile(
                profileId = null,
                profileName = null,
            )
            val clearedMsg = resolveLocalizedString(R.string.board_sharing_child_setup_cleared)
            _caregiverState.update {
                it.copy(
                    availablePublishedBoardsInChildFolder = emptyList(),
                    statusMessage = clearedMsg,
                    errorMessage = null,
                )
            }
            _childState.value = ChildBoardUiState()
        }
    }

    /**
     * Checks whether a newer published board revision exists in the child's shared folder
     * for the assigned `profileId`. Safe to invoke from child mode without blocking the board.
     */
    suspend fun checkChildUpdateAvailability(
        reportAccessError: Boolean = true,
    ): ChildBoardSyncStatus = checkChildUpdateAvailability(reportAccessError, emptyList())

    suspend fun refreshChildUpdateAvailability(): ChildBoardSyncStatus =
        checkChildUpdateAvailability(false, MANUAL_REFRESH_RETRY_DELAYS_MS)

    private suspend fun checkChildUpdateAvailability(
        reportAccessError: Boolean,
        retryDelays: List<Long>,
    ): ChildBoardSyncStatus = withContext(ioDispatcher) {
        childUpdateMutex.withLock {
            if (!canUseChildUpdates) return@withLock ChildBoardSyncStatus.SUBSCRIPTION_REQUIRED
            val folderUriStr = settingsRepository.childSharedFolderUriFlow.first()
            val assignedProfileId = settingsRepository.childAssignedProfileIdFlow.first()
            if (folderUriStr.isNullOrBlank() || assignedProfileId.isNullOrBlank()) {
                offeredChildPublication = null
                _childState.update {
                    it.copy(syncStatus = ChildBoardSyncStatus.NOT_CONFIGURED, isChecking = false)
                }
                return@withLock ChildBoardSyncStatus.NOT_CONFIGURED
            }

            val treeUri = uriParser(folderUriStr)
            if (!storageClient.hasPersistedPermission(treeUri, writeRequired = false)) {
                val signInNeeded = storageClient.isSignInRequired(treeUri, writeRequired = false)
                markChildAccessRevoked(reportAccessError, signInRequired = signInNeeded)
                return@withLock ChildBoardSyncStatus.ACCESS_REVOKED
            }

            _childState.update { it.copy(isChecking = true) }
            try {
                runCatching { storageClient.refreshFolder(treeUri) }
                val applied = readAppliedPublicationsMap()[assignedProfileId]
                val localExists = localProfileFileExists(assignedProfileId)
                fun isNewer(record: BoardPublicationRecord?): Boolean = record != null && (
                    !localExists || applied == null || record.revision > applied.appliedRevision ||
                        (record.revision == applied.appliedRevision &&
                            record.publicationId != applied.appliedPublicationId)
                    )

                var remoteRecord = findRemotePublicationForProfile(treeUri, assignedProfileId)
                // Providers can return cached results while the folder refresh is in progress.
                for (retryDelay in retryDelays) {
                    if (isNewer(remoteRecord)) break
                    delay(retryDelay)
                    if (!canUseChildUpdates) return@withLock ChildBoardSyncStatus.SUBSCRIPTION_REQUIRED
                    if (folderUriStr != settingsRepository.childSharedFolderUriFlow.first() ||
                        assignedProfileId != settingsRepository.childAssignedProfileIdFlow.first()
                    ) {
                        return@withLock _childState.value.syncStatus
                    }
                    remoteRecord = findRemotePublicationForProfile(treeUri, assignedProfileId)
                }

                remoteRecord = latestChildPublication(folderUriStr, assignedProfileId, remoteRecord)

                if (remoteRecord == null) {
                    _childState.update {
                        it.copy(
                            isChecking = false,
                            availableRemoteRevision = null,
                            syncStatus = ChildBoardSyncStatus.ALREADY_UP_TO_DATE,
                        )
                    }
                    return@withLock ChildBoardSyncStatus.ALREADY_UP_TO_DATE
                }

                if (isNewer(remoteRecord)) {
                    offeredChildPublication = folderUriStr to remoteRecord
                    val availMsg = resolveLocalizedString(R.string.child_board_update_available)
                    _childState.update {
                        it.copy(
                            isChecking = false,
                            availableRemoteRevision = remoteRecord.revision,
                            syncStatus = ChildBoardSyncStatus.UPDATE_AVAILABLE,
                            statusMessage = availMsg,
                            errorMessage = null,
                        )
                    }
                    ChildBoardSyncStatus.UPDATE_AVAILABLE
                } else {
                    offeredChildPublication = null
                    _childState.update {
                        it.copy(
                            isChecking = false,
                            appliedRevision = applied?.appliedRevision,
                            availableRemoteRevision = remoteRecord.revision,
                            syncStatus = ChildBoardSyncStatus.ALREADY_UP_TO_DATE,
                        )
                    }
                    ChildBoardSyncStatus.ALREADY_UP_TO_DATE
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (se: OneDriveSignInRequiredException) {
                markChildAccessRevoked(reportAccessError, signInRequired = true)
                ChildBoardSyncStatus.ACCESS_REVOKED
            } catch (se: SharedFolderAccessRevokedException) {
                markChildAccessRevoked(reportAccessError, signInRequired = false)
                ChildBoardSyncStatus.ACCESS_REVOKED
            } catch (se: SecurityException) {
                markChildAccessRevoked(reportAccessError, signInRequired = false)
                ChildBoardSyncStatus.ACCESS_REVOKED
            } catch (t: Throwable) {
                Log.w(TAG, "Failed checking child board update availability", t)
                _childState.value.syncStatus
            } finally {
                _childState.update { it.copy(isChecking = false) }
            }
        }
    }

    /**
     * Child-facing "Get latest board" action.
     *
     * - Allowed in `AppActorRole.CHILD` (and `CAREGIVER`).
     * - Runs asynchronously on `ioDispatcher` while keeping the communication board usable.
     * - Applies ONLY an explicit `BoardPublicationRecord` matching the assigned `profileId`.
     *   Ignores full backup files (`auto_backup_*.zip`) and publications for other profiles
     *   (even if they have the exact same display name).
     * - Preserves the child's current board if download or validation fails, and leaves all
     *   other profiles, app settings, and the active profile selection intact.
     */
    suspend fun getLatestBoardForChild(
        downloadInterceptorForTest: (suspend (File) -> Unit)? = null,
        onCommitStepForTest: (suspend () -> Unit)? = null,
    ): ChildBoardUpdateOutcome = withContext(ioDispatcher) {
        childUpdateMutex.withLock {
            if (!canUseChildUpdates) {
                return@withLock ChildBoardUpdateOutcome.Failed(
                    resolveLocalizedString(R.string.child_board_family_required),
                )
            }
            val folderUriStr = settingsRepository.childSharedFolderUriFlow.first()
            val assignedProfileId = settingsRepository.childAssignedProfileIdFlow.first()
            if (folderUriStr.isNullOrBlank() || assignedProfileId.isNullOrBlank()) {
                val failMsg = resolveLocalizedString(R.string.child_board_update_failed)
                return@withLock ChildBoardUpdateOutcome.Failed(failMsg)
            }

            val treeUri = uriParser(folderUriStr)
            if (!storageClient.hasPersistedPermission(treeUri, writeRequired = false)) {
                val signInNeeded = storageClient.isSignInRequired(treeUri, writeRequired = false)
                val revokedMsg = markChildAccessRevoked(signInRequired = signInNeeded)
                return@withLock ChildBoardUpdateOutcome.AccessRevoked(revokedMsg)
            }

            val downloadStageDir = File(context.filesDir, "board_sharing_incoming").apply { mkdirs() }
            val tempDownloadFile = File(downloadStageDir, "child_board_${UUID.randomUUID()}.zip.tmp")

            try {
                _childState.update {
                    it.copy(
                        isChecking = true,
                        errorMessage = null,
                    )
                }

                runCatching { storageClient.refreshFolder(treeUri) }
                val remoteRecord = latestChildPublication(
                    folderUriStr,
                    assignedProfileId,
                    findRemotePublicationForProfile(treeUri, assignedProfileId),
                )
                val applied = readAppliedPublicationsMap()[assignedProfileId]
                val localExists = localProfileFileExists(assignedProfileId)

                if (remoteRecord == null) {
                    val upToDateMsg = resolveLocalizedString(R.string.child_board_already_up_to_date)
                    _childState.update {
                        it.copy(
                            isChecking = false,
                            isDownloading = false,
                            syncStatus = ChildBoardSyncStatus.ALREADY_UP_TO_DATE,
                            statusMessage = upToDateMsg,
                            errorMessage = null,
                        )
                    }
                    return@withLock ChildBoardUpdateOutcome.AlreadyUpToDate(
                        profileId = assignedProfileId,
                        revision = applied?.appliedRevision,
                        message = upToDateMsg,
                    )
                }

                val isAlreadyCurrent = localExists &&
                    applied != null &&
                    (remoteRecord.revision < applied.appliedRevision ||
                        (remoteRecord.revision == applied.appliedRevision &&
                            remoteRecord.publicationId == applied.appliedPublicationId))

                if (isAlreadyCurrent) {
                    offeredChildPublication = null
                    val upToDateMsg = resolveLocalizedString(R.string.child_board_already_up_to_date)
                    _childState.update {
                        it.copy(
                            isChecking = false,
                            isDownloading = false,
                            appliedRevision = applied.appliedRevision,
                            availableRemoteRevision = remoteRecord.revision,
                            syncStatus = ChildBoardSyncStatus.ALREADY_UP_TO_DATE,
                            statusMessage = upToDateMsg,
                            errorMessage = null,
                        )
                    }
                    return@withLock ChildBoardUpdateOutcome.AlreadyUpToDate(
                        profileId = assignedProfileId,
                        revision = applied.appliedRevision,
                        message = upToDateMsg,
                    )
                }

                val downloadingMsg = resolveLocalizedString(R.string.child_board_downloading)
                _childState.update {
                    it.copy(
                        isChecking = false,
                        isDownloading = true,
                        availableRemoteRevision = remoteRecord.revision,
                        syncStatus = ChildBoardSyncStatus.DOWNLOADING,
                        statusMessage = downloadingMsg,
                        errorMessage = null,
                    )
                }

                var download = storageClient.readFileToLocal(treeUri, remoteRecord.archiveFileName, tempDownloadFile)
                for (retryDelay in MANUAL_REFRESH_RETRY_DELAYS_MS) {
                    val error = download.exceptionOrNull()
                    if (error !is IOException || error is SharedFolderAccessRevokedException) break
                    delay(retryDelay)
                    storageClient.refreshFolder(treeUri)
                    download = storageClient.readFileToLocal(treeUri, remoteRecord.archiveFileName, tempDownloadFile)
                }
                download.getOrThrow()

                downloadInterceptorForTest?.invoke(tempDownloadFile)

                if (!canUseChildUpdates) {
                    return@withLock ChildBoardUpdateOutcome.Failed(
                        resolveLocalizedString(R.string.child_board_family_required),
                    )
                }
                val updatedProfile = scopedProfilePackageService.applyPublishedProfileScoped(
                    archiveFile = tempDownloadFile,
                    expectedRecord = remoteRecord,
                    onCommitStepForTest = onCommitStepForTest,
                ).getOrThrow()

                rememberLocalPublication(remoteRecord)
                offeredChildPublication = null

                if (updatedProfile.profileName.isNotBlank() &&
                    updatedProfile.profileName != _childState.value.assignedProfileName
                ) {
                    settingsRepository.updateChildAssignedProfile(
                        profileId = assignedProfileId,
                        profileName = updatedProfile.profileName,
                    )
                }

                val updatedMsg = if (profileRepository.activeProfile.value?.profileId == assignedProfileId) {
                    resolveLocalizedString(R.string.child_board_updated_success, remoteRecord.revision)
                } else {
                    resolveLocalizedString(
                        R.string.child_board_updated_in_other_profile,
                        updatedProfile.profileName,
                        remoteRecord.revision,
                    )
                }
                _childState.update {
                    it.copy(
                        isChecking = false,
                        isDownloading = false,
                        assignedProfileName = updatedProfile.profileName,
                        appliedRevision = remoteRecord.revision,
                        availableRemoteRevision = remoteRecord.revision,
                        syncStatus = ChildBoardSyncStatus.UPDATED,
                        statusMessage = updatedMsg,
                        errorMessage = null,
                    )
                }

                ChildBoardUpdateOutcome.Updated(
                    profileId = assignedProfileId,
                    revision = remoteRecord.revision,
                    message = updatedMsg,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (se: OneDriveSignInRequiredException) {
                val revokedMsg = markChildAccessRevoked(signInRequired = true)
                ChildBoardUpdateOutcome.AccessRevoked(revokedMsg)
            } catch (se: SharedFolderAccessRevokedException) {
                val revokedMsg = markChildAccessRevoked(signInRequired = false)
                ChildBoardUpdateOutcome.AccessRevoked(revokedMsg)
            } catch (se: SecurityException) {
                val revokedMsg = markChildAccessRevoked(signInRequired = false)
                ChildBoardUpdateOutcome.AccessRevoked(revokedMsg)
            } catch (t: Throwable) {
                Log.e(TAG, "Child board scoped update failed for $assignedProfileId", t)
                val failedMsg = resolveLocalizedString(R.string.child_board_update_failed)
                _childState.update {
                    it.copy(
                        isChecking = false,
                        isDownloading = false,
                        syncStatus = ChildBoardSyncStatus.FAILED,
                        statusMessage = null,
                        errorMessage = failedMsg,
                    )
                }
                ChildBoardUpdateOutcome.Failed(message = failedMsg, cause = t)
            } finally {
                tempDownloadFile.delete()
                _childState.update { it.copy(isChecking = false, isDownloading = false) }
            }
        }
    }

    private suspend fun ensureCaregiverPublishAuthorized() {
        roleSessionManager.requireCaregiver("publishBoard")
        val seatManager = caregiverSeatManager
        if (seatManager != null) {
            seatManager.verifyEntitledForBoardSharing("publishBoard").getOrThrow()
        } else if (!familyEntitlementProvider.currentEntitlement().hasFamilyEntitlement) {
            throw IllegalStateException(resolveLocalizedString(R.string.board_sharing_family_required))
        }
    }

    /**
     * Finds the authoritative [BoardPublicationRecord] for [targetProfileId] in [treeUri].
     *
     * Strict rules:
     * - Ignores `auto_backup_*.zip` and `.done.json` full-backup files completely.
     * - Requires `record.profileId == targetProfileId` (display name matches are ignored).
     * - Requires the referenced `record.archiveFileName` to actually exist in the folder.
     */
    private suspend fun findRemotePublicationForProfile(
        treeUri: Uri,
        targetProfileId: String,
    ): BoardPublicationRecord? {
        val entries = storageClient.listFiles(treeUri).getOrThrow()
        val entryNames = entries.mapTo(HashSet()) { it.displayName }

        val expectedRecordName = BoardPublicationRecord.recordFileNameForProfile(targetProfileId)
        val candidateRecordEntries = buildList {
            entries.firstOrNull { it.displayName == expectedRecordName }?.let(::add)
            entries.filter {
                it.displayName != expectedRecordName &&
                    it.displayName.startsWith(BoardPublicationRecord.RECORD_PREFIX) &&
                    it.displayName.endsWith(BoardPublicationRecord.RECORD_SUFFIX)
            }.forEach(::add)
        }

        val matchingValidRecords = mutableListOf<BoardPublicationRecord>()
        for (entry in candidateRecordEntries) {
            val raw = storageClient.readTextFile(treeUri, entry.displayName).getOrNull() ?: continue
            val parsed = runCatching {
                json.decodeFromString<BoardPublicationRecord>(raw.removePrefix("\uFEFF"))
            }.getOrNull() ?: continue

            if (parsed.schemaVersion != BoardPublicationRecord.CURRENT_PUBLICATION_SCHEMA_VERSION) {
                continue
            }
            if (parsed.profileId != targetProfileId) {
                continue
            }
            if (parsed.revision < 1L || parsed.archiveFileName.isBlank()) {
                continue
            }
            if (parsed.archiveFileName !in entryNames) {
                continue
            }
            matchingValidRecords += parsed
        }

        return matchingValidRecords.maxWithOrNull(publicationOrder)
    }

    // A provider can briefly return an older listing after it has advertised a newer revision.
    private fun latestChildPublication(
        folderUri: String,
        profileId: String,
        listedRecord: BoardPublicationRecord?,
    ): BoardPublicationRecord? {
        val offered = offeredChildPublication
        if (offered == null || offered.first != folderUri || offered.second.profileId != profileId) {
            offeredChildPublication = null
            return listedRecord
        }
        return listOfNotNull(listedRecord, offered.second).maxWithOrNull(publicationOrder)
    }

    private suspend fun listPublishedBoardsInFolder(
        treeUri: Uri,
    ): List<PublishedBoardSummary> {
        val entries = storageClient.listFiles(treeUri).getOrElse { return emptyList() }
        val entryNames = entries.mapTo(HashSet()) { it.displayName }
        val recordEntries = entries.filter {
            it.displayName.startsWith(BoardPublicationRecord.RECORD_PREFIX) &&
                it.displayName.endsWith(BoardPublicationRecord.RECORD_SUFFIX)
        }

        val latestByProfileId = LinkedHashMap<String, PublishedBoardSummary>()
        for (entry in recordEntries) {
            val raw = storageClient.readTextFile(treeUri, entry.displayName).getOrNull() ?: continue
            val parsed = runCatching {
                json.decodeFromString<BoardPublicationRecord>(raw.removePrefix("\uFEFF"))
            }.getOrNull() ?: continue

            if (parsed.schemaVersion != BoardPublicationRecord.CURRENT_PUBLICATION_SCHEMA_VERSION ||
                parsed.profileId.isBlank() ||
                parsed.archiveFileName !in entryNames
            ) {
                continue
            }

            val existing = latestByProfileId[parsed.profileId]
            if (existing == null || parsed.revision > existing.revision) {
                latestByProfileId[parsed.profileId] = PublishedBoardSummary(
                    profileId = parsed.profileId,
                    profileName = parsed.profileName.ifBlank { parsed.profileId },
                    revision = parsed.revision,
                    publishedAtEpochMs = parsed.publishedAtEpochMs,
                )
            }
        }
        return latestByProfileId.values.sortedBy { it.profileName.lowercase() }
    }

    private suspend fun pruneOldPublishedArchives(
        treeUri: Uri,
        profileId: String,
        keepCount: Int = MAX_PUBLISHED_ARCHIVES_PER_PROFILE,
    ) {
        val entries = storageClient.listFiles(treeUri).getOrElse { return }
        val prefix = "${BoardPublicationRecord.ARCHIVE_PREFIX}${BoardPublicationRecord.publicationKeyForProfile(profileId)}_rev"
        val archives = entries.filter {
            it.displayName.startsWith(prefix) &&
                it.displayName.endsWith(BoardPublicationRecord.ARCHIVE_SUFFIX)
        }.sortedByDescending { entry ->
            entry.displayName
                .removePrefix(prefix)
                .substringBefore('_')
                .toLongOrNull() ?: 0L
        }

        if (archives.size > keepCount) {
            archives.drop(keepCount).forEach { stale ->
                storageClient.deleteFile(treeUri, stale.displayName)
            }
        }
    }

    private fun localProfileFileExists(profileId: String): Boolean {
        return File(context.filesDir, "profiles/profile_$profileId.json").isFile
    }

    private suspend fun markChildAccessRevoked(
        reportAccessError: Boolean = true,
        signInRequired: Boolean = false,
    ): String {
        val revokedMsg = resolveLocalizedString(
            if (signInRequired) {
                R.string.child_board_onedrive_sign_in_required
            } else {
                R.string.child_board_access_revoked
            },
        )
        settingsRepository.updateChildSharedFolderAccessRevoked(true)
        _childState.update {
            it.copy(
                isAccessRevoked = true,
                isSignInRequired = signInRequired,
                isChecking = false,
                isDownloading = false,
                syncStatus = ChildBoardSyncStatus.ACCESS_REVOKED,
                statusMessage = null,
                errorMessage = if (reportAccessError) revokedMsg else it.errorMessage,
            )
        }
        return revokedMsg
    }

    private suspend fun readAppliedPublicationsMap(): Map<String, ChildAppliedPublicationState> {
        val raw = settingsRepository.childAppliedPublicationsJsonFlow.first()
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, ChildAppliedPublicationState>>(raw)
        }.getOrDefault(emptyMap())
    }

    private suspend fun rememberLocalPublication(record: BoardPublicationRecord) {
        val applied = readAppliedPublicationsMap().toMutableMap()
        applied[record.profileId] = ChildAppliedPublicationState(
            profileId = record.profileId,
            appliedRevision = record.revision,
            appliedPublicationId = record.publicationId,
            appliedArchiveSha256 = record.archiveSha256,
            appliedAtEpochMs = nowEpochMsProvider(),
        )
        settingsRepository.updateChildAppliedPublicationsJson(json.encodeToString(applied))
    }

    private suspend fun readLocalPublishedRevisionsMap(): Map<String, Long> {
        val raw = settingsRepository.localPublishedRevisionsJsonFlow.first()
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, Long>>(raw)
        }.getOrDefault(emptyMap())
    }

    private suspend fun writeLocalPublishedRevisionsMap(map: Map<String, Long>) {
        settingsRepository.updateLocalPublishedRevisionsJson(json.encodeToString(map))
    }

    private suspend fun readLocalPublishedBoardsMap(): Map<String, PublishedBoardSummary> {
        val raw = settingsRepository.localPublishedBoardsJsonFlow.first()
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, PublishedBoardSummary>>(raw)
        }.getOrDefault(emptyMap())
    }

    private suspend fun writeLocalPublishedBoardsMap(map: Map<String, PublishedBoardSummary>) {
        settingsRepository.updateLocalPublishedBoardsJson(json.encodeToString(map))
    }

    private suspend fun refreshCaregiverPublishedSummaries(folderUriStr: String?) {
        val merged = readLocalPublishedBoardsMap().toMutableMap()
        if (!folderUriStr.isNullOrBlank()) {
            val treeUri = runCatching { uriParser(folderUriStr) }.getOrNull()
            val hasPerm = treeUri != null && runCatching {
                storageClient.hasPersistedPermission(treeUri, writeRequired = false)
            }.getOrDefault(false)
            if (treeUri != null && hasPerm) {
                val remoteBoards = listPublishedBoardsInFolder(treeUri)
                for (remote in remoteBoards) {
                    val existing = merged[remote.profileId]
                    if (existing == null ||
                        remote.revision > existing.revision ||
                        (remote.revision == existing.revision &&
                            remote.publishedAtEpochMs >= existing.publishedAtEpochMs)
                    ) {
                        merged[remote.profileId] = remote
                    }
                }
            }
        }
        val mergedRevisions = readLocalPublishedRevisionsMap().toMutableMap()
        for ((profileId, summary) in merged) {
            val currentRev = mergedRevisions[profileId] ?: 0L
            if (summary.revision > currentRev) {
                mergedRevisions[profileId] = summary.revision
            }
        }
        _caregiverState.update {
            it.copy(
                publishedBoardsByProfile = merged,
                publishedRevisionsByProfile = mergedRevisions,
            )
        }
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
        }.getOrNull() ?: "Board Sharing"
    }

    companion object {
        private const val TAG = "BoardSharingManager"
        private val publicationOrder = compareBy<BoardPublicationRecord> { it.revision }
            .thenBy { it.publishedAtEpochMs }
        private val MANUAL_REFRESH_RETRY_DELAYS_MS = listOf(750L, 1_500L, 3_000L)
        const val MAX_PUBLISHED_ARCHIVES_PER_PROFILE = 2
    }
}
