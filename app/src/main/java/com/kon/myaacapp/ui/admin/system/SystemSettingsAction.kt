package com.kon.myaacapp.ui.admin.system

import android.net.Uri
import com.kon.myaacapp.domain.service.Gender

sealed interface SystemSettingsAction {

    data object OpenProfilesClicked :
        SystemSettingsAction

    data class SpeakOnTilePressChanged(
        val value: Boolean,
    ) : SystemSettingsAction

    data class TilesUseTtsChanged(
        val value: Boolean,
    ) : SystemSettingsAction

    data class GenderChanged(
        val value: Gender,
    ) : SystemSettingsAction

    data class LanguageChanged(
        val languageCode: String,
    ) : SystemSettingsAction

    data object RetryLanguageChange :
        SystemSettingsAction

    data object SaveBackupClicked :
        SystemSettingsAction

    data class SaveBackupDestinationSelected(
        val uri: Uri,
    ) : SystemSettingsAction

    data object ShareBackupClicked :
        SystemSettingsAction

    data object ImportBackupClicked :
        SystemSettingsAction

    data class ImportBackupFileSelected(
        val uri: Uri,
    ) : SystemSettingsAction

    data object ShowResetConfirmation :
        SystemSettingsAction

    data object HideResetConfirmation :
        SystemSettingsAction

    data object ConfirmReset :
        SystemSettingsAction

    data object StatusMessageConsumed :
        SystemSettingsAction

    data object ErrorConsumed :
        SystemSettingsAction

    data class ToggleAutoBackups(
        val enabled: Boolean,
    ) : SystemSettingsAction

    data object RunAutoBackupNow :
        SystemSettingsAction

    data object SimulateFailedAutoBackup :
        SystemSettingsAction

    data object TriggerWorkManagerBackup :
        SystemSettingsAction

    data class PromptRestoreSnapshot(
        val snapshot: com.kon.myaacapp.service.backup.AutomaticBackupSnapshot,
    ) : SystemSettingsAction

    data object DismissRestoreSnapshot :
        SystemSettingsAction

    data object ConfirmRestoreSnapshot :
        SystemSettingsAction

    data class ToggleDebugFamilyOverride(
        val enabled: Boolean,
    ) : SystemSettingsAction

    data object ConnectGoogleDriveClicked :
        SystemSettingsAction

    data class GoogleSignInResultReceived(
        val intent: android.content.Intent?,
    ) : SystemSettingsAction

    data object DisconnectGoogleDriveClicked :
        SystemSettingsAction

    data class SelectDriveBackupRole(
        val role: com.kon.myaacapp.data.repository.DriveBackupRole,
    ) : SystemSettingsAction

    data object CheckCloudBackupsNow :
        SystemSettingsAction

    data object QueueLatestSnapshotForUpload :
        SystemSettingsAction

    data object RestoreDownloadedCloudSnapshot :
        SystemSettingsAction

    data object ChooseSharedFolderClicked : SystemSettingsAction

    data class ShareFolderInDrive(val recipient: String) : SystemSettingsAction

    data class SharedFolderSelected(
        val treeUri: Uri,
    ) : SystemSettingsAction

    data object ClearSharedFolderClicked :
        SystemSettingsAction

    data object RestoreFromSharedFolder :
        SystemSettingsAction

    data object BackUpToSharedFolder :
        SystemSettingsAction
}
