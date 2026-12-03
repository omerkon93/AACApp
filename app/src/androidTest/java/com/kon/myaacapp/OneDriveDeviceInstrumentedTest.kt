package com.kon.myaacapp

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kon.myaacapp.core.locale.LocaleHelper
import com.kon.myaacapp.data.local.AACDatabase
import com.kon.myaacapp.data.repository.AACRepository
import com.kon.myaacapp.data.repository.ProfileRepository
import com.kon.myaacapp.data.repository.SettingsRepository
import com.kon.myaacapp.domain.entitlement.ConfigurableFamilyEntitlementProvider
import com.kon.myaacapp.domain.entitlement.FamilyEntitlementState
import com.kon.myaacapp.domain.entitlement.ProfilePlanTier
import com.kon.myaacapp.domain.model.TileDefinition
import com.kon.myaacapp.domain.model.TileLayoutState
import com.kon.myaacapp.domain.model.TileType
import com.kon.myaacapp.domain.model.UserProfile
import com.kon.myaacapp.domain.role.AppActorRole
import com.kon.myaacapp.domain.role.RoleSessionManager
import com.kon.myaacapp.service.backup.AutomaticBackupManager
import com.kon.myaacapp.service.backup.BackupService
import com.kon.myaacapp.service.backup.BoardSharingManager
import com.kon.myaacapp.service.backup.ChildBoardUpdateOutcome
import com.kon.myaacapp.service.backup.CompositeSharedFolderStorageClient
import com.kon.myaacapp.service.backup.SafSharedFolderStorageClient
import com.kon.myaacapp.service.backup.ScopedProfilePackageService
import com.kon.myaacapp.service.backup.SharedFolderBackupManager
import com.kon.myaacapp.service.backup.onedrive.AndroidKeystoreOneDriveSessionStore
import com.kon.myaacapp.service.backup.onedrive.OneDriveAppConfig
import com.kon.myaacapp.service.backup.onedrive.OneDriveAuthManager
import com.kon.myaacapp.service.backup.onedrive.OneDriveFileMetadata
import com.kon.myaacapp.service.backup.onedrive.OneDriveFolderItem
import com.kon.myaacapp.service.backup.onedrive.OneDriveFolderRef
import com.kon.myaacapp.service.backup.onedrive.OneDriveGraphApi
import com.kon.myaacapp.service.backup.onedrive.OneDriveGraphHttpException
import com.kon.myaacapp.service.backup.onedrive.OneDriveGraphSharedFolderStorageClient
import com.kon.myaacapp.service.backup.onedrive.OneDrivePersistedFolder
import com.kon.myaacapp.service.backup.onedrive.OneDriveSessionStore
import com.kon.myaacapp.service.backup.onedrive.PendingPkceAuthRequest
import com.kon.myaacapp.service.backup.onedrive.StoredOneDriveSession
import com.kon.myaacapp.ui.admin.system.AdminSystemSettings
import com.kon.myaacapp.ui.admin.system.SystemSettingsEffect
import com.kon.myaacapp.ui.admin.system.SystemSettingsViewModel
import com.kon.myaacapp.ui.theme.MyAACAppTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

