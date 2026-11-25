package com.kon.myaacapp.ui.admin.system

import androidx.compose.runtime.Immutable
import com.kon.myaacapp.core.locale.DownloadStatus
import com.kon.myaacapp.domain.service.Gender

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
    val isSharedFolderConfigured: Boolean = false,
    val isSharedFolderAccessRevoked: Boolean = false,
    val isSharedFolderCopying: Boolean = false,
    val isSharedFolderChecking: Boolean = false,
    val isSharedFolderDownloading: Boolean = false,
    val sharedFolderLastCopyFormatted: String? = null,
    val sharedFolderStatusMessage: String? = null,
    val sharedFolderErrorMessage: String? = null,

    val statusMessage: String? = null,
    val errorMessage: String? = null,
) {
    val canUseSharedFolder: Boolean
        get() = hasFamilyEntitlement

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
                    isSharedFolderDownloading

    val canChangeLanguage: Boolean
        get() = !isLanguageOperationRunning

    val canRunBackupOperation: Boolean
        get() =
            !isBackupOperationRunning &&
                    !isResetting &&
                    !isAutoBackingUp &&
                    !isAutoRestoring
}
