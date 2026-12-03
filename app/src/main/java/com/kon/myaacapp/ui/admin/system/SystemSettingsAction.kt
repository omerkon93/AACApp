package com.kon.myaacapp.ui.admin.system

import android.net.Uri
import com.kon.myaacapp.domain.service.Gender
import com.kon.myaacapp.service.backup.onedrive.OneDriveBrowseTab
import com.kon.myaacapp.service.backup.onedrive.OneDriveFolderItem
import com.kon.myaacapp.service.backup.onedrive.OneDrivePickerTarget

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

    data class SetGoogleDriveBoardMobileData(val enabled: Boolean) : SystemSettingsAction

    data object ChooseGoogleDriveBoardFolder : SystemSettingsAction

    data class GoogleDriveBoardFolderResult(val data: android.content.Intent) : SystemSettingsAction

    data class ShareFolderInDrive(val recipient: String) : SystemSettingsAction

    data class SharedFolderSelected(
        val treeUri: Uri,
    ) : SystemSettingsAction

    data object ClearSharedFolderClicked :
        SystemSettingsAction

    // Caregiver Board Sharing & Child Setup (Milestone 1)
    data object ImportTherapistProfileClicked : SystemSettingsAction

    data class TherapistProfileFileSelected(
        val uri: Uri,
    ) : SystemSettingsAction

    data class SelectProfileToPublish(
        val profileId: String,
    ) : SystemSettingsAction

    data class ExportSelectedProfileClicked(val profileId: String, val share: Boolean) : SystemSettingsAction

    data class ExportSelectedProfileDestinationPicked(
        val uri: Uri,
        val profileId: String,
    ) : SystemSettingsAction

    data object PublishSelectedBoardClicked : SystemSettingsAction

    data object ConnectChildSharedFolderClicked : SystemSettingsAction

    data class ChildSharedFolderSelected(
        val treeUri: Uri,
    ) : SystemSettingsAction

    data object RefreshChildFolderBoardsClicked : SystemSettingsAction

    data class AssignChildProfileSelected(
        val profileId: String,
        val profileName: String,
    ) : SystemSettingsAction

    data object ClearChildSetupClicked : SystemSettingsAction

    // Two Caregiver Seats (Milestone 2)
    data object SignInCaregiverAccountClicked : SystemSettingsAction

    data class CaregiverAccountSignInResultReceived(
        val intent: android.content.Intent?,
    ) : SystemSettingsAction

    data object SignOutCaregiverAccountClicked : SystemSettingsAction

    data object RestoreAndLinkCaregiverPurchaseClicked : SystemSettingsAction

    data object RefreshCaregiverSeatsClicked : SystemSettingsAction

    data class InviteSecondCaregiverClicked(
        val email: String,
    ) : SystemSettingsAction

    data class ReplaceSecondCaregiverClicked(
        val email: String,
    ) : SystemSettingsAction

    data object RemoveSecondCaregiverClicked : SystemSettingsAction

    // Microsoft OneDrive Folder Picker
    data class OpenOneDrivePickerClicked(
        val target: OneDrivePickerTarget,
    ) : SystemSettingsAction

    data object DismissOneDrivePicker : SystemSettingsAction

    data object StartOneDriveSignInClicked : SystemSettingsAction

    data object SignOutOneDriveClicked : SystemSettingsAction

    data class SelectOneDrivePickerTab(
        val tab: OneDriveBrowseTab,
    ) : SystemSettingsAction

    data class OpenOneDriveSubfolder(
        val folder: OneDriveFolderItem,
    ) : SystemSettingsAction

    data object NavigateUpOneDrivePicker : SystemSettingsAction

    data object RefreshOneDrivePicker : SystemSettingsAction

    data class UpdateOneDriveNewFolderName(
        val name: String,
    ) : SystemSettingsAction

    data object CreateOneDriveSubfolderClicked : SystemSettingsAction

    data class UpdateOneDriveShareLink(
        val link: String,
    ) : SystemSettingsAction

    data object ResolveOneDriveShareLinkClicked : SystemSettingsAction

    data object ConfirmCurrentOneDriveFolderClicked : SystemSettingsAction
}
