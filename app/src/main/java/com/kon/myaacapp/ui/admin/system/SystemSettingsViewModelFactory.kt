package com.kon.myaacapp.ui.admin.system

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.kon.myaacapp.data.repository.AACRepository
import com.kon.myaacapp.data.repository.ProfileRepository
import com.kon.myaacapp.data.repository.SettingsRepository
import com.kon.myaacapp.domain.entitlement.FamilyEntitlementProvider
import com.kon.myaacapp.domain.role.RoleSessionManager
import com.kon.myaacapp.service.backup.AutomaticBackupManager
import com.kon.myaacapp.service.backup.BackupService
import com.kon.myaacapp.service.backup.BoardSharingManager
import com.kon.myaacapp.service.backup.GoogleDriveBackupManager
import com.kon.myaacapp.service.backup.SharedFolderBackupManager
import com.kon.myaacapp.service.backup.onedrive.OneDriveAuthManager
import com.kon.myaacapp.service.backup.onedrive.OneDriveGraphApi
import com.kon.myaacapp.service.seat.CaregiverSeatManager

class SystemSettingsViewModelFactory(
    private val application: Application,
    private val settingsRepository: SettingsRepository,
    private val aacRepository: AACRepository,
    private val profileRepository: ProfileRepository,
    private val backupService: BackupService,
    private val automaticBackupManager: AutomaticBackupManager? = null,
    private val familyEntitlementProvider: FamilyEntitlementProvider? = null,
    private val googleDriveBackupManager: GoogleDriveBackupManager? = null,
    private val sharedFolderBackupManager: SharedFolderBackupManager? = null,
    private val boardSharingManager: BoardSharingManager? = null,
    private val caregiverSeatManager: CaregiverSeatManager? = null,
    private val roleSessionManager: RoleSessionManager? = null,
    private val oneDriveAuthManager: OneDriveAuthManager? = null,
    private val oneDriveGraphApi: OneDriveGraphApi? = null,
) : ViewModelProvider.Factory {

    override fun <T : ViewModel> create(
        modelClass: Class<T>,
    ): T {
        if (
            modelClass.isAssignableFrom(
                SystemSettingsViewModel::class.java
            )
        ) {
            @Suppress("UNCHECKED_CAST")
            return SystemSettingsViewModel(
                application = application,
                settingsRepository =
                    settingsRepository,
                aacRepository = aacRepository,
                profileRepository =
                    profileRepository,
                backupService = backupService,
                automaticBackupManager = automaticBackupManager,
                familyEntitlementProvider = familyEntitlementProvider,
                googleDriveBackupManager = googleDriveBackupManager,
                sharedFolderBackupManager = sharedFolderBackupManager,
                boardSharingManager = boardSharingManager,
                caregiverSeatManager = caregiverSeatManager,
                roleSessionManager = roleSessionManager,
                oneDriveAuthManager = oneDriveAuthManager,
                oneDriveGraphApi = oneDriveGraphApi,
            ) as T
        }

        throw IllegalArgumentException(
            "Unknown ViewModel class: ${modelClass.name}"
        )
    }
}
