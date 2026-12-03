package com.kon.myaacapp.ui.admin.system

import android.net.Uri
import android.app.Application
import android.util.Log
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.kon.myaacapp.R
import com.kon.myaacapp.core.locale.DownloadStatus
import com.kon.myaacapp.core.locale.LanguageDownloadHelper
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import com.kon.myaacapp.core.locale.LocaleHelper
import com.kon.myaacapp.data.repository.AACRepository
import com.kon.myaacapp.data.repository.ProfileRepository
import com.kon.myaacapp.data.repository.SettingsRepository
import com.kon.myaacapp.domain.model.UserProfile
import com.kon.myaacapp.domain.role.RoleSessionManager
import com.kon.myaacapp.domain.service.BackupManager
import com.kon.myaacapp.domain.service.Gender
import com.kon.myaacapp.service.backup.BackupService
import com.kon.myaacapp.service.backup.BoardSharingManager
import com.kon.myaacapp.service.backup.CaregiverBoardSharingState
import com.kon.myaacapp.service.backup.ChildBoardUiState
import com.kon.myaacapp.service.seat.CaregiverSeatManager
import com.kon.myaacapp.service.seat.CaregiverSeatUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.kon.myaacapp.app.MyApplication
import com.kon.myaacapp.domain.entitlement.FamilyEntitlementProvider
import com.kon.myaacapp.domain.entitlement.FamilyEntitlementState
import com.kon.myaacapp.service.backup.AutomaticBackupManager
import com.kon.myaacapp.service.backup.AutomaticBackupSnapshot
import com.kon.myaacapp.service.backup.AutomaticBackupState
import com.kon.myaacapp.service.backup.GoogleDriveBackupManager
import com.kon.myaacapp.service.backup.GoogleDriveBackupState
import com.kon.myaacapp.service.backup.SharedFolderBackupManager
import com.kon.myaacapp.service.backup.SharedFolderBackupState
import com.kon.myaacapp.service.backup.GoogleDriveBoardFolderNotWritable
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.kon.myaacapp.service.backup.onedrive.OneDriveAuthManager
import com.kon.myaacapp.service.backup.onedrive.OneDriveAuthState
import com.kon.myaacapp.service.backup.onedrive.OneDriveBrowseTab
import com.kon.myaacapp.service.backup.onedrive.OneDriveFolderItem
import com.kon.myaacapp.service.backup.onedrive.OneDriveFolderRef
import com.kon.myaacapp.service.backup.onedrive.OneDriveGraphApi
import com.kon.myaacapp.service.backup.onedrive.OneDriveGraphHttpException
import com.kon.myaacapp.service.backup.onedrive.OneDrivePickerTarget
import com.kon.myaacapp.service.backup.onedrive.OneDriveSignInRequiredException
import kotlinx.coroutines.CancellationException
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class BackupAndCloudCombinedState(
    val autoBackup: AutomaticBackupState,
    val driveState: GoogleDriveBackupState,
    val sharedFolderState: SharedFolderBackupState,
    val debugFamilyOverride: Boolean,
    val entitlement: FamilyEntitlementState,
)

private data class BoardSharingAndSeatsCombinedState(
    val profiles: List<UserProfile>,
    val activeProfile: UserProfile?,
    val caregiverSharing: CaregiverBoardSharingState,
    val childBoard: ChildBoardUiState,
    val seatState: CaregiverSeatUiState,
)

