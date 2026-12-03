package com.kon.myaacapp.ui.admin.system

import androidx.compose.runtime.Immutable
import com.kon.myaacapp.core.locale.DownloadStatus
import com.kon.myaacapp.domain.entitlement.CaregiverInviteStatus
import com.kon.myaacapp.domain.entitlement.CaregiverSeatRole
import com.kon.myaacapp.domain.entitlement.FamilySeatStatus
import com.kon.myaacapp.domain.service.Gender
import com.kon.myaacapp.service.backup.PublishedBoardSummary
import com.kon.myaacapp.service.backup.onedrive.OneDriveBrowseTab
import com.kon.myaacapp.service.backup.onedrive.OneDriveFolderRef
import com.kon.myaacapp.service.backup.onedrive.OneDriveFolderItem
import com.kon.myaacapp.service.backup.onedrive.OneDrivePickerTarget

@Immutable
data class OneDrivePickerUiState(
    val isVisible: Boolean = false,
    val target: OneDrivePickerTarget = OneDrivePickerTarget.CAREGIVER_READ_WRITE,
    val isConfigured: Boolean = false,
    val isSignedIn: Boolean = false,
    val hasWriteScope: Boolean = false,
    val accountEmail: String? = null,
    val accountDisplayName: String? = null,
    val isAuthenticating: Boolean = false,
    val activeTab: OneDriveBrowseTab = OneDriveBrowseTab.MY_FILES,
    val breadcrumbs: List<OneDriveFolderItem> = emptyList(),
    val folders: List<OneDriveFolderItem> = emptyList(),
    val isLoadingFolders: Boolean = false,
    val isCreatingFolder: Boolean = false,
    val shareLinkInput: String = "",
    val newFolderNameInput: String = "",
    val errorMessage: String? = null,
) {
    val requiresWritePermission: Boolean
        get() = target == OneDrivePickerTarget.CAREGIVER_READ_WRITE

    val needsSignIn: Boolean
        get() = !isSignedIn

    val needsWriteUpgrade: Boolean
        get() = isSignedIn && requiresWritePermission && !hasWriteScope

    val canBrowse: Boolean
        get() = isConfigured && isSignedIn && (!requiresWritePermission || hasWriteScope)

    val currentFolder: OneDriveFolderItem?
        get() = breadcrumbs.lastOrNull()

    val canNavigateUp: Boolean
        get() = when (activeTab) {
            OneDriveBrowseTab.MY_FILES -> breadcrumbs.size > 1
            OneDriveBrowseTab.SHARED_LINK -> breadcrumbs.isNotEmpty()
        }

    val canSelectCurrentFolder: Boolean
        get() = !isLoadingFolders && !isCreatingFolder && when (activeTab) {
            OneDriveBrowseTab.MY_FILES -> breadcrumbs.size >= 2
            OneDriveBrowseTab.SHARED_LINK -> breadcrumbs.isNotEmpty()
        }

    val canCreateSubfolder: Boolean
        get() = requiresWritePermission && canBrowse && currentFolder != null && !isLoadingFolders && !isCreatingFolder
}

@Immutable
data class ProfileSummaryItem(
    val profileId: String,
    val profileName: String,
)

