package com.kon.myaacapp

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kon.myaacapp.data.local.AACDatabase
import com.kon.myaacapp.data.local.entity.AACTile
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
import com.kon.myaacapp.domain.role.RoleAccessDeniedException
import com.kon.myaacapp.domain.role.RoleSessionManager
import com.kon.myaacapp.domain.usecase.tile.IncrementTileClickUseCase
import com.kon.myaacapp.domain.usecase.tile.ObserveTilesUseCase
import com.kon.myaacapp.service.backup.AutomaticBackupManager
import com.kon.myaacapp.service.backup.BackupService
import com.kon.myaacapp.service.backup.BoardPublicationRecord
import com.kon.myaacapp.service.backup.BoardSharingManager
import com.kon.myaacapp.service.backup.ScopedProfilePackageService
import com.kon.myaacapp.service.backup.SharedFolderBackupManager
import com.kon.myaacapp.service.backup.SharedFolderEntry
import com.kon.myaacapp.service.backup.SharedFolderStorageClient
import com.kon.myaacapp.ui.admin.system.AdminSystemSettings
import com.kon.myaacapp.ui.admin.system.SystemSettingsAction
import com.kon.myaacapp.ui.admin.system.SystemSettingsViewModel
import com.kon.myaacapp.ui.communication.CommunicationSessionController
import com.kon.myaacapp.ui.communication.CommunicationViewModel
import com.kon.myaacapp.ui.communication.MainCommunicationScreen
import com.kon.myaacapp.ui.theme.MyAACAppTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class FamilyBoardSharingInstrumentedTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var testRootDir: File
    private val stacks = mutableListOf<DeviceStack>()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    @Before
    fun setUp() {
        val id = UUID.randomUUID().toString().take(8)
        testRootDir = File(application.filesDir, "family_board_test_$id").apply {
            deleteRecursively()
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        runBlocking {
            stacks.forEach { stack ->
                stack.scope.coroutineContext[kotlinx.coroutines.Job]?.cancelAndJoin()
                stack.database.close()
                stack.filesDir.deleteRecursively()
                stack.dataStoreFile.delete()
                application.deleteDatabase(stack.dbName)
            }
            stacks.clear()
            testRootDir.deleteRecursively()
        }
    }

    @Test
    fun endToEnd_caregiverPublishesWithMedia_childScreenRemainsUsableDuringDownload_andScopedUpdatePreservesOtherState() =
        runBlocking {
            val sharedCloud = SharedDriveFolderInMemory()
            val treeUri = Uri.parse("content://com.google.android.apps.docs.storage/tree/FamilyBoards")

            // 1. Caregiver prepares and publishes board with real PNG + WAV media
            val caregiver = createDeviceStack("caregiver_e2e", sharedCloud, hasFamily = true)
            caregiver.roleSessionManager.unlockCaregiverMode()
            caregiver.sharedFolderBackupManager.onFolderSelectedSuspend(treeUri).getOrThrow()

            val customPng = createPngBytes(Color.MAGENTA)
            val customWav = createWavBytes(seedByte = 0x37)
            val pngFile = File(caregiver.filesDir, "images/mango_custom.png").apply {
                parentFile?.mkdirs()
                writeBytes(customPng)
            }
            val wavFile = File(caregiver.filesDir, "audio_tiles/he/mango_voice.wav").apply {
                parentFile?.mkdirs()
                writeBytes(customWav)
            }

            val mangoDef = TileDefinition(
                id = "tile_mango_1",
                label = "Mango",
                ttsText = "Mango",
                imageUri = pngFile.absolutePath,
                audioUri = wavFile.absolutePath,
                languageCode = "he",
                type = TileType.BASIC,
                isCustomAudio = true,
            )
            val helloDef = TileDefinition(
                id = "tile_hello_existing",
                label = "HelloNow",
                ttsText = "HelloNow",
                languageCode = "en",
                type = TileType.BASIC,
            )
            File(caregiver.filesDir, "tiles/he/export_user_defined.json").apply {
                parentFile?.mkdirs()
                writeText(json.encodeToString(listOf(mangoDef)))
            }
            File(caregiver.filesDir, "tiles/en/export_user_defined.json").apply {
                parentFile?.mkdirs()
                writeText(json.encodeToString(listOf(helloDef)))
            }

            val publishedProfile = UserProfile(
                profileId = "noa_child_profile",
                profileName = "Noa",
                activeLanguageCode = "he",
                layout = mapOf(
                    "0" to TileLayoutState(tileId = "tile_mango_1", cellIndex = 0),
                ),
            )
            File(caregiver.filesDir, "profiles/profile_noa_child_profile.json").apply {
                parentFile?.mkdirs()
                writeText(json.encodeToString(publishedProfile))
            }
            caregiver.profileRepository.reload()
            caregiver.aacRepository.reload()

            // 2. Child device starts with an initial Noa board + a Sibling board + custom settings + Room row
            val child = createDeviceStack("child_e2e", sharedCloud, hasFamily = true)
            child.settingsRepository.updateInterfaceLanguageCode("en")
            child.settingsRepository.updateGridColumns(4)
            child.settingsRepository.updateGridRows(3)
            child.settingsRepository.updateSpeakOnTilePress(false)
            child.settingsRepository.updateShowSentenceBar(true)

            val initialNoaTile = TileDefinition(
                id = "tile_mango_1",
                label = "OldTile",
                ttsText = "OldTile",
                languageCode = "he",
                type = TileType.BASIC,
            )
            File(child.filesDir, "tiles/he/export_user_defined.json").apply {
                parentFile?.mkdirs()
                writeText(json.encodeToString(listOf(initialNoaTile)))
            }
            // Also insert a stale Room row for tile_mango_1 to verify ScopedProfilePackageService syncs Room too!
            child.database.aacTileDao().insertTiles(
                listOf(
                    AACTile(
                        id = "tile_mango_1",
                        languageCode = "he",
                        label = "OldTile",
                        ttsText = "OldTile",
                        isCategory = false,
                        cellIndex = 0,
                    ),
                ),
            )

            val initialNoaProfile = UserProfile(
                profileId = "noa_child_profile",
                profileName = "Noa",
                activeLanguageCode = "he",
                layout = mapOf("0" to TileLayoutState(tileId = "tile_mango_1", cellIndex = 0)),
            )
            val siblingProfile = UserProfile(
                profileId = "sibling_profile",
                profileName = "Sibling",
                activeLanguageCode = "en",
                layout = mapOf("0" to TileLayoutState(tileId = "sibling_keep", cellIndex = 0)),
            )
            File(child.filesDir, "profiles/profile_noa_child_profile.json").apply {
                parentFile?.mkdirs()
                writeText(json.encodeToString(initialNoaProfile))
            }
            File(child.filesDir, "profiles/profile_sibling_profile.json").apply {
                parentFile?.mkdirs()
                writeText(json.encodeToString(siblingProfile))
            }
            child.profileRepository.reload()
            child.aacRepository.reload()
            child.profileRepository.switchProfile("noa_child_profile")
            child.roleSessionManager.enterChildMode()

            val getLatestLabel = application.resources.let {
                com.kon.myaacapp.core.locale.LocaleHelper
                    .createLocalizedContext(application, "en")
                    .getString(R.string.child_board_get_latest_button)
            }
            val settings = composeRule.onNodeWithContentDescription("Caregiver settings")
            val pinDialog = composeRule.onNodeWithText("Admin Access")
            val communicationVm = CommunicationViewModel(
                application = application,
                settingsRepository = child.settingsRepository,
                observeTilesUseCase = ObserveTilesUseCase(child.aacRepository),
                incrementTileClickUseCase = IncrementTileClickUseCase(child.aacRepository),
                communicationSessionController = CommunicationSessionController(),
                profileRepository = child.profileRepository,
                boardSharingManager = child.boardSharingManager,
                roleSessionManager = child.roleSessionManager,
            )

            composeRule.setContent {
                val uiState by communicationVm.state.collectAsState()
                val enCtx = com.kon.myaacapp.core.locale.LocaleHelper.createLocalizedContext(
                    application,
                    "en",
                )
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.ui.platform.LocalContext provides enCtx,
                ) {
                    MyAACAppTheme {
                        MainCommunicationScreen(
                            state = uiState,
                            onAction = communicationVm::onAction,
                        )
                    }
                }
            }

            composeRule.waitUntil(timeoutMillis = 5_000) {
                communicationVm.state.value.layoutSettingsLoaded &&
                    communicationVm.state.value.tiles.any { it.label == "OldTile" }
            }

            // Before caregiver setup, "Get latest board" must NOT be shown
            assertEquals(
                0,
                composeRule.onAllNodesWithText(getLatestLabel).fetchSemanticsNodes().size,
            )
            settings.performClick()
            pinDialog.assertIsDisplayed()
            composeRule.onNodeWithText("Cancel").performClick()

            // Caregiver unlocks caregiver mode, connects read-only folder, and assigns Noa's profile
            child.roleSessionManager.unlockCaregiverMode()
            child.boardSharingManager.onChildFolderSelected(treeUri).getOrThrow()
            assertFalse(child.storageClient.hasPersistedPermission(treeUri, writeRequired = true))
            assertTrue(child.storageClient.hasPersistedPermission(treeUri, writeRequired = false))
            child.boardSharingManager.assignChildProfile("noa_child_profile", "Noa").getOrThrow()
            child.roleSessionManager.enterChildMode()

            communicationVm.checkForBoardUpdate()
            composeRule.onNodeWithText(getLatestLabel).assertDoesNotExist()

            val pubRecord = caregiver.boardSharingManager.publishBoard("noa_child_profile").getOrThrow()
            assertEquals(1L, pubRecord.revision)
            settings.performClick()
            pinDialog.assertDoesNotExist()
            composeRule.waitUntil(timeoutMillis = 5_000) {
                composeRule.onAllNodesWithText(getLatestLabel).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText(getLatestLabel).assertIsDisplayed()

            // Gate the archive download so we can verify the board stays usable DURING download!
            val downloadStarted = CompletableDeferred<Unit>()
            val releaseDownload = CompletableDeferred<Unit>()
            child.storageClient.onReadArchiveGate = {
                downloadStarted.complete(Unit)
                releaseDownload.await()
            }

            composeRule.onNodeWithText(getLatestLabel).performClick()
            downloadStarted.await()

            composeRule.waitUntil(timeoutMillis = 5_000) {
                communicationVm.state.value.isBoardUpdateDownloading
            }

            // While download is actively in progress, tap "OldTile" on the board and verify sentence updates!
            composeRule.onNodeWithText("OldTile").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000) {
                communicationVm.state.value.sentence.any { it.label == "OldTile" }
            }

            // Finish the download and verify the updated tile + media appear without touching Sibling or settings!
            child.storageClient.onReadArchiveGate = null
            releaseDownload.complete(Unit)

            composeRule.waitUntil(timeoutMillis = 10_000) {
                !communicationVm.state.value.isBoardUpdateDownloading &&
                    communicationVm.state.value.tiles.any { it.label == "Mango" }
            }
            composeRule.onNodeWithText("Mango").assertIsDisplayed()

            val appliedDef = child.aacRepository.baseDefinitions.value.first {
                it.id == "tile_mango_1" && it.languageCode == "he"
            }
            assertNotNull(appliedDef.imageUri)
            assertNotNull(appliedDef.audioUri)
            assertArrayEquals(customPng, File(appliedDef.imageUri!!).readBytes())
            assertArrayEquals(customWav, File(appliedDef.audioUri!!).readBytes())

            // Verify sibling profile, app settings, and active selection were preserved
            val preservedSibling = child.profileRepository.profiles.value.first {
                it.profileId == "sibling_profile"
            }
            assertEquals("sibling_keep", preservedSibling.layout["0"]?.tileId)
            assertEquals(4, child.settingsRepository.gridColumnsFlow.first())
            assertEquals(3, child.settingsRepository.gridRowsFlow.first())
            assertFalse(child.settingsRepository.speakOnTilePressFlow.first())
            assertEquals("noa_child_profile", child.settingsRepository.activeProfileIdFlow.first())

            communicationVm.checkForBoardUpdate()
            composeRule.onNodeWithText(getLatestLabel).assertDoesNotExist()

            // Corrupt a rev 2 archive in shared folder -> board preserves Mango!
            val rev2 = caregiver.boardSharingManager.publishBoard("noa_child_profile").getOrThrow()
            val validBytes = sharedCloud.files[rev2.archiveFileName]!!
            sharedCloud.files[rev2.archiveFileName] = validBytes.copyOf(16) // Truncated/corrupt

            child.settingsRepository.updateShowSentenceBar(false)
            composeRule.waitUntil(timeoutMillis = 5_000) {
                !communicationVm.state.value.showSentenceBar
            }
            child.storageClient.omitFileFromNextListing = rev2.archiveFileName
            settings.performClick()
            pinDialog.assertDoesNotExist()
            composeRule.waitUntil(timeoutMillis = 5_000) {
                communicationVm.state.value.isBoardUpdateAvailable
            }
            child.entitlement.setFamilyEntitlementActive(false)
            composeRule.waitUntil(timeoutMillis = 5_000) {
                !communicationVm.state.value.canRefreshBoardUpdates
            }
            composeRule.onNodeWithText(getLatestLabel).assertDoesNotExist()
            assertEquals(
                com.kon.myaacapp.service.backup.ChildBoardSyncStatus.SUBSCRIPTION_REQUIRED,
                child.boardSharingManager.checkChildUpdateAvailability(),
            )
            assertTrue(
                child.boardSharingManager.getLatestBoardForChild()
                    is com.kon.myaacapp.service.backup.ChildBoardUpdateOutcome.Failed,
            )
            assertEquals("noa_child_profile", child.settingsRepository.childAssignedProfileIdFlow.first())
            composeRule.onNodeWithText("Mango").assertIsDisplayed()

            child.entitlement.setFamilyEntitlementActive(true)
            composeRule.waitUntil(timeoutMillis = 5_000) {
                communicationVm.state.value.isBoardUpdateAvailable
            }
            composeRule.onNodeWithText(getLatestLabel).performClick()
            composeRule.waitUntil(timeoutMillis = 5_000) {
                communicationVm.state.value.boardUpdateErrorMessage != null
            }
            // Mango tile is still preserved and displayed!
            composeRule.onNodeWithText("Mango").assertIsDisplayed()

            settings.performTouchInput { longClick() }
            pinDialog.assertIsDisplayed()
            composeRule.onNodeWithText("Cancel").performClick()

            // Verify child role cannot publish or run full restore
            val publishFromChild = child.boardSharingManager.publishBoard("noa_child_profile")
            assertTrue(publishFromChild.exceptionOrNull() is RoleAccessDeniedException)
            assertFalse(child.sharedFolderBackupManager.restoreDownloadedSnapshot())
        }

    @Test
    fun refreshPublishedBoardsButton_discoversNewBoardWithoutChangingAssignedProfile() = runBlocking {
        val cloud = SharedDriveFolderInMemory()
        val folder = Uri.parse("content://com.google.android.apps.docs.storage/tree/RefreshBoards")
        val publisher = createDeviceStack("refresh_publisher", cloud, hasFamily = true)
        val receiver = createDeviceStack("refresh_receiver", cloud, hasFamily = true)
        publisher.roleSessionManager.unlockCaregiverMode()
        receiver.roleSessionManager.unlockCaregiverMode()

        // Add a local-only profile on receiver to confirm it is never offered as a child shared-folder choice
        val localReceiverOnly = UserProfile(
            profileId = "receiver_local_only",
            profileName = "Local Receiver Only",
            activeLanguageCode = "he",
        )
        File(receiver.filesDir, "profiles/profile_receiver_local_only.json")
            .writeText(json.encodeToString(localReceiverOnly))
        receiver.profileRepository.reload()

        publisher.sharedFolderBackupManager.onFolderSelectedSuspend(folder).getOrThrow()
        receiver.boardSharingManager.onChildFolderSelected(folder).getOrThrow()
        receiver.boardSharingManager.assignChildProfile("default", "Existing assignment").getOrThrow()

        val viewModel = SystemSettingsViewModel(
            application = application,
            settingsRepository = receiver.settingsRepository,
            aacRepository = receiver.aacRepository,
            profileRepository = receiver.profileRepository,
            backupService = receiver.backupService,
            automaticBackupManager = null,
            familyEntitlementProvider = receiver.entitlement,
            googleDriveBackupManager = null,
            sharedFolderBackupManager = receiver.sharedFolderBackupManager,
            boardSharingManager = receiver.boardSharingManager,
            caregiverSeatManager = null,
            roleSessionManager = receiver.roleSessionManager,
        )
        try {
            composeRule.setContent {
                val state by viewModel.state.collectAsState()
                MyAACAppTheme {
                    AdminSystemSettings(state, viewModel::onAction)
                }
            }
            val childDeviceLabel = hasText("Child device") or hasText("מכשיר הילד")
            val manageSetupLabel = hasText("Manage setup") or hasText("ניהול הגדרה")
            val refreshLabel = hasText("Refresh published boards") or
                hasText("רענון לוחות שפורסמו")
            composeRule.onNode(refreshLabel).assertDoesNotExist()
            composeRule.onNode(childDeviceLabel).performScrollTo().performClick()
            composeRule.waitUntil(5_000) {
                composeRule.onAllNodes(manageSetupLabel).fetchSemanticsNodes().isNotEmpty()
            }
            // Refresh and disconnect stay tucked under Manage setup once configured
            composeRule.onNode(refreshLabel).assertDoesNotExist()
            composeRule.onNode(manageSetupLabel).performScrollTo().performClick()
            composeRule.waitUntil(5_000) {
                composeRule.onAllNodes(refreshLabel).fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithText("Published after connecting").assertDoesNotExist()
            composeRule.onNodeWithText("Local Receiver Only").assertDoesNotExist()

            val newProfile = UserProfile(
                profileId = "newly_published",
                profileName = "Published after connecting",
                activeLanguageCode = "he",
            )
            File(publisher.filesDir, "profiles/profile_newly_published.json")
                .writeText(json.encodeToString(newProfile))
            publisher.profileRepository.reload()
            publisher.boardSharingManager.publishBoard(newProfile.profileId).getOrThrow()

            composeRule.onNode(refreshLabel).performScrollTo().performClick()
            composeRule.waitUntil(5_000) {
                viewModel.state.value.availablePublishedBoardsInChildFolder
                    .any { it.profileId == newProfile.profileId }
            }
            val setupLabel = hasText("Disconnect child device") or hasText("ניתוק מכשיר הילד")
            composeRule.onNode(setupLabel).performScrollTo()
            composeRule.onNodeWithText(newProfile.profileName).performScrollTo().assertIsDisplayed()
            composeRule.onNodeWithText("Local Receiver Only").assertDoesNotExist()
            assertEquals("default", receiver.settingsRepository.childAssignedProfileIdFlow.first())
            assertFalse(File(receiver.filesDir, "profiles/profile_newly_published.json").exists())
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun simplifiedSystemTab_compactBackupsMoreOptions_caregiverConnectPublish_andChildPublishedOnlyFlow() =
        runBlocking {
            val cloud = SharedDriveFolderInMemory()
            val folder = Uri.parse("content://com.google.android.apps.docs.storage/tree/SimplifiedSystemTab")
            val caregiver = createDeviceStack("simplified_caregiver", cloud, hasFamily = true)
            val child = createDeviceStack("simplified_child", cloud, hasFamily = false)
            caregiver.settingsRepository.updateInterfaceLanguageCode("en")
            child.settingsRepository.updateInterfaceLanguageCode("en")
            caregiver.roleSessionManager.unlockCaregiverMode()
            child.roleSessionManager.unlockCaregiverMode()

            val caregiverChildProfile = UserProfile(
                profileId = "shared_ariel",
                profileName = "Ariel Shared",
                activeLanguageCode = "he",
                layout = mapOf("0" to TileLayoutState(tileId = "ariel_water", cellIndex = 0)),
            )
            File(caregiver.filesDir, "profiles/profile_shared_ariel.json")
                .writeText(json.encodeToString(caregiverChildProfile))
            caregiver.profileRepository.reload()

            // Local-only profile on child device must NOT appear as a selectable child shared-folder profile
            val childLocalOnly = UserProfile(
                profileId = "child_local_sibling",
                profileName = "Unpublished Local Sibling",
                activeLanguageCode = "he",
            )
            File(child.filesDir, "profiles/profile_child_local_sibling.json")
                .writeText(json.encodeToString(childLocalOnly))
            child.profileRepository.reload()

            val caregiverVm = SystemSettingsViewModel(
                application = application,
                settingsRepository = caregiver.settingsRepository,
                aacRepository = caregiver.aacRepository,
                profileRepository = caregiver.profileRepository,
                backupService = caregiver.backupService,
                automaticBackupManager = null,
                familyEntitlementProvider = caregiver.entitlement,
                googleDriveBackupManager = null,
                sharedFolderBackupManager = caregiver.sharedFolderBackupManager,
                boardSharingManager = caregiver.boardSharingManager,
                caregiverSeatManager = null,
                roleSessionManager = caregiver.roleSessionManager,
            )
            val childVm = SystemSettingsViewModel(
                application = application,
                settingsRepository = child.settingsRepository,
                aacRepository = child.aacRepository,
                profileRepository = child.profileRepository,
                backupService = child.backupService,
                automaticBackupManager = null,
                familyEntitlementProvider = child.entitlement,
                googleDriveBackupManager = null,
                sharedFolderBackupManager = child.sharedFolderBackupManager,
                boardSharingManager = child.boardSharingManager,
                caregiverSeatManager = null,
                roleSessionManager = child.roleSessionManager,
            )
            val showChildScreen = androidx.compose.runtime.mutableStateOf(false)
            val fullProfileFileActions = mutableListOf<SystemSettingsAction>()

            try {
                composeRule.setContent {
                    val isChild = showChildScreen.value
                    val activeVm = if (isChild) childVm else caregiverVm
                    val state by activeVm.state.collectAsState()
                    val localizedCtx = com.kon.myaacapp.core.locale.LocaleHelper.createLocalizedContext(application, "en")
                    androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.ui.platform.LocalContext provides localizedCtx,
                    ) {
                        MyAACAppTheme {
                            androidx.compose.runtime.key(isChild) {
                                AdminSystemSettings(state) { action ->
                                    when (action) {
                                        SystemSettingsAction.SaveBackupClicked,
                                        SystemSettingsAction.ShareBackupClicked -> fullProfileFileActions.add(action)
                                        else -> activeVm.onAction(action)
                                    }
                                }
                            }
                        }
                    }
                }

                // 1. Backups card is compact: no "Automatic backups" switch or "Save profiles now" button
                composeRule.onNodeWithText("Automatic backups").assertDoesNotExist()
                composeRule.onNodeWithText("Save profiles now").assertDoesNotExist()
                composeRule.onNodeWithText("Restore version").performScrollTo().assertIsDisplayed()

                composeRule.onNodeWithText("Import one profile").assertDoesNotExist()
                composeRule.onNodeWithText("Export one profile").assertDoesNotExist()
                composeRule.onNodeWithText("Import & export").performScrollTo().performClick()
                composeRule.onNodeWithText("Restore all profiles from a file").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithText("Import one profile").performScrollTo().assertIsDisplayed()
                val publishProfileBeforeExport = caregiverVm.state.value.selectedPublishProfileId
                composeRule.onNodeWithText("Export one profile").performScrollTo().performClick()
                composeRule.onNodeWithText("Ariel Shared").performClick()
                composeRule.onNodeWithText("Save file").assertIsDisplayed()
                composeRule.onNodeWithText("Share file").assertIsDisplayed()
                composeRule.onNodeWithText("Cancel").performClick()
                assertEquals(publishProfileBeforeExport, caregiverVm.state.value.selectedPublishProfileId)
                composeRule.onNodeWithText("Import & export").performScrollTo().performClick()

                // Manage caregivers is hidden when seat backend/identity are unavailable
                composeRule.onNodeWithText("Manage caregivers").assertDoesNotExist()

                // 2. Caregiver "Publish a board": shows "Connect folder" until configured
                composeRule.onNodeWithText("Publish a board").performScrollTo().performClick()
                composeRule.onNodeWithText("Publish board for child").assertDoesNotExist()
                composeRule.onAllNodesWithText("Connect folder")[0].performScrollTo().assertIsDisplayed()

                caregiverVm.onAction(SystemSettingsAction.SharedFolderSelected(folder))
                composeRule.waitUntil(5_000) { caregiverVm.state.value.isSharedFolderConfigured }

                composeRule.onNodeWithText("Ariel Shared").performScrollTo().performClick()
                composeRule.onNodeWithText("Publish board for child").performScrollTo().performClick()
                composeRule.waitUntil(5_000) {
                    caregiverVm.state.value.publishedBoardsByProfile.containsKey("shared_ariel")
                }
                composeRule.onNode(hasText("revision 1", substring = true)).performScrollTo().assertIsDisplayed()

                // 3. Switch to Child device UI: prompts to connect folder, then offers ONLY published board
                showChildScreen.value = true
                composeRule.waitForIdle()

                composeRule.onNodeWithText("Restore version").assertDoesNotExist()
                composeRule.onNodeWithText("Publish a board").assertDoesNotExist()
                composeRule.onNodeWithText("Child device").assertDoesNotExist()
                assertTrue(child.boardSharingManager.onChildFolderSelected(folder).isFailure)
                assertTrue(child.boardSharingManager.refreshAvailablePublishedBoardsInChildFolder().isFailure)
                assertTrue(child.boardSharingManager.assignChildProfile("shared_ariel", "Ariel Shared").isFailure)
                composeRule.onNodeWithText("Import & export").performScrollTo().performClick()
                composeRule.onNodeWithText("Restore all profiles from a file").performScrollTo().assertIsDisplayed()
                val shareAllProfiles = composeRule.onNodeWithText("Share all profiles")
                shareAllProfiles.performScrollTo().performClick()
                composeRule.onNodeWithText("Save file").performClick()
                shareAllProfiles.performScrollTo().performClick()
                composeRule.onNodeWithText("Share file").performClick()
                composeRule.runOnIdle {
                    assertEquals(
                        listOf(SystemSettingsAction.SaveBackupClicked, SystemSettingsAction.ShareBackupClicked),
                        fullProfileFileActions,
                    )
                }
                composeRule.onNodeWithText("Import one profile").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithText("Export one profile").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithText("Import & export").performScrollTo().performClick()

                child.entitlement.setFamilyEntitlementActive(true)
                composeRule.waitUntil(5_000) { childVm.state.value.hasFamilyEntitlement }
                composeRule.onNodeWithText("Child device").performScrollTo().performClick()
                composeRule.onAllNodesWithText("Connect folder")[0].performScrollTo().assertIsDisplayed()

                childVm.onAction(SystemSettingsAction.ChildSharedFolderSelected(folder))
                composeRule.waitUntil(5_000) {
                    !childVm.state.value.isBusy &&
                        !childVm.state.value.childSharedFolderUri.isNullOrBlank() &&
                        childVm.state.value.availablePublishedBoardsInChildFolder.any { it.profileId == "shared_ariel" }
                }

                // Only published profile "Ariel Shared" is offered; local-only "Unpublished Local Sibling" is NOT
                composeRule.onNodeWithText("Disconnect child device").performScrollTo()
                composeRule.onNodeWithText("Unpublished Local Sibling").assertDoesNotExist()
                composeRule.onNodeWithText("Ariel Shared").performScrollTo().performClick()

                composeRule.waitUntil(5_000) {
                    childVm.state.value.childAssignedProfileId == "shared_ariel"
                }
                composeRule.onAllNodesWithText("Assigned profile: Ariel Shared")[0].performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithText("Manage setup").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithText("Disconnect child device").assertDoesNotExist()
            } finally {
                caregiverVm.viewModelScope.cancel()
                childVm.viewModelScope.cancel()
            }
        }

    @Test
    fun endToEnd_hebrewStrings_therapistImport_andIgnoresSameNameOtherProfileOrNewerBackup() =
        runBlocking {
            val sharedCloud = SharedDriveFolderInMemory()
            val treeUri = Uri.parse("content://com.google.android.apps.docs.storage/tree/FamilyBoardsHe")

            val caregiver = createDeviceStack("caregiver_he", sharedCloud, hasFamily = true)
            caregiver.roleSessionManager.unlockCaregiverMode()
            caregiver.sharedFolderBackupManager.onFolderSelectedSuspend(treeUri).getOrThrow()

            // Publish a board for a DIFFERENT profileId with the exact same display name "נועה"
            val otherSameName = UserProfile(
                profileId = "other_profile_99",
                profileName = "נועה",
                activeLanguageCode = "he",
                layout = mapOf("0" to TileLayoutState(tileId = "wrong_tile", cellIndex = 0)),
            )
            File(caregiver.filesDir, "profiles/profile_other_profile_99.json").apply {
                parentFile?.mkdirs()
                writeText(json.encodeToString(otherSameName))
            }
            File(caregiver.filesDir, "tiles/he/export_user_defined.json").apply {
                parentFile?.mkdirs()
                writeText(
                    json.encodeToString(
                        listOf(
                            TileDefinition(
                                id = "wrong_tile",
                                label = "לוח שגוי",
                                ttsText = "לוח שגוי",
                                languageCode = "he",
                            ),
                        ),
                    ),
                )
            }
            caregiver.profileRepository.reload()
            caregiver.aacRepository.reload()
            caregiver.boardSharingManager.publishBoard("other_profile_99").getOrThrow()

            // Also run a full caregiver backup to the shared folder (auto_backup_*.zip + .done.json)
            caregiver.sharedFolderBackupManager.backUpToSharedFolder().getOrThrow()

            // Child device configured in Hebrew for "assigned_noa_he"
            val child = createDeviceStack("child_he", sharedCloud, hasFamily = true)
            child.settingsRepository.updateInterfaceLanguageCode("he")
            val childInitial = UserProfile(
                profileId = "assigned_noa_he",
                profileName = "נועה",
                activeLanguageCode = "he",
                layout = mapOf("0" to TileLayoutState(tileId = "keep_he_tile", cellIndex = 0)),
            )
            File(child.filesDir, "profiles/profile_assigned_noa_he.json").apply {
                parentFile?.mkdirs()
                writeText(json.encodeToString(childInitial))
            }
            File(child.filesDir, "tiles/he/export_user_defined.json").apply {
                parentFile?.mkdirs()
                writeText(
                    json.encodeToString(
                        listOf(
                            TileDefinition(
                                id = "keep_he_tile",
                                label = "מים",
                                ttsText = "מים",
                                languageCode = "he",
                            ),
                        ),
                    ),
                )
            }
            child.profileRepository.reload()
            child.aacRepository.reload()
            child.profileRepository.switchProfile("assigned_noa_he")

            child.roleSessionManager.unlockCaregiverMode()
            child.boardSharingManager.onChildFolderSelected(treeUri).getOrThrow()
            child.boardSharingManager.assignChildProfile("assigned_noa_he", "נועה").getOrThrow()
            child.roleSessionManager.enterChildMode()

            // Neither other_profile_99 (same name "נועה") nor auto_backup_*.zip should apply!
            val ignoredOutcome = child.boardSharingManager.getLatestBoardForChild()
            assertTrue(ignoredOutcome is com.kon.myaacapp.service.backup.ChildBoardUpdateOutcome.AlreadyUpToDate)
            val heUpToDate = com.kon.myaacapp.core.locale.LocaleHelper
                .createLocalizedContext(application, "he")
                .getString(R.string.child_board_already_up_to_date)
            assertEquals(heUpToDate, (ignoredOutcome as com.kon.myaacapp.service.backup.ChildBoardUpdateOutcome.AlreadyUpToDate).message)

            // Verify Hebrew strings exist and are non-blank for setup, update available, already up to date, and failure
            val heCtx = com.kon.myaacapp.core.locale.LocaleHelper.createLocalizedContext(application, "he")
            assertTrue(heCtx.getString(R.string.board_sharing_child_setup_complete, "נועה").isNotBlank())
            assertTrue(heCtx.getString(R.string.child_board_get_latest_button).isNotBlank())
            assertTrue(heCtx.getString(R.string.child_board_update_available).isNotBlank())
            assertTrue(heCtx.getString(R.string.child_board_already_up_to_date).isNotBlank())
            assertTrue(heCtx.getString(R.string.child_board_update_failed).isNotBlank())
        }

    private suspend fun createDeviceStack(
        name: String,
        cloud: SharedDriveFolderInMemory,
        hasFamily: Boolean,
    ): DeviceStack {
        val stackRoot = File(testRootDir, name).apply { mkdirs() }
        val filesDir = File(stackRoot, "files").apply { mkdirs() }
        val cacheDir = File(stackRoot, "cache").apply { mkdirs() }
        val dataStoreFile = File(stackRoot, "${name}_prefs.preferences_pb")
        val dbName = "db_${name}_${UUID.randomUUID().toString().take(6)}"

        val isolatedContext = object : ContextWrapper(application) {
            override fun getFilesDir(): File = filesDir
            override fun getCacheDir(): File = cacheDir
            override fun getApplicationContext(): Context = this
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { dataStoreFile },
        )
        val settingsRepository = SettingsRepository(isolatedContext, dataStore)
        val database = Room.databaseBuilder(
            isolatedContext,
            AACDatabase::class.java,
            dbName,
        ).allowMainThreadQueries().build()

        val entitlement = ConfigurableFamilyEntitlementProvider(
            initialState = FamilyEntitlementState(
                tier = if (hasFamily) ProfilePlanTier.FAMILY else ProfilePlanTier.FREE,
            ),
        )
        val roleSessionManager = RoleSessionManager(initialRole = AppActorRole.CHILD)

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

        val storageClient = GatedReadOnlyAwareStorageClient(cloud)
        val sharedFolderBackupManager = SharedFolderBackupManager(
            context = isolatedContext,
            storageClient = storageClient,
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
            storageClient = storageClient,
            scopedProfilePackageService = scopedService,
            profileRepository = profileRepository,
            settingsRepository = settingsRepository,
            familyEntitlementProvider = entitlement,
            roleSessionManager = roleSessionManager,
            scope = scope,
        )

        return DeviceStack(
            filesDir = filesDir,
            dataStoreFile = dataStoreFile,
            dbName = dbName,
            scope = scope,
            database = database,
            settingsRepository = settingsRepository,
            profileRepository = profileRepository,
            aacRepository = aacRepository,
            backupService = backupService,
            entitlement = entitlement,
            storageClient = storageClient,
            roleSessionManager = roleSessionManager,
            sharedFolderBackupManager = sharedFolderBackupManager,
            boardSharingManager = boardSharingManager,
        ).also { stacks += it }
    }

    private class DeviceStack(
        val filesDir: File,
        val dataStoreFile: File,
        val dbName: String,
        val scope: CoroutineScope,
        val database: AACDatabase,
        val settingsRepository: SettingsRepository,
        val profileRepository: ProfileRepository,
        val aacRepository: AACRepository,
        val backupService: BackupService,
        val entitlement: ConfigurableFamilyEntitlementProvider,
        val storageClient: GatedReadOnlyAwareStorageClient,
        val roleSessionManager: RoleSessionManager,
        val sharedFolderBackupManager: SharedFolderBackupManager,
        val boardSharingManager: BoardSharingManager,
    )

    private class SharedDriveFolderInMemory {
        val files = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    }

    private class GatedReadOnlyAwareStorageClient(
        private val cloud: SharedDriveFolderInMemory,
    ) : SharedFolderStorageClient {
        @Volatile
        private var readPerm = false

        @Volatile
        private var writePerm = false

        @Volatile
        var onReadArchiveGate: (suspend () -> Unit)? = null

        @Volatile
        var omitFileFromNextListing: String? = null

        override suspend fun takePersistableFolderPermission(
            treeUri: Uri,
            writeRequired: Boolean,
        ): Result<String> = runCatching {
            readPerm = true
            writePerm = writeRequired
            "FamilyBoards"
        }

        override suspend fun takePersistableFolderPermission(treeUri: Uri): Result<String> =
            takePersistableFolderPermission(treeUri, writeRequired = true)

        override suspend fun hasPersistedPermission(treeUri: Uri, writeRequired: Boolean): Boolean =
            if (writeRequired) readPerm && writePerm else readPerm

        override suspend fun hasPersistedPermission(treeUri: Uri): Boolean =
            hasPersistedPermission(treeUri, writeRequired = true)

        override suspend fun getFolderDisplayName(treeUri: Uri): Result<String> =
            Result.success("FamilyBoards")

        override suspend fun refreshFolder(treeUri: Uri): Boolean = true

        override suspend fun listFiles(treeUri: Uri): Result<List<SharedFolderEntry>> = runCatching {
            if (!readPerm) throw SecurityException("No read permission")
            val omittedFile = omitFileFromNextListing
            omitFileFromNextListing = null
            cloud.files.filterKeys { it != omittedFile }.map { (name, bytes) ->
                SharedFolderEntry(
                    documentId = name,
                    documentUri = Uri.parse("content://com.google.android.apps.docs.storage/doc/$name"),
                    displayName = name,
                    mimeType = if (name.endsWith(".zip")) "application/zip" else "application/json",
                    sizeBytes = bytes.size.toLong(),
                    lastModifiedEpochMs = 1_000L,
                )
            }
        }

        override suspend fun writeTextFile(
            treeUri: Uri,
            fileName: String,
            mimeType: String,
            content: String,
        ): Result<SharedFolderEntry> = runCatching {
            if (!writePerm) throw SecurityException("Read-only permission")
            val bytes = content.toByteArray(Charsets.UTF_8)
            cloud.files[fileName] = bytes
            SharedFolderEntry(fileName, treeUri, fileName, mimeType, bytes.size.toLong(), 1_000L)
        }

        override suspend fun readTextFile(treeUri: Uri, fileName: String): Result<String> = runCatching {
            if (!readPerm) throw SecurityException("No read permission")
            String(cloud.files[fileName] ?: throw IOException("Missing $fileName"), Charsets.UTF_8)
        }

        override suspend fun writeFileFromLocal(
            treeUri: Uri,
            fileName: String,
            mimeType: String,
            sourceFile: File,
        ): Result<SharedFolderEntry> = runCatching {
            if (!writePerm) throw SecurityException("Read-only permission")
            val bytes = sourceFile.readBytes()
            cloud.files[fileName] = bytes
            SharedFolderEntry(fileName, treeUri, fileName, mimeType, bytes.size.toLong(), 1_000L)
        }

        override suspend fun readFileToLocal(
            treeUri: Uri,
            fileName: String,
            destinationFile: File,
        ): Result<Unit> = runCatching {
            if (!readPerm) throw SecurityException("No read permission")
            if (fileName.startsWith(BoardPublicationRecord.ARCHIVE_PREFIX)) {
                onReadArchiveGate?.invoke()
            }
            val bytes = cloud.files[fileName] ?: throw IOException("Missing $fileName")
            destinationFile.parentFile?.mkdirs()
            destinationFile.writeBytes(bytes)
        }

        override suspend fun deleteFile(treeUri: Uri, fileName: String): Result<Boolean> = runCatching {
            if (!writePerm) throw SecurityException("Read-only permission")
            cloud.files.remove(fileName) != null
        }
    }

    private fun createPngBytes(color: Int): ByteArray {
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        return ByteArrayOutputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }
    }

    private fun createWavBytes(seedByte: Int): ByteArray {
        val pcmSamples = ByteArray(160) { idx -> ((idx + seedByte) and 0xFF).toByte() }
        val totalDataLen = pcmSamples.size + 36
        return ByteBuffer.allocate(44 + pcmSamples.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(totalDataLen)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(8000)
            putInt(16000)
            putShort(2)
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcmSamples.size)
            put(pcmSamples)
        }.array()
    }
}