class SystemSettingsViewModel(
    application: Application,
    private val settingsRepository: SettingsRepository,
    private val aacRepository: AACRepository,
    private val profileRepository: ProfileRepository,
    private val backupService: BackupService,
    private val languageDownloadHelper: LanguageDownloadHelper =
        LanguageDownloadHelper(application),
    private val automaticBackupManager: AutomaticBackupManager? =
        (application as? MyApplication)?.appContainer?.automaticBackupManager,
    private val familyEntitlementProvider: FamilyEntitlementProvider? =
        (application as? MyApplication)?.appContainer?.familyEntitlementProvider,
    private val googleDriveBackupManager: GoogleDriveBackupManager? =
        (application as? MyApplication)?.appContainer?.googleDriveBackupManager,
    private val sharedFolderBackupManager: SharedFolderBackupManager? =
        (application as? MyApplication)?.appContainer?.sharedFolderBackupManager,
    private val boardSharingManager: BoardSharingManager? =
        (application as? MyApplication)?.appContainer?.boardSharingManager,
    private val caregiverSeatManager: CaregiverSeatManager? =
        (application as? MyApplication)?.appContainer?.caregiverSeatManager,
    private val roleSessionManager: RoleSessionManager? = null,
    private val oneDriveAuthManager: OneDriveAuthManager? =
        (application as? MyApplication)?.appContainer?.oneDriveAuthManager,
    private val oneDriveGraphApi: OneDriveGraphApi? =
        (application as? MyApplication)?.appContainer?.oneDriveGraphApi,
    private val uriParser: (String) -> android.net.Uri = { it.toUri() },
) : AndroidViewModel(application) {

    private val backupManager =
        BackupManager(
            application = application,
            backupService = backupService,
            repository = aacRepository,
            profileRepository = profileRepository,
            scope = viewModelScope,
            roleSessionManager = roleSessionManager,
            onContentImported = {
                automaticBackupManager?.onContentChanged()
            },
        )

    private val operationState =
        MutableStateFlow(
            SystemSettingsOperationState()
        )

    private val _effects =
        MutableSharedFlow<SystemSettingsEffect>()

    val effects: SharedFlow<SystemSettingsEffect> =
        _effects.asSharedFlow()

    private val generalSettings =
        combine(
            settingsRepository.speakOnTilePressFlow,
            settingsRepository.tilesUseTtsFlow,
            settingsRepository.interfaceLanguageCodeFlow,
            settingsRepository.userGenderFlow,
        ) {
                speakOnTilePress,
                tilesUseTts,
                languageCode,
                userGender ->

            GeneralSystemSettings(
                speakOnTilePress = speakOnTilePress,
                tilesUseTts = tilesUseTts,
                languageCode =
                    LocaleHelper.normalize(languageCode),
                userGender = userGender,
            )
        }

    private val systemOperationStatus =
        combine(
            languageDownloadHelper.downloadStatus,
            backupManager.result,
            operationState,
        ) {
                downloadStatus,
                backupResult,
                operation ->

            SystemOperationStatus(
                downloadStatus = downloadStatus,
                backupStatus = backupResult?.takeIf { it.isSuccess }?.message,
                operation = operation,
            )
        }

    private val backupAndCloudStatus =
        combine(
            automaticBackupManager?.state ?: MutableStateFlow(AutomaticBackupState()),
            googleDriveBackupManager?.state ?: MutableStateFlow(GoogleDriveBackupState()),
            sharedFolderBackupManager?.state ?: MutableStateFlow(SharedFolderBackupState()),
            settingsRepository.debugFamilyOverrideFlow,
            familyEntitlementProvider?.entitlementState ?: MutableStateFlow(FamilyEntitlementState()),
        ) { autoBackup, driveState, sharedFolderState, debugFamilyOverride, entitlement ->
            BackupAndCloudCombinedState(
                autoBackup = autoBackup,
                driveState = driveState,
                sharedFolderState = sharedFolderState,
                debugFamilyOverride = debugFamilyOverride,
                entitlement = entitlement,
            )
        }

    @Suppress("UNCHECKED_CAST")
    private val boardSharingAndSeatsStatus =
        combine(
            (profileRepository.profiles as Flow<List<UserProfile>>?) ?: MutableStateFlow(emptyList()),
            (profileRepository.activeProfile as Flow<UserProfile?>?) ?: MutableStateFlow(null),
            boardSharingManager?.caregiverState ?: MutableStateFlow(CaregiverBoardSharingState()),
            boardSharingManager?.childState ?: MutableStateFlow(ChildBoardUiState()),
            caregiverSeatManager?.state ?: MutableStateFlow(CaregiverSeatUiState()),
        ) { profiles, activeProfile, caregiverSharing, childBoard, seatState ->
            BoardSharingAndSeatsCombinedState(
                profiles = profiles,
                activeProfile = activeProfile,
                caregiverSharing = caregiverSharing,
                childBoard = childBoard,
                seatState = seatState,
            )
        }

    private val oneDriveBrowserState =
        MutableStateFlow(OneDriveBrowserInternalState())

    private val oneDrivePickerUiFlow =
        combine(
            oneDriveAuthManager?.state ?: MutableStateFlow(OneDriveAuthState()),
            oneDriveBrowserState,
        ) { auth, browser ->
            OneDrivePickerUiState(
                isVisible = browser.isVisible,
                target = browser.target,
                isConfigured = auth.isConfigured,
                isSignedIn = auth.isSignedIn,
                hasWriteScope = auth.hasWriteScope,
                accountEmail = auth.accountEmail,
                accountDisplayName = auth.accountDisplayName,
                isAuthenticating = auth.isAuthenticating,
                activeTab = browser.activeTab,
                breadcrumbs = browser.breadcrumbs,
                folders = browser.folders,
                isLoadingFolders = browser.isLoadingFolders,
                isCreatingFolder = browser.isCreatingFolder,
                shareLinkInput = browser.shareLinkInput,
                newFolderNameInput = browser.newFolderNameInput,
                errorMessage = browser.errorMessage ?: auth.errorMessage,
            )
        }

    init {
        if (oneDriveAuthManager != null) {
            viewModelScope.launch {
                var lastSignedIn = oneDriveAuthManager.state.value.isSignedIn
                var lastHasWrite = oneDriveAuthManager.state.value.hasWriteScope
                oneDriveAuthManager.state.collect { auth ->
                    val becameReady = (!lastSignedIn && auth.isSignedIn) ||
                        (!lastHasWrite && auth.hasWriteScope)
                    lastSignedIn = auth.isSignedIn
                    lastHasWrite = auth.hasWriteScope

                    val browser = oneDriveBrowserState.value
                    val writeNeeded = browser.target == OneDrivePickerTarget.CAREGIVER_READ_WRITE
                    if (becameReady &&
                        browser.isVisible &&
                        auth.isSignedIn &&
                        (!writeNeeded || auth.hasWriteScope) &&
                        browser.breadcrumbs.isEmpty() &&
                        browser.activeTab != OneDriveBrowseTab.SHARED_LINK
                    ) {
                        loadOneDriveRoot()
                    }
                }
            }
        }
    }

    val state: StateFlow<SystemSettingsState> =
        combine(
            generalSettings,
            systemOperationStatus,
            backupAndCloudStatus,
            boardSharingAndSeatsStatus,
            oneDrivePickerUiFlow,
        ) { settings, status, backupAndCloud, sharingAndSeats, oneDrivePicker ->
            val autoBackup = backupAndCloud.autoBackup
            val driveState = backupAndCloud.driveState
            val debugFamilyOverride = backupAndCloud.debugFamilyOverride
            val entitlement = backupAndCloud.entitlement
            val sharedFolderState = if (entitlement.hasFamilyEntitlement) {
                backupAndCloud.sharedFolderState
            } else {
                SharedFolderBackupState()
            }

            val profileSummaries = sharingAndSeats.profiles.map { profile ->
                ProfileSummaryItem(
                    profileId = profile.profileId,
                    profileName = profile.profileName,
                )
            }
            val caregiverSharing = sharingAndSeats.caregiverSharing
            val childBoard = sharingAndSeats.childBoard
            val selectedPublishProfileId = status.operation.selectedPublishProfileId
                ?.takeIf { id ->
                    profileSummaries.any { it.profileId == id } ||
                        caregiverSharing.availablePublishedBoardsInChildFolder.any { it.profileId == id }
                }
                ?: childBoard.assignedProfileId
                ?: sharingAndSeats.activeProfile?.profileId
                ?: profileSummaries.firstOrNull()?.profileId

            val seatState = sharingAndSeats.seatState

            SystemSettingsState(
                speakOnTilePress =
                    settings.speakOnTilePress,

                tilesUseTts =
                    settings.tilesUseTts,

                languageCode =
                    settings.languageCode,

                userGender =
                    settings.userGender,

                languageDownloadStatus =
                    status.downloadStatus,

                pendingLanguageRetryCode =
                    status.operation.pendingLanguageRetryCode,

                showResetConfirmation =
                    status
                        .operation
                        .showResetConfirmation,

                isImporting =
                    status.operation.isImporting,

                isExporting =
                    status.operation.isExporting,

                isSharing =
                    status.operation.isSharing,

                isResetting =
                    status.operation.isResetting,

                statusMessage =
                    status.backupStatus
                        ?: caregiverSharing.statusMessage
                        ?: seatState.statusMessage
                        ?: sharedFolderState.statusMessage
                        ?: driveState.statusMessage
                        ?: autoBackup.lastOperationMessage?.takeIf { autoBackup.isLastOperationSuccess == true },

                errorMessage =
                    status.operation.errorMessage
                        ?: caregiverSharing.errorMessage
                        ?: seatState.errorMessage
                        ?: sharedFolderState.errorMessage
                        ?: driveState.errorMessage
                        ?: autoBackup.lastOperationMessage?.takeIf { autoBackup.isLastOperationSuccess == false },

                isDebugBuild =
                    com.kon.myaacapp.BuildConfig.DEBUG,

                debugFamilyOverrideActive =
                    debugFamilyOverride,

                hasFamilyEntitlement =
                    entitlement.hasFamilyEntitlement,

                isProfileCapEnforced =
                    entitlement.isProfileCapEnforced,

                autoBackupEnabled =
                    autoBackup.isEnabled,

                isAutoBackingUp =
                    autoBackup.isBackingUp,

                isAutoRestoring =
                    autoBackup.isRestoring,

                autoBackupSnapshots =
                    autoBackup.snapshots,

                pendingRestoreSnapshot =
                    status.operation.pendingRestoreSnapshot,

                autoBackupLastCheckedFormatted =
                    autoBackup.formattedLastChecked,

                autoBackupLastOutcome =
                    autoBackup.lastOperationOutcome,

                autoBackupLastMessage =
                    autoBackup.lastOperationMessage,

                isAutoBackupLastSuccess =
                    autoBackup.isLastOperationSuccess,

                driveBackupRole =
                    driveState.role,

                driveConnectedAccountEmail =
                    driveState.connectedAccountEmail,

                isDriveConnected =
                    driveState.isConnected,

                isDriveUploading =
                    driveState.isUploading,

                isDriveChecking =
                    driveState.isChecking,

                isDriveDownloading =
                    driveState.isDownloading,

                driveLastUploadFormatted =
                    driveState.formattedLastUpload,

                driveDownloadedSnapshot =
                    driveState.downloadedSnapshot,

                driveDownloadedSnapshotFormatted =
                    driveState.formattedDownloadedSnapshotTimestamp,

                driveStatusMessage =
                    driveState.statusMessage,

                driveErrorMessage =
                    driveState.errorMessage,

                sharedFolderUri =
                    sharedFolderState.folderUri,

                sharedFolderDisplayName =
                    sharedFolderState.folderDisplayName,

                googleDriveBoardFolderName = caregiverSharing.googleDriveBoardFolderName,
                allowGoogleDriveBoardMobileData = caregiverSharing.allowGoogleDriveBoardMobileData,

                isSharedFolderConfigured =
                    sharedFolderState.isConfigured,

                isSharedFolderAccessRevoked =
                    sharedFolderState.isAccessRevoked,

                isSharedFolderCopying =
                    sharedFolderState.isCopying,

                isSharedFolderChecking =
                    sharedFolderState.isChecking,

                isSharedFolderDownloading =
                    sharedFolderState.isDownloading,

                sharedFolderLastCopyFormatted =
                    sharedFolderState.formattedLastCopy,

                sharedFolderStatusMessage =
                    sharedFolderState.statusMessage,

                sharedFolderErrorMessage =
                    sharedFolderState.errorMessage,

                availableProfiles =
                    profileSummaries,

                activeProfileId =
                    sharingAndSeats.activeProfile?.profileId,

                selectedPublishProfileId =
                    selectedPublishProfileId,

                isPublishingBoard =
                    caregiverSharing.isPublishing,

                isImportingTherapistProfile =
                    caregiverSharing.isImportingTherapistProfile,

                isConfiguringChildFolder =
                    caregiverSharing.isConfiguringChildFolder,

                publishedRevisionsByProfile =
                    caregiverSharing.publishedRevisionsByProfile,

                publishedBoardsByProfile =
                    caregiverSharing.publishedBoardsByProfile,

                boardSharingStatusMessage =
                    caregiverSharing.statusMessage,

                boardSharingErrorMessage =
                    caregiverSharing.errorMessage,

                childSharedFolderUri =
                    childBoard.folderUri,

                childSharedFolderDisplayName =
                    childBoard.folderDisplayName,

                isChildSharedFolderAccessRevoked =
                    childBoard.isAccessRevoked,

                isChildSharedFolderSignInRequired =
                    childBoard.isSignInRequired,

                childSharedFolderErrorMessage =
                    childBoard.errorMessage,

                childAssignedProfileId =
                    childBoard.assignedProfileId,

                childAssignedProfileName =
                    childBoard.assignedProfileName,

                availablePublishedBoardsInChildFolder =
                    caregiverSharing.availablePublishedBoardsInChildFolder,

                oneDrivePicker =
                    oneDrivePicker,

                caregiverAccountEmail =
                    seatState.signedInAccount?.email,

                caregiverSeatRole =
                    if (seatState.isBackendConfigured) seatState.seatStatus.role else entitlement.caregiverSeatRole,

                usedCaregiverSeats =
                    seatState.seatStatus.usedCaregiverSeats,

                maxCaregiverSeats =
                    seatState.seatStatus.maxCaregiverSeats,

                invitedCaregiverEmail =
                    seatState.seatStatus.invitedCaregiver?.email,

                invitedCaregiverStatus =
                    seatState.seatStatus.invitedCaregiver?.status,

                isSeatBackendConfigured =
                    seatState.isBackendConfigured,

                isCaregiverIdentityConfigured =
                    seatState.isIdentityConfigured,

                isCaregiverSeatBusy =
                    seatState.isBusy,

                caregiverSeatStatusMessage =
                    seatState.statusMessage,

                caregiverSeatErrorMessage =
                    seatState.errorMessage,
            )
        }.asStateFlow(
            scope = viewModelScope,
            initialValue = SystemSettingsState(),
        )

    fun onAction(
        action: SystemSettingsAction,
    ) {
        when (action) {
            SystemSettingsAction
                .OpenProfilesClicked -> {
                emitEffect(
                    SystemSettingsEffect.OpenProfiles
                )
            }

            is SystemSettingsAction
            .SpeakOnTilePressChanged -> {
                updateSpeakOnTilePress(
                    value = action.value,
                )
            }

            is SystemSettingsAction
            .TilesUseTtsChanged -> {
                updateTilesUseTts(
                    value = action.value,
                )
            }

            is SystemSettingsAction.GenderChanged -> {
                updateGender(
                    value = action.value,
                )
            }

            is SystemSettingsAction.LanguageChanged -> {
                changeLanguage(
                    requestedLanguage =
                        action.languageCode,
                )
            }

            SystemSettingsAction.RetryLanguageChange -> {
                retryLanguageChange()
            }

            SystemSettingsAction.SaveBackupClicked -> {
                requestBackupDestination()
            }

            is SystemSettingsAction
            .SaveBackupDestinationSelected -> {
                exportBackup(
                    uri = action.uri,
                )
            }

            SystemSettingsAction.ShareBackupClicked -> {
                shareBackup()
            }

            SystemSettingsAction.ImportBackupClicked -> {
                emitEffect(
                    SystemSettingsEffect
                        .OpenBackupImportPicker
                )
            }

            is SystemSettingsAction
            .ImportBackupFileSelected -> {
                importBackup(
                    uri = action.uri,
                )
            }

            SystemSettingsAction
                .ShowResetConfirmation -> {
                operationState.update { currentState ->
                    currentState.copy(
                        showResetConfirmation = true,
                    )
                }
            }

            SystemSettingsAction
                .HideResetConfirmation -> {
                operationState.update { currentState ->
                    currentState.copy(
                        showResetConfirmation = false,
                    )
                }
            }

            SystemSettingsAction.ConfirmReset -> {
                resetToDefault()
            }

            SystemSettingsAction
                .StatusMessageConsumed -> {
                backupManager.clearResult()
            }

            SystemSettingsAction.ErrorConsumed -> {
                operationState.update { currentState ->
                    currentState.copy(
                        errorMessage = null,
                    )
                }
            }

            SystemSettingsAction.SimulateFailedAutoBackup -> {
                if (!com.kon.myaacapp.BuildConfig.DEBUG || automaticBackupManager?.canUseAutomaticBackups != true) return
                viewModelScope.launch {
                    val result = automaticBackupManager.runBackup(simulateFailure = true)
                    result.onFailure { error ->
                        val msg = automaticBackupManager.state.value.lastOperationMessage
                            ?: error.message
                            ?: "Simulated backup failure"
                        emitEffect(SystemSettingsEffect.ShowError(msg))
                    }
                }
            }

            SystemSettingsAction.TriggerWorkManagerBackup -> {
                automaticBackupManager?.triggerOneTimeWorkNow()
            }

            is SystemSettingsAction.PromptRestoreSnapshot -> {
                if (!hasBackupEntitlement) return
                operationState.update { currentState ->
                    currentState.copy(pendingRestoreSnapshot = action.snapshot)
                }
            }

            SystemSettingsAction.DismissRestoreSnapshot -> {
                operationState.update { currentState ->
                    currentState.copy(pendingRestoreSnapshot = null)
                }
            }

            SystemSettingsAction.ConfirmRestoreSnapshot -> {
                val snapshot = operationState.value.pendingRestoreSnapshot
                operationState.update { currentState ->
                    currentState.copy(pendingRestoreSnapshot = null)
                }
                if (snapshot != null && hasBackupEntitlement) {
                    viewModelScope.launch {
                        if (!hasBackupEntitlement) return@launch
                        val isCloudDownloaded = snapshot.file.absolutePath ==
                            googleDriveBackupManager?.state?.value?.downloadedSnapshot?.file?.absolutePath
                        val isSharedFolderDownloaded = snapshot.file.absolutePath ==
                            sharedFolderBackupManager?.state?.value?.downloadedSnapshot?.file?.absolutePath

                        val success = when {
                            isCloudDownloaded -> googleDriveBackupManager.restoreDownloadedSnapshot()
                            isSharedFolderDownloaded -> sharedFolderBackupManager.restoreDownloadedSnapshot()
                            else -> automaticBackupManager?.restoreSnapshot(snapshot) == true
                        }
                        val msg = when {
                            isCloudDownloaded ->
                                googleDriveBackupManager.state.value.statusMessage
                                    ?: googleDriveBackupManager.state.value.errorMessage
                            isSharedFolderDownloaded ->
                                sharedFolderBackupManager.state.value.statusMessage
                                    ?: sharedFolderBackupManager.state.value.errorMessage
                            else ->
                                automaticBackupManager?.state?.value?.lastOperationMessage
                        }
                        if (success) {
                            if (msg != null) {
                                emitEffect(SystemSettingsEffect.ShowMessage(msg))
                            }
                        } else if (msg != null) {
                            emitEffect(SystemSettingsEffect.ShowError(msg))
                        }
                    }
                }
            }

            is SystemSettingsAction.ToggleDebugFamilyOverride -> {
                if (!com.kon.myaacapp.BuildConfig.DEBUG) return
                viewModelScope.launch {
                    settingsRepository.updateDebugFamilyOverride(action.enabled)
                }
            }

            SystemSettingsAction.ConnectGoogleDriveClicked -> {
                val intent = googleDriveBackupManager?.getSignInIntent()
                if (intent != null) {
                    viewModelScope.launch {
                        emitEffect(SystemSettingsEffect.LaunchGoogleSignIn(intent))
                    }
                }
            }

            is SystemSettingsAction.GoogleSignInResultReceived -> {
                val task = com.google.android.gms.auth.api.signin.GoogleSignIn.getSignedInAccountFromIntent(action.intent)
                viewModelScope.launch {
                    runCatching {
                        val account = task.getResult(com.google.android.gms.common.api.ApiException::class.java)
                        val email = account.email
                        if (!email.isNullOrBlank()) {
                            googleDriveBackupManager?.onAccountConnected(email)
                        } else {
                            val noAccount = getLocalizedString(R.string.drive_backup_no_account_selected)
                            showError(noAccount)
                        }
                    }.onFailure { err ->
                        Log.e("SystemSettingsVM", "Google Sign-In failed", err)
                        val authErr = getLocalizedString(R.string.drive_backup_error_auth)
                        showError("$authErr (${err.message})")
                    }
                }
            }

            SystemSettingsAction.DisconnectGoogleDriveClicked -> {
                googleDriveBackupManager?.disconnect()
            }

            is SystemSettingsAction.SelectDriveBackupRole -> {
                googleDriveBackupManager?.setRole(action.role)
            }

            SystemSettingsAction.CheckCloudBackupsNow -> {
                viewModelScope.launch {
                    googleDriveBackupManager?.checkForIncomingBackups()
                }
            }

            SystemSettingsAction.QueueLatestSnapshotForUpload -> {
                googleDriveBackupManager?.queueLatestLocalSnapshotForUpload()
            }

            SystemSettingsAction.RestoreDownloadedCloudSnapshot -> {
                val downloaded = googleDriveBackupManager?.state?.value?.downloadedSnapshot
                if (downloaded != null) {
                    operationState.update { currentState ->
                        currentState.copy(pendingRestoreSnapshot = downloaded)
                    }
                }
            }

            SystemSettingsAction.ChooseSharedFolderClicked -> {
                if (sharedFolderBackupManager?.canUseSharedFolder != true) return
                emitEffect(SystemSettingsEffect.LaunchSharedFolderPicker)
            }

            is SystemSettingsAction.SetGoogleDriveBoardMobileData -> {
                if (sharedFolderBackupManager?.canUseSharedFolder != true) return
                if (action.enabled && state.value.googleDriveBoardFolderName == null) {
                    onAction(SystemSettingsAction.ChooseGoogleDriveBoardFolder)
                } else {
                    viewModelScope.launch { settingsRepository.updateGoogleDriveBoardUpload(action.enabled) }
                }
            }

            SystemSettingsAction.ChooseGoogleDriveBoardFolder -> {
                if (sharedFolderBackupManager?.canUseSharedFolder != true) return
                val client = (getApplication<Application>() as? MyApplication)?.appContainer?.googleDriveBoardStorageClient
                    ?: return
                viewModelScope.launch {
                    try {
                        emitEffect(SystemSettingsEffect.LaunchGoogleDriveBoardFolderPicker(client.createFolderPicker()))
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        emitEffect(SystemSettingsEffect.ShowError(getLocalizedString(R.string.google_drive_board_authorization_required)))
                    }
                }
            }

            is SystemSettingsAction.GoogleDriveBoardFolderResult -> {
                if (sharedFolderBackupManager?.canUseSharedFolder != true) return
                val client = (getApplication<Application>() as? MyApplication)?.appContainer?.googleDriveBoardStorageClient
                    ?: return
                viewModelScope.launch {
                    try {
                        val folder = client.selectedFolder(action.data)
                        settingsRepository.updateGoogleDriveBoardUpload(allowMobileData = true, selectedFolderUri = folder.toString())
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        if (error is ApiException && error.statusCode == CommonStatusCodes.CANCELED) return@launch
                        val message = when {
                            error is GoogleDriveBoardFolderNotWritable -> R.string.google_drive_board_folder_not_writable
                            error is ApiException && (error.statusCode == CommonStatusCodes.DEVELOPER_ERROR ||
                                error.statusMessage?.contains("UNREGISTERED_ON_API_CONSOLE") == true) ->
                                R.string.google_drive_board_client_not_registered
                            else -> R.string.google_drive_board_authorization_required
                        }
                        emitEffect(SystemSettingsEffect.ShowError(getLocalizedString(message)))
                    }
                }
            }

            is SystemSettingsAction.ShareFolderInDrive -> {
                if (sharedFolderBackupManager?.canUseSharedFolder != true) return
                val recipient = action.recipient.trim()
                val folder = sharedFolderBackupManager.state.value
                val folderUri = folder.folderUri
                if (folderUri != null && folder.isConfigured && android.util.Patterns.EMAIL_ADDRESS.matcher(recipient).matches()) {
                    emitEffect(
                        SystemSettingsEffect.OpenDriveFolderSharing(
                            folder = folderUri.toUri(),
                            folderName = folder.folderDisplayName,
                            recipient = recipient,
                        ),
                    )
                }
            }

            is SystemSettingsAction.SharedFolderSelected -> {
                connectBoardFolder(action.treeUri)
            }

            SystemSettingsAction.ClearSharedFolderClicked -> {
                sharedFolderBackupManager?.clearSelectedFolder()
                viewModelScope.launch {
                    boardSharingManager?.clearChildSetup()
                    settingsRepository.updateGoogleDriveBoardUpload(allowMobileData = false)
                }
            }

            SystemSettingsAction.ImportTherapistProfileClicked -> {
                emitEffect(SystemSettingsEffect.OpenTherapistProfileImportPicker)
            }

            is SystemSettingsAction.TherapistProfileFileSelected -> {
                viewModelScope.launch {
                    boardSharingManager?.importTherapistProfile(action.uri)
                        ?.onSuccess { imported ->
                            operationState.update {
                                it.copy(selectedPublishProfileId = imported.profileId)
                            }
                            boardSharingManager.caregiverState.value.statusMessage?.let { msg ->
                                emitEffect(SystemSettingsEffect.ShowMessage(msg))
                            }
                        }
                        ?.onFailure {
                            boardSharingManager.caregiverState.value.errorMessage?.let { err ->
                                emitEffect(SystemSettingsEffect.ShowError(err))
                            }
                        }
                }
            }

            is SystemSettingsAction.SelectProfileToPublish -> {
                operationState.update {
                    it.copy(selectedPublishProfileId = action.profileId)
                }
                state.value.availablePublishedBoardsInChildFolder.firstOrNull { it.profileId == action.profileId }
                    ?.let { onAction(SystemSettingsAction.AssignChildProfileSelected(it.profileId, it.profileName)) }
            }

            is SystemSettingsAction.ExportSelectedProfileClicked -> {
                val targetId = action.profileId
                if (state.value.isBusy) return
                val targetName = state.value.availableProfiles
                    .firstOrNull { it.profileId == targetId }
                    ?.profileName
                    ?.replace(Regex("[^A-Za-z0-9_\\u0590-\\u05FF-]"), "_")
                    ?.ifBlank { targetId }
                    ?: return
                val fileName = "MyAAC_Profile_${targetName}.zip"
                if (action.share) {
                    val manager = boardSharingManager ?: return
                    operationState.update { it.copy(isSharing = true) }
                    viewModelScope.launch {
                        try {
                            manager.shareProfilePackage(targetId, fileName).fold(
                                onSuccess = { emitEffect(SystemSettingsEffect.ShareBackup(it, R.string.system_share_profile_file)) },
                                onFailure = { emitEffect(SystemSettingsEffect.ShowError(getLocalizedString(R.string.board_sharing_export_profile_failed))) },
                            )
                        } finally {
                            operationState.update { it.copy(isSharing = false) }
                        }
                    }
                } else {
                    emitEffect(SystemSettingsEffect.OpenSingleProfileExportPicker(fileName, targetId))
                }
            }

            is SystemSettingsAction.ExportSelectedProfileDestinationPicked -> {
                val manager = boardSharingManager ?: return
                if (state.value.isBusy) return
                operationState.update { it.copy(isExporting = true) }
                viewModelScope.launch {
                    try {
                        manager.exportProfilePackage(action.profileId, action.uri)
                            .onSuccess {
                                manager.caregiverState.value.statusMessage?.let { msg ->
                                    emitEffect(SystemSettingsEffect.ShowStatusToast(msg))
                                }
                            }
                            .onFailure {
                                manager.caregiverState.value.errorMessage?.let { err ->
                                    emitEffect(SystemSettingsEffect.ShowError(err))
                                }
                            }
                    } finally {
                        operationState.update { it.copy(isExporting = false) }
                    }
                }
            }

            SystemSettingsAction.PublishSelectedBoardClicked -> {
                val current = state.value
                if (!current.canPublishToBoardFolder) return
                val targetId = current.selectedPublishProfileId ?: return
                if (current.availableProfiles.none { it.profileId == targetId }) return
                viewModelScope.launch {
                    boardSharingManager?.publishBoard(targetId)
                        ?.onSuccess { publication ->
                            boardSharingManager.caregiverState.value.statusMessage?.let { msg ->
                                emitEffect(SystemSettingsEffect.ShowStatusToast(msg))
                            }
                            if (current.childSharedFolderUri != null && !current.isChildSharedFolderAccessRevoked) {
                                val received = boardSharingManager.refreshAvailablePublishedBoardsInChildFolder().getOrNull()
                                if (received?.any {
                                        it.profileId == publication.profileId && it.revision == publication.revision
                                    } == true
                                ) {
                                    boardSharingManager.assignChildProfile(publication.profileId, publication.profileName)
                                }
                            }
                        }
                        ?.onFailure {
                            boardSharingManager.caregiverState.value.errorMessage?.let { err ->
                                emitEffect(SystemSettingsEffect.ShowError(err))
                            }
                        }
                }
            }

            is SystemSettingsAction.ChildSharedFolderSelected -> {
                viewModelScope.launch {
                    boardSharingManager?.onChildFolderSelected(action.treeUri)
                        ?.onSuccess {
                            boardSharingManager.caregiverState.value.statusMessage?.let { msg ->
                                emitEffect(SystemSettingsEffect.ShowStatusToast(msg))
                            }
                        }
                        ?.onFailure {
                            boardSharingManager.caregiverState.value.errorMessage?.let { err ->
                                emitEffect(SystemSettingsEffect.ShowError(err))
                            }
                        }
                }
            }

            SystemSettingsAction.RefreshChildFolderBoardsClicked -> {
                viewModelScope.launch {
                    boardSharingManager?.refreshAvailablePublishedBoardsInChildFolder()
                }
            }

            is SystemSettingsAction.AssignChildProfileSelected -> {
                viewModelScope.launch {
                    boardSharingManager?.assignChildProfile(
                        profileId = action.profileId,
                        profileName = action.profileName,
                    )?.onSuccess {
                        boardSharingManager.caregiverState.value.statusMessage?.let { msg ->
                            emitEffect(SystemSettingsEffect.ShowStatusToast(msg))
                        }
                    }
                }
            }

            SystemSettingsAction.SignInCaregiverAccountClicked -> {
                val intent = caregiverSeatManager?.getSignInIntent()
                if (intent != null) {
                    emitEffect(SystemSettingsEffect.LaunchCaregiverAccountSignIn(intent))
                } else {
                    viewModelScope.launch {
                        val msg = getLocalizedString(R.string.caregiver_seat_identity_not_configured)
                        showError(msg)
                    }
                }
            }

            is SystemSettingsAction.CaregiverAccountSignInResultReceived -> {
                viewModelScope.launch {
                    caregiverSeatManager?.handleSignInResult(action.intent)
                        ?.onSuccess {
                            caregiverSeatManager.state.value.statusMessage?.let { msg ->
                                emitEffect(SystemSettingsEffect.ShowStatusToast(msg))
                            }
                        }
                        ?.onFailure {
                            caregiverSeatManager.state.value.errorMessage?.let { err ->
                                emitEffect(SystemSettingsEffect.ShowError(err))
                            }
                        }
                }
            }

            SystemSettingsAction.SignOutCaregiverAccountClicked -> {
                viewModelScope.launch {
                    caregiverSeatManager?.signOut()
                        ?.onSuccess {
                            caregiverSeatManager.state.value.statusMessage?.let { msg ->
                                emitEffect(SystemSettingsEffect.ShowStatusToast(msg))
                            }
                        }
                }
            }

            SystemSettingsAction.RestoreAndLinkCaregiverPurchaseClicked -> {
                viewModelScope.launch {
                    caregiverSeatManager?.restoreAndLinkPurchase()
                        ?.onSuccess {
                            caregiverSeatManager.state.value.statusMessage?.let { msg ->
                                emitEffect(SystemSettingsEffect.ShowStatusToast(msg))
                            }
                        }
                        ?.onFailure {
                            caregiverSeatManager.state.value.errorMessage?.let { err ->
                                emitEffect(SystemSettingsEffect.ShowError(err))
                            }
                        }
                }
            }

            SystemSettingsAction.RefreshCaregiverSeatsClicked -> {
                viewModelScope.launch {
                    caregiverSeatManager?.refreshSeatStatus()
                        ?.onFailure {
                            caregiverSeatManager.state.value.errorMessage?.let { err ->
                                emitEffect(SystemSettingsEffect.ShowError(err))
                            }
                        }
                }
            }

            is SystemSettingsAction.InviteSecondCaregiverClicked -> {
                viewModelScope.launch {
                    caregiverSeatManager?.inviteSecondCaregiver(action.email)
                        ?.onSuccess {
                            caregiverSeatManager.state.value.statusMessage?.let { msg ->
                                emitEffect(SystemSettingsEffect.ShowStatusToast(msg))
                            }
                        }
                        ?.onFailure {
                            caregiverSeatManager.state.value.errorMessage?.let { err ->
                                emitEffect(SystemSettingsEffect.ShowError(err))
                            }
                        }
                }
            }

            is SystemSettingsAction.ReplaceSecondCaregiverClicked -> {
                viewModelScope.launch {
                    caregiverSeatManager?.replaceSecondCaregiver(action.email)
                        ?.onSuccess {
                            caregiverSeatManager.state.value.statusMessage?.let { msg ->
                                emitEffect(SystemSettingsEffect.ShowStatusToast(msg))
                            }
                        }
                        ?.onFailure {
                            caregiverSeatManager.state.value.errorMessage?.let { err ->
                                emitEffect(SystemSettingsEffect.ShowError(err))
                            }
                        }
                }
            }

            SystemSettingsAction.RemoveSecondCaregiverClicked -> {
                viewModelScope.launch {
                    caregiverSeatManager?.removeSecondCaregiver()
                        ?.onSuccess {
                            caregiverSeatManager.state.value.statusMessage?.let { msg ->
                                emitEffect(SystemSettingsEffect.ShowStatusToast(msg))
                            }
                        }
                        ?.onFailure {
                            caregiverSeatManager.state.value.errorMessage?.let { err ->
                                emitEffect(SystemSettingsEffect.ShowError(err))
                            }
                        }
                }
            }

            is SystemSettingsAction.OpenOneDrivePickerClicked -> {
                openOneDrivePicker(action.target)
            }

            SystemSettingsAction.DismissOneDrivePicker -> {
                oneDriveBrowserState.update {
                    it.copy(isVisible = false, errorMessage = null)
                }
            }

            SystemSettingsAction.StartOneDriveSignInClicked -> {
                val writeRequired = oneDriveBrowserState.value.target ==
                    OneDrivePickerTarget.CAREGIVER_READ_WRITE
                val authMgr = oneDriveAuthManager
                if (authMgr == null) {
                    viewModelScope.launch {
                        val msg = getLocalizedString(R.string.onedrive_picker_not_configured)
                        oneDriveBrowserState.update { it.copy(errorMessage = msg) }
                    }
                } else {
                    authMgr.beginAuthorization(writeRequired = writeRequired)
                        .onSuccess { authUrl ->
                            emitEffect(SystemSettingsEffect.LaunchExternalBrowserUrl(authUrl))
                        }
                        .onFailure { err ->
                            oneDriveBrowserState.update {
                                it.copy(errorMessage = err.message)
                            }
                        }
                }
            }

            SystemSettingsAction.SignOutOneDriveClicked -> {
                oneDriveAuthManager?.signOut()
                oneDriveBrowserState.update {
                    it.copy(
                        breadcrumbs = emptyList(),
                        folders = emptyList(),
                        isLoadingFolders = false,
                        isCreatingFolder = false,
                        errorMessage = null,
                    )
                }
            }

            is SystemSettingsAction.SelectOneDrivePickerTab -> {
                oneDriveBrowserState.update {
                    it.copy(
                        activeTab = action.tab,
                        breadcrumbs = emptyList(),
                        folders = emptyList(),
                        errorMessage = null,
                    )
                }
                if (action.tab != OneDriveBrowseTab.SHARED_LINK && canBrowseOneDriveNow()) {
                    loadOneDriveRoot()
                }
            }

            is SystemSettingsAction.OpenOneDriveSubfolder -> {
                openOneDriveSubfolder(action.folder)
            }

            SystemSettingsAction.NavigateUpOneDrivePicker -> {
                navigateUpOneDrivePicker()
            }

            SystemSettingsAction.RefreshOneDrivePicker -> {
                refreshOneDrivePicker()
            }

            is SystemSettingsAction.UpdateOneDriveNewFolderName -> {
                oneDriveBrowserState.update {
                    it.copy(newFolderNameInput = action.name, errorMessage = null)
                }
            }

            SystemSettingsAction.CreateOneDriveSubfolderClicked -> {
                createOneDriveSubfolder()
            }

            is SystemSettingsAction.UpdateOneDriveShareLink -> {
                oneDriveBrowserState.update {
                    it.copy(
                        shareLinkInput = action.link,
                        breadcrumbs = emptyList(),
                        folders = emptyList(),
                        errorMessage = null,
                    )
                }
            }

            SystemSettingsAction.ResolveOneDriveShareLinkClicked -> {
                resolveOneDriveShareLink()
            }

            SystemSettingsAction.ConfirmCurrentOneDriveFolderClicked -> {
                confirmCurrentOneDriveFolder()
            }

        }
    }

    private fun updateSpeakOnTilePress(
        value: Boolean,
    ) {
        viewModelScope.launch {
            runCatching {
                settingsRepository
                    .updateSpeakOnTilePress(value)
            }.onFailure { error ->
                showError(
                    message = error.message
                        ?: "Failed to update speech setting.",
                )
            }
        }
    }

    private fun updateTilesUseTts(
        value: Boolean,
    ) {
        viewModelScope.launch {
            runCatching {
                settingsRepository
                    .updateTilesUseTts(value)
                aacRepository.reload()
            }.onFailure { error ->
                showError(
                    message = error.message
                        ?: "Failed to update TTS setting.",
                )
            }
        }
    }

    private fun updateGender(
        value: Gender,
    ) {
        viewModelScope.launch {
            runCatching {
                settingsRepository
                    .updateUserGender(value)
            }.onFailure { error ->
                showError(
                    message = error.message
                        ?: "Failed to update grammatical gender.",
                )
            }
        }
    }

    private fun retryLanguageChange() {
        val retryLanguage = operationState.value.pendingLanguageRetryCode
        if (retryLanguage == null) {
            languageDownloadHelper.clearError()
            return
        }
        changeLanguage(retryLanguage)
    }

    private fun changeLanguage(
        requestedLanguage: String,
    ) {
        val normalizedLanguage =
            LocaleHelper.normalize(
                requestedLanguage
            )

        if (
            normalizedLanguage ==
            state.value.languageCode
        ) {
            languageDownloadHelper.clearError()
            operationState.update { currentState ->
                currentState.copy(pendingLanguageRetryCode = null)
            }
            return
        }

        if (
            state.value
                .isLanguageOperationRunning
        ) {
            return
        }

        languageDownloadHelper.clearError()
        operationState.update { currentState ->
            currentState.copy(
                pendingLanguageRetryCode = null,
                errorMessage = null,
            )
        }

        languageDownloadHelper.downloadLanguage(
            languageCode = normalizedLanguage,
        ) { downloadSucceeded ->
            if (!downloadSucceeded) {
                operationState.update { currentState ->
                    currentState.copy(
                        pendingLanguageRetryCode = normalizedLanguage,
                    )
                }
                showError(
                    message =
                        "Failed to download the selected language.",
                )

                return@downloadLanguage
            }

            viewModelScope.launch {
                runCatching {
                    settingsRepository
                        .updateInterfaceLanguageCode(
                            normalizedLanguage
                        )
                }.onSuccess {
                    operationState.update { currentState ->
                        currentState.copy(
                            pendingLanguageRetryCode = null,
                        )
                    }
                    emitEffect(
                        SystemSettingsEffect
                            .RecreateActivity
                    )
                }.onFailure { error ->
                    operationState.update { currentState ->
                        currentState.copy(
                            pendingLanguageRetryCode = normalizedLanguage,
                        )
                    }
                    showError(
                        message = error.message
                            ?: "Failed to change language.",
                    )
                }
            }
        }
    }

    private val hasBackupEntitlement: Boolean
        get() = familyEntitlementProvider?.currentEntitlement()?.hasFamilyEntitlement == true

    private fun requestBackupDestination() {
        if (!state.value.canRunBackupOperation) {
            return
        }

        emitEffect(
            SystemSettingsEffect
                .OpenBackupDestinationPicker(
                    suggestedFileName =
                        createBackupFileName(),
                )
        )
    }

    private fun exportBackup(
        uri: android.net.Uri,
    ) {
        if (!state.value.canRunBackupOperation) {
            return
        }

        backupManager.clearResult()

        operationState.update { currentState ->
            currentState.copy(
                isExporting = true,
                errorMessage = null,
            )
        }

        observeBackupOperationCompletion(
            operation =
                SystemBackupOperation.EXPORT,
        )

        backupManager.exportDatabase(
            uri = uri,
            contentResolver =
                getApplication<Application>()
                    .contentResolver,
        )
    }

    private fun importBackup(
        uri: android.net.Uri,
    ) {
        if (!state.value.canRunBackupOperation) {
            return
        }

        backupManager.clearResult()

        operationState.update { currentState ->
            currentState.copy(
                isImporting = true,
                errorMessage = null,
            )
        }

        observeBackupOperationCompletion(
            operation =
                SystemBackupOperation.IMPORT,
        )

        backupManager.importDatabase(
            uri = uri,
            contentResolver =
                getApplication<Application>()
                    .contentResolver,
        )
    }

    private fun shareBackup() {
        if (!state.value.canRunBackupOperation) {
            return
        }

        operationState.update { currentState ->
            currentState.copy(
                isSharing = true,
                errorMessage = null,
            )
        }

        backupManager.exportAndShare { uri ->
            operationState.update { currentState ->
                currentState.copy(
                    isSharing = false,
                )
            }

            if (uri != null) {
                emitEffect(
                    SystemSettingsEffect.ShareBackup(
                        uri = uri,
                    )
                )
            } else {
                showError(
                    message =
                        "Failed to create the backup file.",
                )
            }
        }
    }

    private fun resetToDefault() {
        if (state.value.isBusy) {
            return
        }

        backupManager.clearResult()

        operationState.update { currentState ->
            currentState.copy(
                showResetConfirmation = false,
                isResetting = true,
                errorMessage = null,
            )
        }

        observeBackupOperationCompletion(
            operation =
                SystemBackupOperation.RESET,
        )

        backupManager.resetToDefault()
    }

    private fun observeBackupOperationCompletion(
        operation: SystemBackupOperation,
    ) {
        viewModelScope.launch {
            val result =
                backupManager.result
                    .filterNotNull()
                    .first()

            when (operation) {
                SystemBackupOperation.EXPORT -> {
                    operationState.update { currentState ->
                        currentState.copy(
                            isExporting = false,
                        )
                    }
                }

                SystemBackupOperation.IMPORT -> {
                    operationState.update { currentState ->
                        currentState.copy(
                            isImporting = false,
                        )
                    }
                }

                SystemBackupOperation.RESET -> {
                    operationState.update { currentState ->
                        currentState.copy(
                            isResetting = false,
                        )
                    }
                }
            }

            if (result.isSuccess) {
                emitEffect(
                    SystemSettingsEffect.ShowMessage(
                        message = result.message,
                    )
                )
            } else {
                backupManager.clearResult()
                showError(
                    message = result.message,
                )
            }
        }
    }

    private fun createBackupFileName(): String {
        val timestamp =
            SimpleDateFormat(
                "yyyy-MM-dd_HH-mm",
                Locale.US,
            ).format(Date())

        return "MyAACApp_Backup_$timestamp.zip"
    }

    private fun emitEffect(
        effect: SystemSettingsEffect,
    ) {
        viewModelScope.launch {
            _effects.emit(effect)
        }
    }

    private fun showError(
        message: String,
    ) {
        operationState.update { currentState ->
            currentState.copy(
                errorMessage = message,
            )
        }

        emitEffect(
            SystemSettingsEffect.ShowError(
                message = message,
            )
        )
    }

    private suspend fun getLocalizedString(
        @androidx.annotation.StringRes resId: Int,
    ): String {
        val app = getApplication<Application>()
        val localizedContext = if (settingsRepository.hasExplicitInterfaceLanguagePreference()) {
            LocaleHelper.createLocalizedContext(
                app,
                settingsRepository.interfaceLanguageCodeFlow.first(),
            )
        } else {
            app
        }
        return localizedContext.getString(resId)
    }

    private fun canBrowseOneDriveNow(
        target: OneDrivePickerTarget = oneDriveBrowserState.value.target,
    ): Boolean {
        val auth = oneDriveAuthManager?.state?.value ?: return false
        val writeNeeded = target == OneDrivePickerTarget.CAREGIVER_READ_WRITE
        return auth.isConfigured && auth.isSignedIn && (!writeNeeded || auth.hasWriteScope)
    }

    private fun openOneDrivePicker(target: OneDrivePickerTarget) {
        if (target == OneDrivePickerTarget.CAREGIVER_READ_WRITE &&
            sharedFolderBackupManager?.canUseSharedFolder != true
        ) {
            return
        }
        if (target == OneDrivePickerTarget.CHILD_READ_ONLY &&
            boardSharingManager?.canUseChildUpdates != true
        ) {
            return
        }

        oneDriveAuthManager?.clearError()
        oneDriveAuthManager?.refreshStateFromStore()
        val initialTab = if (target == OneDrivePickerTarget.CHILD_READ_ONLY) {
            OneDriveBrowseTab.SHARED_LINK
        } else {
            OneDriveBrowseTab.MY_FILES
        }

        oneDriveBrowserState.value = OneDriveBrowserInternalState(
            isVisible = true,
            target = target,
            activeTab = initialTab,
        )

        if (initialTab == OneDriveBrowseTab.MY_FILES && canBrowseOneDriveNow(target)) {
            loadOneDriveRoot()
        }
    }

    private fun loadOneDriveRoot() {
        val graph = oneDriveGraphApi ?: return
        val writeRequired = oneDriveBrowserState.value.target ==
            OneDrivePickerTarget.CAREGIVER_READ_WRITE
        viewModelScope.launch {
            oneDriveBrowserState.update {
                it.copy(isLoadingFolders = true, errorMessage = null)
            }
            try {
                val (root, children) = withPickerGraphCall(writeRequired) { token ->
                    val rootFolder = graph.getMyDriveRoot(token)
                    rootFolder to graph.listSubfolders(token, rootFolder)
                }
                oneDriveBrowserState.update {
                    it.copy(isLoadingFolders = false, breadcrumbs = listOf(root), folders = children, errorMessage = null)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                val msg = mapOneDrivePickerError(err)
                oneDriveBrowserState.update {
                    it.copy(isLoadingFolders = false, errorMessage = msg)
                }
            }
        }
    }

    private fun openOneDriveSubfolder(folder: OneDriveFolderItem) {
        val graph = oneDriveGraphApi ?: return
        viewModelScope.launch {
            val nextBreadcrumbs = oneDriveBrowserState.value.breadcrumbs + folder
            oneDriveBrowserState.update {
                it.copy(
                    breadcrumbs = nextBreadcrumbs,
                    isLoadingFolders = true,
                    errorMessage = null,
                )
            }
            try {
                val children = withPickerGraphCall(writeRequired = false) { token ->
                    graph.listSubfolders(token, folder)
                }
                oneDriveBrowserState.update {
                    it.copy(
                        isLoadingFolders = false,
                        folders = children,
                        errorMessage = null,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                val msg = mapOneDrivePickerError(err)
                oneDriveBrowserState.update {
                    it.copy(
                        breadcrumbs = it.breadcrumbs.dropLast(1),
                        isLoadingFolders = false,
                        errorMessage = msg,
                    )
                }
            }
        }
    }

    private fun navigateUpOneDrivePicker() {
        val current = oneDriveBrowserState.value
        if (current.breadcrumbs.isEmpty()) return
        if (current.activeTab == OneDriveBrowseTab.MY_FILES && current.breadcrumbs.size <= 1) return

        val parentCrumbs = current.breadcrumbs.dropLast(1)
        if (parentCrumbs.isNotEmpty()) {
            val parentFolder = parentCrumbs.last()
            val graph = oneDriveGraphApi ?: return
            viewModelScope.launch {
                oneDriveBrowserState.update {
                    it.copy(
                        breadcrumbs = parentCrumbs,
                        isLoadingFolders = true,
                        errorMessage = null,
                    )
                }
                try {
                    val children = withPickerGraphCall(writeRequired = false) { token ->
                        graph.listSubfolders(token, parentFolder)
                    }
                    oneDriveBrowserState.update {
                        it.copy(isLoadingFolders = false, folders = children, errorMessage = null)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (err: Throwable) {
                    val msg = mapOneDrivePickerError(err)
                    oneDriveBrowserState.update {
                        it.copy(isLoadingFolders = false, errorMessage = msg)
                    }
                }
            }
        } else {
            oneDriveBrowserState.update {
                it.copy(breadcrumbs = emptyList(), folders = emptyList(), errorMessage = null)
            }
        }
    }

    private fun refreshOneDrivePicker() {
        val current = oneDriveBrowserState.value
        val activeFolder = current.breadcrumbs.lastOrNull()
        if (activeFolder != null) {
            val graph = oneDriveGraphApi ?: return
            viewModelScope.launch {
                oneDriveBrowserState.update {
                    it.copy(isLoadingFolders = true, errorMessage = null)
                }
                try {
                    val children = withPickerGraphCall(writeRequired = false) { token ->
                        graph.listSubfolders(token, activeFolder)
                    }
                    oneDriveBrowserState.update {
                        it.copy(isLoadingFolders = false, folders = children, errorMessage = null)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (err: Throwable) {
                    val msg = mapOneDrivePickerError(err)
                    oneDriveBrowserState.update {
                        it.copy(isLoadingFolders = false, errorMessage = msg)
                    }
                }
            }
        } else if (current.activeTab != OneDriveBrowseTab.SHARED_LINK) {
            loadOneDriveRoot()
        }
    }

    private fun createOneDriveSubfolder() {
        val graph = oneDriveGraphApi ?: return
        val current = oneDriveBrowserState.value
        val parentFolder = current.breadcrumbs.lastOrNull() ?: return
        val folderName = current.newFolderNameInput.trim()
        if (folderName.isEmpty()) return

        viewModelScope.launch {
            oneDriveBrowserState.update {
                it.copy(isCreatingFolder = true, errorMessage = null)
            }
            try {
                val created = withPickerGraphCall(writeRequired = true) { token ->
                    graph.createSubfolder(token, parentFolder, folderName)
                }
                oneDriveBrowserState.update {
                    it.copy(
                        isCreatingFolder = false,
                        newFolderNameInput = "",
                        breadcrumbs = it.breadcrumbs + created,
                        folders = emptyList(),
                        errorMessage = null,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                val msg = if (err is OneDriveGraphHttpException && err.isForbidden) {
                    getLocalizedString(R.string.onedrive_folder_write_permission_required)
                } else {
                    mapOneDrivePickerError(err)
                }
                oneDriveBrowserState.update {
                    it.copy(isCreatingFolder = false, errorMessage = msg)
                }
            }
        }
    }

    private fun resolveOneDriveShareLink() {
        val graph = oneDriveGraphApi ?: return
        val current = oneDriveBrowserState.value
        if (current.isLoadingFolders || current.activeTab != OneDriveBrowseTab.SHARED_LINK) return
        val rawLink = current.shareLinkInput.trim()
        if (rawLink.isEmpty()) return

        viewModelScope.launch {
            val uri = runCatching { URI(rawLink) }.getOrNull()
            if (uri?.scheme?.lowercase() !in setOf("https", "http") || uri?.host.isNullOrBlank()) {
                val message = getLocalizedString(R.string.onedrive_picker_invalid_link)
                oneDriveBrowserState.update { it.copy(errorMessage = message) }
                return@launch
            }
            oneDriveBrowserState.update {
                it.copy(isLoadingFolders = true, errorMessage = null)
            }
            try {
                val (resolved, subfolders) = withPickerGraphCall(writeRequired = false) { token ->
                    val folder = graph.resolveShareLink(token, rawLink)
                    val children = graph.listSubfolders(token, folder)
                    folder to children
                }
                oneDriveBrowserState.update {
                    if (!it.isVisible || it.activeTab != OneDriveBrowseTab.SHARED_LINK) return@update it
                    it.copy(
                        isLoadingFolders = false,
                        breadcrumbs = listOf(resolved),
                        folders = subfolders,
                        errorMessage = null,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                val msg = if (err is OneDriveGraphHttpException && (err.statusCode == 400 || err.isNotFound)) {
                    getLocalizedString(R.string.onedrive_picker_link_unavailable)
                } else {
                    mapOneDrivePickerError(err)
                }
                oneDriveBrowserState.update {
                    if (!it.isVisible || it.activeTab != OneDriveBrowseTab.SHARED_LINK) return@update it
                    it.copy(isLoadingFolders = false, errorMessage = msg)
                }
            }
        }
    }

    private fun confirmCurrentOneDriveFolder() {
        val current = oneDriveBrowserState.value
        val selectedFolder = current.breadcrumbs.lastOrNull() ?: return
        val folderUri = OneDriveFolderRef(
            driveId = selectedFolder.driveId,
            itemId = selectedFolder.itemId,
            displayName = selectedFolder.name,
            shareId = selectedFolder.shareId,
        ).toUri(uriParser)

        oneDriveBrowserState.update {
            it.copy(isVisible = false, errorMessage = null)
        }

        connectBoardFolder(folderUri)
    }

    private fun connectBoardFolder(folderUri: Uri) {
        val publishing = sharedFolderBackupManager ?: return
        val sharing = boardSharingManager ?: return
        viewModelScope.launch {
            // Take a write grant first so the read-only setup can preserve it when available.
            val publishResult = publishing.onFolderSelectedSuspend(folderUri)
            val receiveResult = sharing.onChildFolderSelected(folderUri)
            if (publishResult.isSuccess || receiveResult.isSuccess) {
                settingsRepository.updateGoogleDriveBoardUpload(allowMobileData = false)
                val message = if (publishResult.isFailure) {
                    getLocalizedString(R.string.board_sharing_receive_only)
                } else {
                    publishing.state.value.statusMessage
                }
                message?.let { emitEffect(SystemSettingsEffect.ShowStatusToast(it)) }
            } else {
                val message = sharing.caregiverState.value.errorMessage ?: publishing.state.value.errorMessage
                message?.let { emitEffect(SystemSettingsEffect.ShowError(it)) }
            }
        }
    }

    private suspend fun <T> withPickerGraphCall(
        writeRequired: Boolean,
        block: suspend (accessToken: String) -> T,
    ): T {
        val authMgr = oneDriveAuthManager
            ?: throw OneDriveSignInRequiredException(
                getLocalizedString(R.string.onedrive_picker_not_configured),
            )
        val token = authMgr.getValidAccessToken(writeRequired = writeRequired)
        return try {
            block(token)
        } catch (httpErr: OneDriveGraphHttpException) {
            if (httpErr.isUnauthorized) {
                val refreshed = authMgr.forceRefreshAccessToken(writeRequired = writeRequired)
                block(refreshed)
            } else {
                throw httpErr
            }
        }
    }

    private suspend fun mapOneDrivePickerError(err: Throwable): String {
        return when {
            err is OneDriveSignInRequiredException ->
                getLocalizedString(R.string.shared_folder_onedrive_sign_in_required)
            err is OneDriveGraphHttpException && err.isUnauthorized ->
                getLocalizedString(R.string.shared_folder_onedrive_sign_in_required)
            err is OneDriveGraphHttpException && err.isForbidden ->
                getLocalizedString(R.string.shared_folder_error_revoked)
            else ->
                err.message?.takeIf { it.isNotBlank() }
                    ?: getLocalizedString(R.string.shared_folder_setup_error)
        }
    }

    override fun onCleared() {
        languageDownloadHelper.unregister()
    }
}

private data class OneDriveBrowserInternalState(
    val isVisible: Boolean = false,
    val target: OneDrivePickerTarget = OneDrivePickerTarget.CAREGIVER_READ_WRITE,
    val activeTab: OneDriveBrowseTab = OneDriveBrowseTab.MY_FILES,
    val breadcrumbs: List<OneDriveFolderItem> = emptyList(),
    val folders: List<OneDriveFolderItem> = emptyList(),
    val isLoadingFolders: Boolean = false,
    val isCreatingFolder: Boolean = false,
    val shareLinkInput: String = "",
    val newFolderNameInput: String = "",
    val errorMessage: String? = null,
)

private data class GeneralSystemSettings(
    val speakOnTilePress: Boolean,
    val tilesUseTts: Boolean,
    val languageCode: String,
    val userGender: Gender,
)

private data class SystemOperationStatus(
    val downloadStatus: DownloadStatus,
    val backupStatus: String?,
    val operation: SystemSettingsOperationState,
)

private data class SystemSettingsOperationState(
    val showResetConfirmation: Boolean = false,
    val isImporting: Boolean = false,
    val isExporting: Boolean = false,
    val isSharing: Boolean = false,
    val isResetting: Boolean = false,
    val pendingLanguageRetryCode: String? = null,
    val pendingRestoreSnapshot: AutomaticBackupSnapshot? = null,
    val selectedPublishProfileId: String? = null,
    val errorMessage: String? = null,
)

private enum class SystemBackupOperation {
    IMPORT,
    EXPORT,
    RESET,
}

private fun <T> Flow<T>.asStateFlow(
    scope: CoroutineScope,
    initialValue: T,
): StateFlow<T> {
    return stateIn(
        scope = scope,
        started =
            SharingStarted.WhileSubscribed(
                stopTimeoutMillis = 5_000,
            ),
        initialValue = initialValue,
    )
}