@Immutable
data class SystemSettingsState(
    val speakOnTilePress: Boolean = true,
    val tilesUseTts: Boolean = true,
    val languageCode: String = "he",
    val userGender: Gender = Gender.MALE,

    val languageDownloadStatus: DownloadStatus =
        DownloadStatus.Idle,

    val pendingLanguageRetryCode: String? = null,

    val showResetConfirmation: Boolean = false,

    val isImporting: Boolean = false,
    val isExporting: Boolean = false,
    val isSharing: Boolean = false,
    val isResetting: Boolean = false,

    val isDebugBuild: Boolean = com.kon.myaacapp.BuildConfig.DEBUG,
    val debugFamilyOverrideActive: Boolean = false,
    val hasFamilyEntitlement: Boolean = false,
    val isProfileCapEnforced: Boolean = false,

    val autoBackupEnabled: Boolean = false,
    val isAutoBackingUp: Boolean = false,
    val isAutoRestoring: Boolean = false,
    val autoBackupSnapshots: List<com.kon.myaacapp.service.backup.AutomaticBackupSnapshot> = emptyList(),
    val pendingRestoreSnapshot: com.kon.myaacapp.service.backup.AutomaticBackupSnapshot? = null,
    val autoBackupLastCheckedFormatted: String? = null,
    val autoBackupLastOutcome: com.kon.myaacapp.service.backup.AutomaticBackupOutcome? = null,
    val autoBackupLastMessage: String? = null,
    val isAutoBackupLastSuccess: Boolean? = null,

    val driveBackupRole: com.kon.myaacapp.data.repository.DriveBackupRole =
        com.kon.myaacapp.data.repository.DriveBackupRole.NONE,
    val driveConnectedAccountEmail: String? = null,
    val isDriveConnected: Boolean = false,
    val isDriveUploading: Boolean = false,
    val isDriveChecking: Boolean = false,
    val isDriveDownloading: Boolean = false,
    val driveLastUploadFormatted: String? = null,
    val driveDownloadedSnapshot: com.kon.myaacapp.service.backup.AutomaticBackupSnapshot? = null,
    val driveDownloadedSnapshotFormatted: String? = null,
    val driveStatusMessage: String? = null,
    val driveErrorMessage: String? = null,

    val sharedFolderUri: String? = null,
    val sharedFolderDisplayName: String? = null,
    val googleDriveBoardFolderName: String? = null,
    val allowGoogleDriveBoardMobileData: Boolean = false,
    val isSharedFolderConfigured: Boolean = false,
    val isSharedFolderAccessRevoked: Boolean = false,
    val isSharedFolderCopying: Boolean = false,
    val isSharedFolderChecking: Boolean = false,
    val isSharedFolderDownloading: Boolean = false,
    val sharedFolderLastCopyFormatted: String? = null,
    val sharedFolderStatusMessage: String? = null,
    val sharedFolderErrorMessage: String? = null,

    val availableProfiles: List<ProfileSummaryItem> = emptyList(),
    val activeProfileId: String? = null,
    val selectedPublishProfileId: String? = null,
    val isPublishingBoard: Boolean = false,
    val isImportingTherapistProfile: Boolean = false,
    val isConfiguringChildFolder: Boolean = false,
    val publishedRevisionsByProfile: Map<String, Long> = emptyMap(),
    val publishedBoardsByProfile: Map<String, PublishedBoardSummary> = emptyMap(),
    val boardSharingStatusMessage: String? = null,
    val boardSharingErrorMessage: String? = null,

    val childSharedFolderUri: String? = null,
    val childSharedFolderDisplayName: String? = null,
    val isChildSharedFolderAccessRevoked: Boolean = false,
    val isChildSharedFolderSignInRequired: Boolean = false,
    val childSharedFolderErrorMessage: String? = null,
    val childAssignedProfileId: String? = null,
    val childAssignedProfileName: String? = null,
    val availablePublishedBoardsInChildFolder: List<PublishedBoardSummary> = emptyList(),

    val oneDrivePicker: OneDrivePickerUiState = OneDrivePickerUiState(),

    val caregiverAccountEmail: String? = null,
    val caregiverSeatRole: CaregiverSeatRole = CaregiverSeatRole.NONE,
    val usedCaregiverSeats: Int = 0,
    val maxCaregiverSeats: Int = FamilySeatStatus.MAX_CAREGIVER_SEATS,
    val invitedCaregiverEmail: String? = null,
    val invitedCaregiverStatus: CaregiverInviteStatus? = null,
    val isSeatBackendConfigured: Boolean = false,
    val isCaregiverIdentityConfigured: Boolean = false,
    val isCaregiverSeatBusy: Boolean = false,
    val caregiverSeatStatusMessage: String? = null,
    val caregiverSeatErrorMessage: String? = null,

    val statusMessage: String? = null,
    val errorMessage: String? = null,
) {
    val canUseSharedFolder: Boolean
        get() = hasFamilyEntitlement

    val canPublishToBoardFolder: Boolean
        get() {
            if (!canUseSharedFolder) return false
            val receivingFolder = childSharedFolderUri
            if (allowGoogleDriveBoardMobileData) {
                return googleDriveBoardFolderName != null && (receivingFolder == null ||
                    (receivingFolder.startsWith("content://com.google.android.apps.docs.storage/") &&
                        googleDriveBoardFolderName == childSharedFolderDisplayName))
            }
            val publishingFolder = sharedFolderUri ?: return false
            if (!isSharedFolderConfigured || isSharedFolderAccessRevoked) return false
            if (receivingFolder == null || receivingFolder == publishingFolder) return true
            val readRef = OneDriveFolderRef.fromUriString(receivingFolder) ?: return false
            val writeRef = OneDriveFolderRef.fromUriString(publishingFolder) ?: return false
            return readRef.driveId == writeRef.driveId && readRef.itemId == writeRef.itemId
        }

    val isLanguageOperationRunning: Boolean
        get() =
            languageDownloadStatus is
                    DownloadStatus.Downloading ||
                    languageDownloadStatus is
                            DownloadStatus.Installing

    val isBackupOperationRunning: Boolean
        get() =
            isImporting ||
                    isExporting ||
                    isSharing

    val isBusy: Boolean
        get() =
            isLanguageOperationRunning ||
                    isBackupOperationRunning ||
                    isResetting ||
                    isAutoBackingUp ||
                    isAutoRestoring ||
                    isDriveUploading ||
                    isDriveChecking ||
                    isDriveDownloading ||
                    isSharedFolderCopying ||
                    isSharedFolderChecking ||
                    isSharedFolderDownloading ||
                    isPublishingBoard ||
                    isImportingTherapistProfile ||
                    isConfiguringChildFolder ||
                    isCaregiverSeatBusy

    val canChangeLanguage: Boolean
        get() = !isLanguageOperationRunning

    val canRunBackupOperation: Boolean
        get() =
            !isBackupOperationRunning &&
                    !isResetting &&
                    !isAutoBackingUp &&
                    !isAutoRestoring
}
