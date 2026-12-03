package com.kon.myaacapp.ui.admin.system

import android.net.Uri
import androidx.annotation.StringRes
import com.kon.myaacapp.R

sealed interface SystemSettingsEffect {

    data object OpenProfiles :
        SystemSettingsEffect

    data class OpenBackupDestinationPicker(
        val suggestedFileName: String,
    ) : SystemSettingsEffect

    data object OpenBackupImportPicker :
        SystemSettingsEffect

    data class ShareBackup(
        val uri: Uri,
        @StringRes val titleRes: Int = R.string.share_backup,
    ) : SystemSettingsEffect

    data object RecreateActivity :
        SystemSettingsEffect

    data class ShowMessage(
        val message: String,
    ) : SystemSettingsEffect

    data class ShowStatusToast(
        val message: String,
    ) : SystemSettingsEffect

    data class ShowError(
        val message: String,
    ) : SystemSettingsEffect

    data class LaunchGoogleSignIn(
        val intent: android.content.Intent,
    ) : SystemSettingsEffect

    data object LaunchSharedFolderPicker : SystemSettingsEffect

    data class LaunchGoogleDriveBoardFolderPicker(val intent: android.app.PendingIntent) : SystemSettingsEffect

    data class OpenDriveFolderSharing(
        val folder: Uri,
        val folderName: String?,
        val recipient: String,
    ) : SystemSettingsEffect

    data object OpenTherapistProfileImportPicker : SystemSettingsEffect

    data class OpenSingleProfileExportPicker(
        val suggestedFileName: String,
        val profileId: String,
    ) : SystemSettingsEffect

    data class LaunchChildReadOnlyFolderPicker(
        val intent: android.content.Intent,
    ) : SystemSettingsEffect

    data class LaunchCaregiverAccountSignIn(
        val intent: android.content.Intent,
    ) : SystemSettingsEffect

    data class LaunchExternalBrowserUrl(
        val url: String,
    ) : SystemSettingsEffect
}