@RunWith(AndroidJUnit4::class)
class OneDriveDeviceInstrumentedTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val application: Application = ApplicationProvider.getApplicationContext()
    private lateinit var testRootDir: File
    private val activeScopes = mutableListOf<CoroutineScope>()
    private val openDatabases = mutableListOf<AACDatabase>()
    private val createdKeyAliases = mutableListOf<String>()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    @Before
    fun setUp() {
        testRootDir = File(application.cacheDir, "onedrive_device_test_${UUID.randomUUID()}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        activeScopes.forEach { it.cancel() }
        activeScopes.clear()
        openDatabases.forEach { runCatching { it.close() } }
        openDatabases.clear()
        runCatching {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            createdKeyAliases.forEach { alias ->
                if (ks.containsAlias(alias)) ks.deleteEntry(alias)
            }
        }
        createdKeyAliases.clear()
        testRootDir.deleteRecursively()
    }

    @Test
    fun androidKeystoreSessionStore_encryptsAndPersistsTokensAndFoldersAcrossReopenOnDevice() {
        val noBackupDir = File(testRootDir, "nobackup_ks").apply { mkdirs() }
        val isolatedCtx = object : ContextWrapper(application) {
            override fun getNoBackupFilesDir(): File = noBackupDir
        }
        val alias = "myaac_test_key_${UUID.randomUUID().toString().take(8)}"
        createdKeyAliases += alias

        val storeFirstRun = AndroidKeystoreOneDriveSessionStore(isolatedCtx, keyAlias = alias)
        val secretAccess = "SUPER_SECRET_ACCESS_TOKEN_12345"
        val secretRefresh = "SUPER_SECRET_REFRESH_TOKEN_67890"
        storeFirstRun.writeSession(
            StoredOneDriveSession(
                accessToken = secretAccess,
                refreshToken = secretRefresh,
                expiresAtEpochMs = 1_900_000_000_000L,
                grantedScopes = OneDriveAuthManager.parseScopes(OneDriveAuthManager.CAREGIVER_SCOPES),
                accountEmail = "m55_tester@outlook.com",
                accountDisplayName = "M55 Tester",
            ),
        )
        storeFirstRun.writePendingAuthRequest(
            PendingPkceAuthRequest(
                state = "pkce_state_xyz",
                codeVerifier = "pkce_verifier_secret",
                redirectUri = "msauth://com.kon.myaacapp/JK4ywKVFItWDiBY5gtuN3MsdLaw%3D",
                requestedScopes = OneDriveAuthManager.CAREGIVER_SCOPES,
                writeRequested = true,
                createdAtEpochMs = 1_700_000_000_000L,
            ),
        )

        val folderUri = OneDriveFolderRef(
            driveId = "M55_DRIVE_ID",
            itemId = "M55_FOLDER_ID",
            displayName = "M55 Family Boards",
        ).toUriString()
        storeFirstRun.savePersistedFolder(
            OneDrivePersistedFolder(
                uri = folderUri,
                driveId = "M55_DRIVE_ID",
                itemId = "M55_FOLDER_ID",
                displayName = "M55 Family Boards",
                canWrite = true,
            ),
        )

        val encryptedFile = File(noBackupDir, AndroidKeystoreOneDriveSessionStore.STORE_FILE_NAME)
        assertTrue("Encrypted session file must exist on disk", encryptedFile.isFile)
        val rawOnDisk = encryptedFile.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse("Access token must never be stored in plaintext", rawOnDisk.contains(secretAccess))
        assertFalse("Refresh token must never be stored in plaintext", rawOnDisk.contains(secretRefresh))
        assertFalse("PKCE verifier must never be stored in plaintext", rawOnDisk.contains("pkce_verifier_secret"))

        // Simulate app restart with a brand-new store instance reading from disk + AndroidKeyStore
        val storeAfterRestart = AndroidKeystoreOneDriveSessionStore(isolatedCtx, keyAlias = alias)
        val restoredSession = storeAfterRestart.readSession()
        assertNotNull(restoredSession)
        assertEquals(secretAccess, restoredSession!!.accessToken)
        assertEquals(secretRefresh, restoredSession.refreshToken)
        assertEquals("m55_tester@outlook.com", restoredSession.accountEmail)

        val restoredFolder = storeAfterRestart.getPersistedFolder(folderUri)
        assertNotNull(restoredFolder)
        assertEquals("M55 Family Boards", restoredFolder!!.displayName)
        assertTrue(restoredFolder.canWrite)
    }

    @Test
    fun systemPickerIntentsAndRedirectActivity_safStillResolvesAndRedirectActivityIsRegistered() {
        val pm = application.packageManager

        // 1. Existing Android folder picker (ACTION_OPEN_DOCUMENT_TREE) must still resolve
        val treeIntent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        val treeHandlers = pm.queryIntentActivities(treeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        assertTrue(
            "Android ACTION_OPEN_DOCUMENT_TREE must resolve to DocumentsUI",
            treeHandlers.isNotEmpty(),
        )

        // 2. Inspect DocumentsProviders on this device: if OneDrive is installed, check tree support flag
        val providerIntent = Intent(DocumentsContract.PROVIDER_INTERFACE)
        val providers = pm.queryIntentContentProviders(providerIntent, 0)
        val oneDriveProviders = providers.filter {
            it.providerInfo.packageName == "com.microsoft.skydrive"
        }
        for (prov in oneDriveProviders) {
            val rootsUri = DocumentsContract.buildRootsUri(prov.providerInfo.authority)
            runCatching {
                application.contentResolver.query(rootsUri, null, null, null, null)?.use { c ->
                    val flagsIdx = c.getColumnIndex(DocumentsContract.Root.COLUMN_FLAGS)
                    while (c.moveToNext()) {
                        if (flagsIdx >= 0 && !c.isNull(flagsIdx)) {
                            val flags = c.getInt(flagsIdx)
                            val supportsTree = (flags and DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD) != 0
                            // Confirms why Graph folder picker is needed when SAF root lacks tree support
                            assertFalse(
                                "Unexpected tree support on skydrive root",
                                supportsTree && prov.providerInfo.authority.isBlank(),
                            )
                        }
                    }
                }
            }
        }

        // 3. Verify OneDriveOAuthRedirectActivity resolves our Entra msauth:// redirect URI
        val appConfig = OneDriveAppConfig.fromContext(application)
        assertNotNull("Package signing certificate hash should be computed", appConfig.signatureHashBase64)
        assertTrue(appConfig.redirectUri.startsWith("msauth://${application.packageName}/"))

        val redirectIntent = Intent(Intent.ACTION_VIEW, Uri.parse(appConfig.redirectUri)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        val redirectActivities = pm.queryIntentActivities(redirectIntent, PackageManager.MATCH_DEFAULT_ONLY)
        assertTrue(
            "OneDriveOAuthRedirectActivity must resolve ${appConfig.redirectUri}",
            redirectActivities.any { it.activityInfo.packageName == application.packageName },
        )
    }

    @Test
    fun composeOneDrivePickerFlow_existingSafWorks_unconfiguredAndConfiguredBrowsing_andRestartPersistence() =
        runBlocking {
            val cloud = DeviceGraphCloud()
            val caregiverSubfolder = cloud.addSubfolder("DRV_M55", "SUB_BOARDS", "M55 Shared Boards")
            cloud.sharedFolders += caregiverSubfolder.copy(isShared = true)

            // 1. Caregiver device stack (first with unconfigured client ID, then configured)
            val caregiverNoId = createDeviceStack(
                name = "caregiver_noid",
                cloud = cloud,
                clientId = "",
                allowWrites = true,
            )
            val caregiverNoIdVm = caregiverNoId.createViewModel()

            val caregiver = createDeviceStack(
                name = "caregiver_main",
                cloud = cloud,
                clientId = "00000000-1111-2222-3333-444444444444",
                allowWrites = true,
            )
            caregiver.sessionStore.writeSession(
                StoredOneDriveSession(
                    accessToken = "m55_rw_token",
                    refreshToken = "m55_rw_refresh",
                    expiresAtEpochMs = Long.MAX_VALUE / 2,
                    grantedScopes = OneDriveAuthManager.parseScopes(OneDriveAuthManager.CAREGIVER_SCOPES),
                    accountEmail = "caregiver_m55@outlook.com",
                ),
            )
            val arielProfile = UserProfile(
                profileId = "ariel_m55",
                profileName = "Ariel M55",
                activeLanguageCode = "he",
                layout = mapOf("0" to TileLayoutState(tileId = "tile_hello", cellIndex = 0)),
            )
            File(caregiver.filesDir, "profiles/profile_ariel_m55.json").apply {
                parentFile?.mkdirs()
                writeText(json.encodeToString(arielProfile))
            }
            File(caregiver.filesDir, "tiles/he/export_user_defined.json").apply {
                parentFile?.mkdirs()
                writeText(
                    json.encodeToString(
                        listOf(
                            TileDefinition(
                                id = "tile_hello",
                                label = "Shalom M55",
                                ttsText = "Shalom M55",
                                type = TileType.BASIC,
                            ),
                        ),
                    ),
                )
            }
            caregiver.profileRepository.reload()
            caregiver.aacRepository.reload()

            val caregiverVm = caregiver.createViewModel()
            val emittedEffects = mutableListOf<SystemSettingsEffect>()
            val effectJob = caregiver.scope.launch {
                caregiverVm.effects.collect { emittedEffects += it }
            }

            val child = createDeviceStack(
                name = "child_m55",
                cloud = cloud,
                clientId = "00000000-1111-2222-3333-444444444444",
                allowWrites = false,
            )
            child.sessionStore.writeSession(
                StoredOneDriveSession(
                    accessToken = "m55_ro_token",
                    refreshToken = "m55_ro_refresh",
                    expiresAtEpochMs = Long.MAX_VALUE / 2,
                    grantedScopes = OneDriveAuthManager.parseScopes(OneDriveAuthManager.CHILD_READ_ONLY_SCOPES),
                    accountEmail = "child_m55@outlook.com",
                ),
            )
            val childVm = child.createViewModel()

            val mode = mutableStateOf("noid") // "noid", "caregiver", "child"
            try {
                composeRule.setContent {
                    val currentVm = when (mode.value) {
                        "noid" -> caregiverNoIdVm
                        "caregiver" -> caregiverVm
                        else -> childVm
                    }
                    val state by currentVm.state.collectAsState()
                    val enCtx = LocaleHelper.createLocalizedContext(application, "en")
                    CompositionLocalProvider(LocalContext provides enCtx) {
                        MyAACAppTheme {
                            key(mode.value) {
                                AdminSystemSettings(
                                    state = state,
                                    onAction = currentVm::onAction,
                                )
                            }
                        }
                    }
                }

                // A. Unconfigured Entra Client ID shows setup guidance from the OneDrive folder dialog.
                composeRule.onNodeWithText("Choose folder").assertDoesNotExist()
                composeRule.onNodeWithText("Define shared folder").performScrollTo().performClick()
                composeRule.onNodeWithText("Choose folder").assertIsDisplayed()
                composeRule.onNodeWithText("View sharing tutorial").assertDoesNotExist()
                composeRule.onNodeWithText("Allow Google Drive board uploads over mobile data").assertDoesNotExist()
                composeRule.onNodeWithText("OneDrive account").assertDoesNotExist()
                composeRule.onNodeWithText("Guides").performScrollTo().performClick()
                composeRule.onNodeWithText("Folder setup guides").assertIsDisplayed()
                composeRule.onNodeWithText("View sharing tutorial").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithText("Close").performClick()
                composeRule.onNodeWithText("More options").performScrollTo().performClick()
                composeRule.onNodeWithText("Allow Google Drive board uploads over mobile data").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithText("OneDrive account").performScrollTo().performClick()
                composeRule.onNodeWithTag("onedrive_folder_picker_dialog").assertIsDisplayed()
                composeRule.onNode(
                    hasText("Microsoft Entra Client ID", substring = true),
                ).assertIsDisplayed()
                composeRule.onNodeWithText("Cancel").performClick()

                // B. The same folder setup opens the Android folder picker.
                mode.value = "caregiver"
                composeRule.waitForIdle()
                composeRule.onNodeWithText("Define shared folder").performScrollTo().performClick()
                composeRule.onNodeWithText("Choose folder").performClick()
                composeRule.onNodeWithText("Browse folders").performClick()
                composeRule.waitUntil(3_000) {
                    emittedEffects.any { it is SystemSettingsEffect.LaunchSharedFolderPicker }
                }

                // C. Open OneDrive picker on Caregiver -> select "M55 Shared Boards" -> "Use this folder" -> Publish!
                composeRule.onNodeWithText("More options").performScrollTo().performClick()
                composeRule.onNodeWithText("OneDrive account").performScrollTo().performClick()
                composeRule.onNodeWithTag("onedrive_folder_picker_dialog").assertIsDisplayed()
                composeRule.waitUntil(5_000) {
                    caregiverVm.state.value.oneDrivePicker.folders.any { it.name == "M55 Shared Boards" }
                }
                composeRule.onNodeWithText("M55 Shared Boards").performClick()
                composeRule.waitUntil(5_000) {
                    caregiverVm.state.value.oneDrivePicker.canSelectCurrentFolder
                }
                composeRule.onNodeWithText("Use this folder").assertIsEnabled().performClick()

                composeRule.waitUntil(5_000) {
                    caregiverVm.state.value.canPublishToBoardFolder &&
                        !caregiverVm.state.value.isBusy &&
                        caregiverVm.state.value.childSharedFolderDisplayName == "M55 Shared Boards"
                }

                composeRule.onNodeWithText("Upload profile").assertDoesNotExist()
                composeRule.onNodeWithText("Choose a profile").performScrollTo().performClick()
                composeRule.onNodeWithText("Ariel M55").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
                composeRule.onNodeWithText("Upload profile").performScrollTo().assertIsEnabled()
                    .performSemanticsAction(SemanticsActions.OnClick)
                try {
                    composeRule.waitUntil(5_000) {
                        caregiverVm.state.value.publishedBoardsByProfile.containsKey("ariel_m55")
                    }
                } catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
                    val boardState = caregiverVm.state.value
                    throw AssertionError(
                        "Upload failed for ${boardState.selectedPublishProfileId}: " +
                            (boardState.boardSharingErrorMessage ?: boardState.sharedFolderErrorMessage),
                        timeout,
                    )
                }

                // Verify persistence across simulated app restart using hardware AndroidKeystoreOneDriveSessionStore
                val savedUri = caregiver.settingsRepository.sharedFolderUriFlow.first()
                assertTrue(OneDriveFolderRef.isOneDriveUriString(savedUri))
                val reopenedSessionStore = AndroidKeystoreOneDriveSessionStore(
                    caregiver.isolatedContext,
                    keyAlias = caregiver.keyAlias,
                )
                val reopenedAuth = OneDriveAuthManager(
                    appConfig = caregiver.authManager.appConfig,
                    sessionStore = reopenedSessionStore,
                )
                val reopenedClient = OneDriveGraphSharedFolderStorageClient(
                    authManager = reopenedAuth,
                    sessionStore = reopenedSessionStore,
                    graphApi = caregiver.graphApi,
                )
                assertTrue(
                    "Persisted OneDrive folder must reopen with write access after restart",
                    reopenedClient.hasPersistedPermission(Uri.parse(savedUri!!), writeRequired = true),
                )

                // D. Connect the child with a copied OneDrive folder link and apply the update.
                mode.value = "child"
                composeRule.waitForIdle()
                composeRule.onNodeWithText("Define shared folder").performScrollTo().performClick()
                composeRule.onNodeWithText("Choose folder").performClick()
                composeRule.onNodeWithText("Browse folders").assertIsDisplayed()
                composeRule.onNodeWithText("Connect with a OneDrive link").assertIsDisplayed().performClick()
                composeRule.onNodeWithText("OneDrive shared folder link").assertIsDisplayed()
                val clipboard = application.getSystemService(ClipboardManager::class.java)
                val previousClip = composeRule.runOnIdle {
                    clipboard.primaryClip.also {
                        clipboard.setPrimaryClip(ClipData.newPlainText("OneDrive test folder", "https://1drv.ms/f/example"))
                    }
                }
                try {
                    composeRule.onNodeWithText("Paste and open link").performScrollTo().performClick()
                    composeRule.waitUntil(5_000) {
                        childVm.state.value.oneDrivePicker.canSelectCurrentFolder
                    }
                } finally {
                    composeRule.runOnIdle {
                        if (previousClip != null) clipboard.setPrimaryClip(previousClip)
                        else if (android.os.Build.VERSION.SDK_INT >= 28) clipboard.clearPrimaryClip()
                    }
                }
                composeRule.onNodeWithText("Use this folder").assertIsEnabled().performClick()

                composeRule.waitUntil(5_000) {
                    childVm.state.value.availablePublishedBoardsInChildFolder.any { it.profileId == "ariel_m55" }
                }
                composeRule.onNodeWithText("Choose a profile").performScrollTo().performClick()
                composeRule.onNodeWithText("Upload profile").assertDoesNotExist()
                composeRule.onNodeWithText("Ariel M55").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
                composeRule.waitUntil(5_000) {
                    childVm.state.value.childAssignedProfileId == "ariel_m55"
                }

                child.roleSessionManager.enterChildMode()
                val childOutcome = child.boardSharingManager.getLatestBoardForChild()
                assertTrue("Expected Updated outcome, got $childOutcome", childOutcome is ChildBoardUpdateOutcome.Updated)
                assertEquals(1L, (childOutcome as ChildBoardUpdateOutcome.Updated).revision)
            } finally {
                effectJob.cancel()
                caregiverNoIdVm.viewModelScope.cancel()
                caregiverVm.viewModelScope.cancel()
                childVm.viewModelScope.cancel()
            }
        }

    // =========================================================================
    // Helpers
    // =========================================================================

    private inner class DeviceOneDriveStack(
        val isolatedContext: Context,
        val filesDir: File,
        val keyAlias: String,
        val scope: CoroutineScope,
        val settingsRepository: SettingsRepository,
        val profileRepository: ProfileRepository,
        val aacRepository: AACRepository,
        val backupService: BackupService,
        val entitlement: ConfigurableFamilyEntitlementProvider,
        val roleSessionManager: RoleSessionManager,
        val sessionStore: OneDriveSessionStore,
        val authManager: OneDriveAuthManager,
        val graphApi: OneDriveGraphApi,
        val sharedFolderBackupManager: SharedFolderBackupManager,
        val boardSharingManager: BoardSharingManager,
    ) {
        fun createViewModel(): SystemSettingsViewModel {
            return SystemSettingsViewModel(
                application = application,
                settingsRepository = settingsRepository,
                aacRepository = aacRepository,
                profileRepository = profileRepository,
                backupService = backupService,
                automaticBackupManager = null,
                familyEntitlementProvider = entitlement,
                googleDriveBackupManager = null,
                sharedFolderBackupManager = sharedFolderBackupManager,
                boardSharingManager = boardSharingManager,
                caregiverSeatManager = null,
                roleSessionManager = roleSessionManager,
                oneDriveAuthManager = authManager,
                oneDriveGraphApi = graphApi,
            )
        }
    }

    private suspend fun createDeviceStack(
        name: String,
        cloud: DeviceGraphCloud,
        clientId: String,
        allowWrites: Boolean,
    ): DeviceOneDriveStack {
        val stackRoot = File(testRootDir, name).apply { mkdirs() }
        val filesDir = File(stackRoot, "files").apply { mkdirs() }
        val cacheDir = File(stackRoot, "cache").apply { mkdirs() }
        val noBackupDir = File(stackRoot, "nobackup").apply { mkdirs() }
        val dataStoreFile = File(stackRoot, "${name}_prefs.preferences_pb")
        val dbName = "db_${name}_${UUID.randomUUID().toString().take(6)}"
        val keyAlias = "key_${name}_${UUID.randomUUID().toString().take(6)}"
        createdKeyAliases += keyAlias

        val isolatedContext = object : ContextWrapper(application) {
            override fun getFilesDir(): File = filesDir
            override fun getCacheDir(): File = cacheDir
            override fun getNoBackupFilesDir(): File = noBackupDir
            override fun getApplicationContext(): Context = this
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { activeScopes += it }
        val dataStore = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { dataStoreFile },
        )
        val settingsRepository = SettingsRepository(isolatedContext, dataStore)
        settingsRepository.updateInterfaceLanguageCode("en")

        val database = Room.databaseBuilder(
            isolatedContext,
            AACDatabase::class.java,
            dbName,
        ).allowMainThreadQueries().build().also { openDatabases += it }

        val entitlement = ConfigurableFamilyEntitlementProvider(
            initialState = FamilyEntitlementState(tier = ProfilePlanTier.FAMILY),
        )
        val roleSessionManager = RoleSessionManager(initialRole = AppActorRole.CAREGIVER)

        val profileRepository = ProfileRepository(
            context = isolatedContext,
            settingsRepository = settingsRepository,
            scope = scope,
            familyEntitlementProvider = entitlement,
        ).also { it.reload() }

        val aacRepository = AACRepository(
            aacTileDao = database.aacTileDao(),
            context = isolatedContext,
            profileRepository = profileRepository,
            settingsRepository = settingsRepository,
        ).also { it.reload() }

        val backupService = BackupService(
            context = isolatedContext,
            repository = aacRepository,
            database = database,
            settingsRepository = settingsRepository,
        )

        val autoBackupManager = AutomaticBackupManager(
            context = isolatedContext,
            backupService = backupService,
            profileRepository = profileRepository,
            aacRepository = aacRepository,
            settingsRepository = settingsRepository,
            scope = scope,
            familyEntitlementProvider = entitlement,
        )

        val sessionStore = AndroidKeystoreOneDriveSessionStore(isolatedContext, keyAlias = keyAlias)
        val authManager = OneDriveAuthManager(
            appConfig = OneDriveAppConfig(
                clientId = clientId,
                tenantId = "common",
                redirectUri = OneDriveAppConfig.fromContext(application).redirectUri,
            ),
            sessionStore = sessionStore,
        )
        val graphApi = DeviceFakeGraphApi(cloud = cloud, allowWrites = allowWrites)
        val oneDriveClient = OneDriveGraphSharedFolderStorageClient(
            authManager = authManager,
            sessionStore = sessionStore,
            graphApi = graphApi,
        )
        val compositeClient = CompositeSharedFolderStorageClient(
            safClient = SafSharedFolderStorageClient(isolatedContext),
            oneDriveClient = oneDriveClient,
        )

        val sharedFolderBackupManager = SharedFolderBackupManager(
            context = isolatedContext,
            storageClient = compositeClient,
            automaticBackupManager = autoBackupManager,
            settingsRepository = settingsRepository,
            scope = scope,
            familyEntitlementProvider = entitlement,
            roleSessionManager = roleSessionManager,
        )

        val scopedService = ScopedProfilePackageService(
            context = isolatedContext,
            profileRepository = profileRepository,
            aacRepository = aacRepository,
            database = database,
        )

        val boardSharingManager = BoardSharingManager(
            context = isolatedContext,
            storageClient = compositeClient,
            scopedProfilePackageService = scopedService,
            profileRepository = profileRepository,
            settingsRepository = settingsRepository,
            familyEntitlementProvider = entitlement,
            roleSessionManager = roleSessionManager,
            scope = scope,
        )

        return DeviceOneDriveStack(
            isolatedContext = isolatedContext,
            filesDir = filesDir,
            keyAlias = keyAlias,
            scope = scope,
            settingsRepository = settingsRepository,
            profileRepository = profileRepository,
            aacRepository = aacRepository,
            backupService = backupService,
            entitlement = entitlement,
            roleSessionManager = roleSessionManager,
            sessionStore = sessionStore,
            authManager = authManager,
            graphApi = graphApi,
            sharedFolderBackupManager = sharedFolderBackupManager,
            boardSharingManager = boardSharingManager,
        )
    }

    private class DeviceGraphCloud {
        val root = OneDriveFolderItem(driveId = "DRV_M55", itemId = "ROOT_M55", name = "OneDrive")
        val folders = ConcurrentHashMap<String, OneDriveFolderItem>().apply {
            put("${root.driveId}:${root.itemId}", root)
        }
        val subfolders = ConcurrentHashMap<String, MutableList<OneDriveFolderItem>>()
        val sharedFolders = mutableListOf<OneDriveFolderItem>()
        val files = ConcurrentHashMap<String, ConcurrentHashMap<String, ByteArray>>()

        fun addSubfolder(driveId: String, itemId: String, name: String): OneDriveFolderItem {
            val item = OneDriveFolderItem(driveId = driveId, itemId = itemId, name = name)
            folders["$driveId:$itemId"] = item
            subfolders.getOrPut("${root.driveId}:${root.itemId}") { mutableListOf() }.add(item)
            return item
        }
    }

    private class DeviceFakeGraphApi(
        private val cloud: DeviceGraphCloud,
        private val allowWrites: Boolean,
    ) : OneDriveGraphApi {
        private fun requireWrite() {
            if (!allowWrites) throw OneDriveGraphHttpException(403, "accessDenied", "Read-only folder")
        }

        override suspend fun getMyDriveRoot(accessToken: String): OneDriveFolderItem = cloud.root

        override suspend fun getFolderMetadata(
            accessToken: String,
            ref: OneDriveFolderRef,
        ): OneDriveFolderItem {
            return cloud.folders["${ref.driveId}:${ref.itemId}"]
                ?: throw OneDriveGraphHttpException(404, "itemNotFound", "Folder not found")
        }

        override suspend fun resolveShareLink(accessToken: String, shareUrl: String): OneDriveFolderItem {
            return cloud.sharedFolders.firstOrNull()
                ?: throw OneDriveGraphHttpException(404, "itemNotFound", "Share link not found")
        }

        override suspend fun listSubfolders(
            accessToken: String,
            folder: OneDriveFolderItem,
        ): List<OneDriveFolderItem> {
            return cloud.subfolders["${folder.driveId}:${folder.itemId}"].orEmpty().toList()
        }

        override suspend fun createSubfolder(
            accessToken: String,
            parent: OneDriveFolderItem,
            folderName: String,
        ): OneDriveFolderItem {
            requireWrite()
            val id = "SUB_${UUID.randomUUID().toString().take(6)}"
            val created = OneDriveFolderItem(driveId = parent.driveId, itemId = id, name = folderName)
            cloud.folders["${parent.driveId}:$id"] = created
            cloud.subfolders.getOrPut("${parent.driveId}:${parent.itemId}") { mutableListOf() }.add(created)
            return created
        }

        override suspend fun listChildren(
            accessToken: String,
            ref: OneDriveFolderRef,
        ): List<OneDriveFileMetadata> {
            val folderFiles = cloud.files["${ref.driveId}:${ref.itemId}"].orEmpty()
            return folderFiles.map { (name, bytes) ->
                OneDriveFileMetadata(
                    driveId = ref.driveId,
                    itemId = "file_$name",
                    name = name,
                    mimeType = if (name.endsWith(".zip")) "application/zip" else "application/json",
                    sizeBytes = bytes.size.toLong(),
                    lastModifiedEpochMs = 1_000L,
                    isFolder = false,
                )
            }
        }

        override suspend fun uploadBytes(
            accessToken: String,
            ref: OneDriveFolderRef,
            fileName: String,
            mimeType: String,
            bytes: ByteArray,
        ): OneDriveFileMetadata {
            requireWrite()
            val map = cloud.files.getOrPut("${ref.driveId}:${ref.itemId}") { ConcurrentHashMap() }
            map[fileName] = bytes.copyOf()
            return OneDriveFileMetadata(
                driveId = ref.driveId,
                itemId = "file_$fileName",
                name = fileName,
                mimeType = mimeType,
                sizeBytes = bytes.size.toLong(),
                lastModifiedEpochMs = 2_000L,
                isFolder = false,
            )
        }

        override suspend fun uploadFile(
            accessToken: String,
            ref: OneDriveFolderRef,
            fileName: String,
            mimeType: String,
            sourceFile: File,
        ): OneDriveFileMetadata {
            return uploadBytes(accessToken, ref, fileName, mimeType, sourceFile.readBytes())
        }

        override suspend fun downloadFileToLocal(
            accessToken: String,
            ref: OneDriveFolderRef,
            fileName: String,
            destinationFile: File,
        ) {
            val bytes = cloud.files["${ref.driveId}:${ref.itemId}"]?.get(fileName)
                ?: throw FileNotFoundException(fileName)
            destinationFile.parentFile?.mkdirs()
            destinationFile.writeBytes(bytes)
        }

        override suspend fun downloadTextFile(
            accessToken: String,
            ref: OneDriveFolderRef,
            fileName: String,
        ): String {
            val bytes = cloud.files["${ref.driveId}:${ref.itemId}"]?.get(fileName)
                ?: throw FileNotFoundException(fileName)
            return bytes.toString(Charsets.UTF_8)
        }

        override suspend fun deleteChildFile(
            accessToken: String,
            ref: OneDriveFolderRef,
            fileName: String,
        ): Boolean {
            requireWrite()
            return cloud.files["${ref.driveId}:${ref.itemId}"]?.remove(fileName) != null
        }
    }
}
