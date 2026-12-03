package com.kon.myaacapp.app

import com.kon.myaacapp.domain.service.AppStartupCoordinator
import com.kon.myaacapp.service.backup.AutomaticBackupManager
import com.kon.myaacapp.service.backup.BackupService
import com.kon.myaacapp.service.backup.BoardSharingManager
import com.kon.myaacapp.service.backup.GoogleDriveBoardStorageClient
import com.kon.myaacapp.service.backup.CompositeSharedFolderStorageClient
import com.kon.myaacapp.service.backup.GoogleDriveBackupManager
import com.kon.myaacapp.service.backup.GoogleDriveClient
import com.kon.myaacapp.service.backup.GoogleDriveClientImpl
import com.kon.myaacapp.service.backup.SafSharedFolderStorageClient
import com.kon.myaacapp.service.backup.ScopedProfilePackageService
import com.kon.myaacapp.service.backup.SharedFolderBackupManager
import com.kon.myaacapp.service.backup.SharedFolderStorageClient
import com.kon.myaacapp.service.backup.onedrive.AndroidKeystoreOneDriveSessionStore
import com.kon.myaacapp.service.backup.onedrive.HttpOneDriveGraphApi
import com.kon.myaacapp.service.backup.onedrive.OneDriveAppConfig
import com.kon.myaacapp.service.backup.onedrive.OneDriveAuthManager
import com.kon.myaacapp.service.backup.onedrive.OneDriveGraphApi
import com.kon.myaacapp.service.backup.onedrive.OneDriveGraphSharedFolderStorageClient
import com.kon.myaacapp.service.backup.onedrive.OneDriveSessionStore
import com.kon.myaacapp.service.seat.CaregiverSeatManager
import android.app.Activity
import android.app.Application
import com.kon.myaacapp.BuildConfig
import com.kon.myaacapp.data.billing.AndroidPlayBillingGateway
import com.kon.myaacapp.data.billing.GoogleSignInCaregiverIdentityProvider
import com.kon.myaacapp.data.billing.HttpFamilySeatBackendClient
import com.kon.myaacapp.data.billing.PlayBillingFamilyEntitlementProvider
import com.kon.myaacapp.data.billing.SharedPrefsFamilyEntitlementCache
import com.kon.myaacapp.data.local.AACDatabase
import com.kon.myaacapp.data.repository.AACRepository
import com.kon.myaacapp.data.repository.ProfileRepository
import com.kon.myaacapp.data.repository.SettingsRepository
import com.kon.myaacapp.domain.entitlement.CaregiverIdentityProvider
import com.kon.myaacapp.domain.entitlement.FamilyEntitlementProvider
import com.kon.myaacapp.domain.entitlement.FamilySeatBackendClient
import com.kon.myaacapp.domain.role.AppActorRole
import com.kon.myaacapp.domain.role.RoleSessionManager
import java.lang.ref.WeakReference
import com.kon.myaacapp.domain.repository.TileRepository
import com.kon.myaacapp.domain.usecase.analytics.ObserveUsageEventsUseCase
import com.kon.myaacapp.domain.usecase.tile.AddTileUseCase
import com.kon.myaacapp.domain.usecase.tile.AttachTileToCategoryUseCase
import com.kon.myaacapp.domain.usecase.tile.DeleteTileUseCase
import com.kon.myaacapp.domain.usecase.tile.IncrementTileClickUseCase
import com.kon.myaacapp.domain.usecase.tile.ObserveAllTilesUseCase
import com.kon.myaacapp.domain.usecase.tile.ObserveTilesUseCase
import com.kon.myaacapp.domain.usecase.tile.RemoveTileFromCategoryUseCase
import com.kon.myaacapp.domain.usecase.tile.SwapTilePositionsUseCase
import com.kon.myaacapp.domain.usecase.tile.UpdateTileAudioUseCase
import com.kon.myaacapp.domain.usecase.tile.UpdateTileUseCase
import com.kon.myaacapp.ui.admin.grid.AdminGridViewModelFactory
import com.kon.myaacapp.ui.admin.layout.LayoutSettingsViewModelFactory
import com.kon.myaacapp.ui.admin.list.AdminListViewModelFactory
import com.kon.myaacapp.ui.admin.statistics.AdminStatisticsViewModelFactory
import com.kon.myaacapp.ui.admin.system.SystemSettingsViewModelFactory
import com.kon.myaacapp.ui.communication.CommunicationViewModelFactory
import com.kon.myaacapp.ui.editor.TileEditorViewModelFactory
import com.kon.myaacapp.ui.profile.ProfileManagerViewModelFactory
import kotlinx.coroutines.CoroutineScope
import com.kon.myaacapp.ui.communication.CommunicationSessionController
import com.kon.myaacapp.service.audio.AudioPreviewManager
import com.kon.myaacapp.service.audio.AudioRecordingService
import com.kon.myaacapp.ui.admin.AdminDashboardViewModelFactory

class AppContainer(
    application: Application,
    applicationScope: CoroutineScope,
) {
    @Volatile
    private var currentActivityRef: WeakReference<Activity?> = WeakReference(null)

    fun updateCurrentActivity(activity: Activity) {
        currentActivityRef = WeakReference(activity)
    }

    fun clearCurrentActivityIfMatching(activity: Activity) {
        if (currentActivityRef.get() === activity) {
            currentActivityRef = WeakReference(null)
        }
    }

    private val database: AACDatabase =
        AACDatabase.getDatabase(application)

    val settingsRepository: SettingsRepository =
        SettingsRepository(application)

    val roleSessionManager: RoleSessionManager =
        RoleSessionManager(initialRole = AppActorRole.CHILD)

    val caregiverIdentityProvider: CaregiverIdentityProvider =
        GoogleSignInCaregiverIdentityProvider(
            context = application,
            backendWebClientId = BuildConfig.BACKEND_WEB_CLIENT_ID,
        )

    val familySeatBackendClient: FamilySeatBackendClient =
        HttpFamilySeatBackendClient(
            baseUrl = BuildConfig.FAMILY_SEAT_BACKEND_URL,
        )

    val familyEntitlementProvider: FamilyEntitlementProvider =
        PlayBillingFamilyEntitlementProvider(
            appPackageName = application.packageName,
            productId = BuildConfig.FAMILY_SUBSCRIPTION_PRODUCT_ID,
            preferredBasePlanId = BuildConfig.FAMILY_SUBSCRIPTION_BASE_PLAN_ID,
            isProfileCapEnforced = BuildConfig.ENFORCE_PROFILE_CAP,
            gateway = AndroidPlayBillingGateway(
                context = application,
                currentActivityProvider = { currentActivityRef.get() },
            ),
            cache = SharedPrefsFamilyEntitlementCache(application),
            scope = applicationScope,
            settingsRepository = settingsRepository,
            identityProvider = caregiverIdentityProvider,
            seatBackendClient = familySeatBackendClient,
        )

    val profileRepository: ProfileRepository =
        ProfileRepository(
            context = application,
            settingsRepository = settingsRepository,
            scope = applicationScope,
            familyEntitlementProvider = familyEntitlementProvider,
        )

    val aacRepository: AACRepository =
        AACRepository(
            aacTileDao = database.aacTileDao(),
            context = application,
            profileRepository = profileRepository,
            settingsRepository = settingsRepository,
        )

    val backupService: BackupService =
        BackupService(
            context = application,
            repository = aacRepository,
            database = database,
            settingsRepository = settingsRepository,
        )

    val automaticBackupManager: AutomaticBackupManager =
        AutomaticBackupManager(
            context = application,
            backupService = backupService,
            profileRepository = profileRepository,
            aacRepository = aacRepository,
            settingsRepository = settingsRepository,
            scope = applicationScope,
            familyEntitlementProvider = familyEntitlementProvider,
            startupReadyInitially = false,
        )

    val googleDriveClient: GoogleDriveClient by lazy {
        GoogleDriveClientImpl(application)
    }

    val googleDriveBackupManager: GoogleDriveBackupManager by lazy {
        GoogleDriveBackupManager(
            context = application,
            googleDriveClient = googleDriveClient,
            automaticBackupManager = automaticBackupManager,
            settingsRepository = settingsRepository,
            scope = applicationScope,
        )
    }

    val oneDriveSessionStore: OneDriveSessionStore =
        AndroidKeystoreOneDriveSessionStore(application)

    val oneDriveAuthManager: OneDriveAuthManager =
        OneDriveAuthManager(
            appConfig = OneDriveAppConfig.fromContext(application),
            sessionStore = oneDriveSessionStore,
        )

    val oneDriveGraphApi: OneDriveGraphApi =
        HttpOneDriveGraphApi()

    val oneDriveSharedFolderStorageClient: OneDriveGraphSharedFolderStorageClient =
        OneDriveGraphSharedFolderStorageClient(
            authManager = oneDriveAuthManager,
            sessionStore = oneDriveSessionStore,
            graphApi = oneDriveGraphApi,
        )

    val googleDriveBoardStorageClient by lazy { GoogleDriveBoardStorageClient(application) }

    val sharedFolderStorageClient: SharedFolderStorageClient =
        CompositeSharedFolderStorageClient(
            safClient = SafSharedFolderStorageClient(application),
            oneDriveClient = oneDriveSharedFolderStorageClient,
            googleDriveBoardClient = googleDriveBoardStorageClient,
        )

    val sharedFolderBackupManager: SharedFolderBackupManager =
        SharedFolderBackupManager(
            context = application,
            storageClient = sharedFolderStorageClient,
            automaticBackupManager = automaticBackupManager,
            settingsRepository = settingsRepository,
            scope = applicationScope,
            familyEntitlementProvider = familyEntitlementProvider,
            roleSessionManager = roleSessionManager,
        )

    val caregiverSeatManager: CaregiverSeatManager =
        CaregiverSeatManager(
            context = application,
            identityProvider = caregiverIdentityProvider,
            backendClient = familySeatBackendClient,
            familyEntitlementProvider = familyEntitlementProvider,
            settingsRepository = settingsRepository,
            roleSessionManager = roleSessionManager,
            scope = applicationScope,
        )

    val scopedProfilePackageService: ScopedProfilePackageService =
        ScopedProfilePackageService(
            context = application,
            profileRepository = profileRepository,
            aacRepository = aacRepository,
            database = database,
        )

    val boardSharingManager: BoardSharingManager =
        BoardSharingManager(
            context = application,
            storageClient = sharedFolderStorageClient,
            scopedProfilePackageService = scopedProfilePackageService,
            profileRepository = profileRepository,
            settingsRepository = settingsRepository,
            familyEntitlementProvider = familyEntitlementProvider,
            roleSessionManager = roleSessionManager,
            caregiverSeatManager = caregiverSeatManager,
            scope = applicationScope,
        )

    init {
        val contentChangedHook: suspend () -> Unit = {
            automaticBackupManager.onContentChanged()
        }
        profileRepository.setBoardContentChangedListener(contentChangedHook)
        aacRepository.setBoardContentChangedListener(contentChangedHook)
        settingsRepository.setBoardContentChangedListener(contentChangedHook)
        scopedProfilePackageService.setBoardContentChangedListener(contentChangedHook)
    }

    val startupCoordinator:
            AppStartupCoordinator =
        AppStartupCoordinator(
            context = application,
            backupService = backupService,
            repository = aacRepository,
            profileRepository = profileRepository,
            settingsRepository = settingsRepository,
        )

    val tileRepository: TileRepository =
        aacRepository

    val audioRecordingService:
            AudioRecordingService =
        AudioRecordingService(application)

    val audioPreviewManager:
            AudioPreviewManager =
        AudioPreviewManager(
            application = application,
            settingsRepository = settingsRepository,
            scope = applicationScope,
            audioService = audioRecordingService,
            profileRepository = profileRepository,
        )

    val observeTilesUseCase: ObserveTilesUseCase =
        ObserveTilesUseCase(
            tileRepository = tileRepository,
        )

    val observeAllTilesUseCase: ObserveAllTilesUseCase =
        ObserveAllTilesUseCase(
            tileRepository = tileRepository,
        )

    val swapTilePositionsUseCase: SwapTilePositionsUseCase =
        SwapTilePositionsUseCase(
            tileRepository = tileRepository,
        )

    val attachTileToCategoryUseCase: AttachTileToCategoryUseCase =
        AttachTileToCategoryUseCase(
            tileRepository = tileRepository,
        )

    val removeTileFromCategoryUseCase:
            RemoveTileFromCategoryUseCase =
        RemoveTileFromCategoryUseCase(
            tileRepository = tileRepository,
        )

    val incrementTileClickUseCase: IncrementTileClickUseCase =
        IncrementTileClickUseCase(
            tileRepository = tileRepository,
        )

    val addTileUseCase: AddTileUseCase =
        AddTileUseCase(
            tileRepository = tileRepository,
        )

    val updateTileUseCase: UpdateTileUseCase =
        UpdateTileUseCase(
            tileRepository = tileRepository,
        )

    val updateTileAudioUseCase: UpdateTileAudioUseCase =
        UpdateTileAudioUseCase(
            tileRepository = tileRepository,
        )

    val deleteTileUseCase: DeleteTileUseCase =
        DeleteTileUseCase(
            tileRepository = tileRepository,
        )

    val communicationSessionController =
        CommunicationSessionController()

    val adminDashboardViewModelFactory:
            AdminDashboardViewModelFactory =
        AdminDashboardViewModelFactory(
            settingsRepository =
                settingsRepository,
            profileRepository =
                profileRepository,
            observeAllTilesUseCase =
                observeAllTilesUseCase,
            attachTileToCategoryUseCase =
                attachTileToCategoryUseCase,
            removeTileFromCategoryUseCase =
                removeTileFromCategoryUseCase,
            deleteTileUseCase =
                deleteTileUseCase,
            audioRecordingService =
                audioRecordingService,
        )

    val tileEditorViewModelFactory: TileEditorViewModelFactory =
        TileEditorViewModelFactory(
            addTileUseCase = addTileUseCase,
            updateTileUseCase = updateTileUseCase,
            observeTilesUseCase = observeTilesUseCase,
        )

    val adminGridViewModelFactory: AdminGridViewModelFactory =
        AdminGridViewModelFactory(
            observeTilesUseCase = observeTilesUseCase,
            swapTilePositionsUseCase =
                swapTilePositionsUseCase,
        )

    val layoutSettingsViewModelFactory:
            LayoutSettingsViewModelFactory =
        LayoutSettingsViewModelFactory(
            settingsRepository = settingsRepository,
        )

    val adminListViewModelFactory:
            AdminListViewModelFactory =
        AdminListViewModelFactory(
            observeAllTilesUseCase =
                observeAllTilesUseCase,
            updateTileAudioUseCase =
                updateTileAudioUseCase,
        )

    val observeUsageEventsUseCase:
            ObserveUsageEventsUseCase =
        ObserveUsageEventsUseCase(
            tileRepository = tileRepository,
        )

    val adminStatisticsViewModelFactory =
        AdminStatisticsViewModelFactory(
            observeAllTilesUseCase =
                observeAllTilesUseCase,
            observeUsageEventsUseCase =
                observeUsageEventsUseCase,
        )

    val profileManagerViewModelFactory:
            ProfileManagerViewModelFactory =
        ProfileManagerViewModelFactory(
            profileRepository = profileRepository,
            aacRepository = aacRepository,
            familyEntitlementProvider = familyEntitlementProvider,
        )

    val systemSettingsViewModelFactory:
            SystemSettingsViewModelFactory =
        SystemSettingsViewModelFactory(
            application = application,
            settingsRepository = settingsRepository,
            aacRepository = aacRepository,
            profileRepository = profileRepository,
            backupService = backupService,
            automaticBackupManager = automaticBackupManager,
            familyEntitlementProvider = familyEntitlementProvider,
            googleDriveBackupManager = null,
            sharedFolderBackupManager = sharedFolderBackupManager,
            boardSharingManager = boardSharingManager,
            caregiverSeatManager = caregiverSeatManager,
            roleSessionManager = roleSessionManager,
            oneDriveAuthManager = oneDriveAuthManager,
            oneDriveGraphApi = oneDriveGraphApi,
        )

    val communicationViewModelFactory:
            CommunicationViewModelFactory =
        CommunicationViewModelFactory(
            application = application,
            settingsRepository = settingsRepository,
            observeTilesUseCase =
                observeTilesUseCase,
            incrementTileClickUseCase =
                incrementTileClickUseCase,
            communicationSessionController =
                communicationSessionController,
            profileRepository = profileRepository,
            boardSharingManager = boardSharingManager,
            roleSessionManager = roleSessionManager,
        )
}
