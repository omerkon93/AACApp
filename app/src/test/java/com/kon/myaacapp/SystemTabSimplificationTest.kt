package com.kon.myaacapp

import android.content.Context
import android.content.res.AssetManager
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.kon.myaacapp.data.local.AACDatabase
import com.kon.myaacapp.data.local.dao.AACTileDao
import com.kon.myaacapp.data.local.entity.AACTile
import com.kon.myaacapp.data.repository.AACRepository
import com.kon.myaacapp.data.repository.ProfileRepository
import com.kon.myaacapp.data.repository.SettingsRepository
import com.kon.myaacapp.domain.entitlement.ConfigurableFamilyEntitlementProvider
import com.kon.myaacapp.domain.entitlement.FamilyEntitlementState
import com.kon.myaacapp.domain.entitlement.ProfilePlanTier
import com.kon.myaacapp.domain.model.ProfileCreationMode
import com.kon.myaacapp.domain.model.TileDefinition
import com.kon.myaacapp.domain.model.TileLayoutState
import com.kon.myaacapp.domain.model.TileType
import com.kon.myaacapp.domain.model.UserProfile
import com.kon.myaacapp.domain.role.AppActorRole
import com.kon.myaacapp.domain.role.RoleSessionManager
import com.kon.myaacapp.service.backup.AutomaticBackupManager
import com.kon.myaacapp.service.backup.AutomaticBackupOutcome
import com.kon.myaacapp.service.backup.AutomaticBackupRunResult
import com.kon.myaacapp.service.backup.BackupService
import com.kon.myaacapp.service.backup.BoardSharingManager
import com.kon.myaacapp.service.backup.ScopedProfilePackageService
import com.kon.myaacapp.service.backup.SharedFolderBackupManager
import com.kon.myaacapp.service.backup.SharedFolderEntry
import com.kon.myaacapp.service.backup.SharedFolderStorageClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.anyInt
import org.mockito.Mockito.anyString
import org.mockito.Mockito.mock
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.whenever
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SystemTabSimplificationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    @Test
    fun savedEditsTriggerLocalBackupsWithoutOptIn_evenWhenLegacySwitchWasOff() = runBlocking {
        val cloud = InMemoryCloudFolder()
        val dataStore = InMemoryPrefsDataStore()
        val stack = createTestStack(
            name = "legacy_switch_off",
            cloud = cloud,
            dataStore = dataStore,
            hasFamily = true,
            legacySwitchInitialValue = false,
            editDebounceMs = 60L,
            startupReadyInitially = true,
        )
        try {
            assertFalse(stack.settingsRepository.automaticBackupsEnabledFlow.first())
            assertTrue(stack.autoBackupManager.shouldRunScheduledBackup())
            assertTrue(stack.autoBackupManager.state.value.isEnabled)

            // 1. Tile edit with custom image and recording triggers backup #1
            val imgFile = File(stack.filesDir, "images/apple.png").apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(1, 2, 3, 4))
            }
            val recFile = File(stack.filesDir, "audio_tiles/he/apple.wav").apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(5, 6, 7, 8))
            }
            stack.aacRepository.insertTile(
                tile = AACTile(
                    id = "custom_apple",
                    label = "Apple",
                    ttsText = "Apple",
                    imageUri = imgFile.absolutePath,
                    audioUri = recFile.absolutePath,
                    isCategory = false,
                    cellIndex = 0,
                    languageCode = "he",
                ),
                isCustomAudio = true,
            )
            awaitSnapshotCount(stack.autoBackupManager, expected = 1)

            // 2. Layout change triggers backup #2
            stack.settingsRepository.updateGridColumns(5)
            awaitSnapshotCount(stack.autoBackupManager, expected = 2)

            // 3. Profile creation triggers backup #3
            val created = stack.profileRepository.createProfile(
                name = "Child Two",
                creationMode = ProfileCreationMode.DEFAULT_TEMPLATE,
            )
            assertNotNull(created)
            awaitSnapshotCount(stack.autoBackupManager, expected = 3)

            // 4. Therapist profile import triggers backup #4 and prunes to latest 3 copies
            val therapistZip = buildTherapistZip(
                profileId = "imported_therapist_p",
                profileName = "Therapist Board",
                tileId = "tile_therapist",
                tileLabel = "Banana",
            )
            stack.boardSharingManager.importTherapistProfileFromStream(
                inputStream = therapistZip.inputStream(),
                fileNameHint = therapistZip.name,
            ).getOrThrow()

            withTimeout(5_000) {
                while (
                    stack.settingsRepository.automaticBackupPendingFlow.first() ||
                    stack.autoBackupManager.isOperationRunning()
                ) {
                    delay(25)
                }
            }
            val snapshots = stack.autoBackupManager.getSnapshots()
            assertEquals("Latest 3 local copies must be kept", 3, snapshots.size)
            assertTrue(snapshots.all { it.file.exists() && it.sizeBytes > 0L })
        } finally {
            stack.scope.cancel()
        }
    }

    @Test
    fun rapidEditsAreGroupedIntoSingleBackup_andNeverPublishOrUploadToSharedFolder() = runBlocking {
        val cloud = InMemoryCloudFolder()
        val dataStore = InMemoryPrefsDataStore()
        val stack = createTestStack(
            name = "rapid_edits_grouped",
            cloud = cloud,
            dataStore = dataStore,
            hasFamily = true,
            editDebounceMs = 250L,
            startupReadyInitially = true,
        )
        try {
            val folderUri = mockTreeUri("content://com.google.android.apps.docs.storage/tree/FamilyFolder")
            stack.sharedFolderBackupManager.onFolderSelectedSuspend(folderUri).getOrThrow()
            val filesAfterFolderConnect = cloud.files.keys.toSet()

            // Fire 5 rapid edits well within the 250ms debounce window
            stack.settingsRepository.updateGridColumns(4)
            stack.settingsRepository.updateGridRows(4)
            stack.settingsRepository.updateShowSentenceBar(false)
            stack.aacRepository.insertTile(
                AACTile(
                    id = "rapid_tile_1",
                    label = "Water",
                    ttsText = "Water",
                    isCategory = false,
                    cellIndex = 0,
                    languageCode = "he",
                ),
            )
            stack.aacRepository.updateTileVisibility(
                tileId = "rapid_tile_1",
                parentId = null,
                isHidden = true,
            )

            awaitSnapshotCount(stack.autoBackupManager, expected = 1)
            withTimeout(5_000) {
                while (stack.settingsRepository.automaticBackupPendingFlow.first()) {
                    delay(25)
                }
            }

            // Wait an extra beat to make sure no second snapshot is produced
            delay(350)
            assertEquals("Rapid edits must be grouped into exactly 1 local snapshot", 1, stack.autoBackupManager.getSnapshots().size)
            assertEquals(
                "Saved edits and automatic backups must never write new files to the shared folder",
                filesAfterFolderConnect,
                cloud.files.keys.toSet(),
            )
            assertTrue(
                "No backup archives or board publication records may exist in the shared folder",
                cloud.files.keys.none {
                    it.endsWith(".zip") ||
                        it.endsWith(SharedFolderBackupManager.MARKER_SUFFIX) ||
                        it.startsWith("published_board_")
                },
            )
        } finally {
            stack.scope.cancel()
        }
    }

    @Test
    fun ordinaryBoardUsage_clickCounts_profileSwitching_andStartup_createNoBackups() = runBlocking {
        val cloud = InMemoryCloudFolder()
        val dataStore = InMemoryPrefsDataStore()
        val stack = createTestStack(
            name = "ordinary_usage_no_backup",
            cloud = cloud,
            dataStore = dataStore,
            hasFamily = true,
            editDebounceMs = 60L,
            startupReadyInitially = false,
        )
        try {
            // Seed a second profile and a tile on disk before startup finishes (simulating existing app data)
            val secondProfile = UserProfile(
                profileId = "second_p",
                profileName = "Second",
                activeLanguageCode = "he",
                layout = mapOf("0" to TileLayoutState(tileId = "speak_tile", cellIndex = 0)),
            )
            File(stack.filesDir, "profiles/profile_second_p.json").apply {
                parentFile?.mkdirs()
                writeText(json.encodeToString(secondProfile))
            }
            File(stack.filesDir, "tiles/he/export_user_defined.json").apply {
                parentFile?.mkdirs()
                writeText(
                    json.encodeToString(
                        listOf(
                            TileDefinition(
                                id = "speak_tile",
                                label = "More",
                                ttsText = "More",
                                languageCode = "he",
                            ),
                        ),
                    ),
                )
            }

            // Startup reloads + markStartupReady -> must NOT trigger any backup
            stack.profileRepository.reload()
            stack.aacRepository.reload()
            stack.autoBackupManager.markStartupReady()

            // Ordinary board use: switching active profile and recording tile click statistics
            stack.profileRepository.switchProfile("second_p")
            repeat(5) {
                stack.aacRepository.incrementClickCount("speak_tile", null)
            }

            delay(250)
            assertFalse(stack.settingsRepository.automaticBackupPendingFlow.first())
            assertTrue(
                "Opening app, switching profiles, and recording usage stats must not create backups",
                stack.autoBackupManager.getSnapshots().isEmpty(),
            )
        } finally {
            stack.scope.cancel()
        }
    }

    @Test
    fun pendingBackupWork_survivesAppRestart_andFlushesAfterStartupReady() = runBlocking {
        val cloud = InMemoryCloudFolder()
        val sharedDataStore = InMemoryPrefsDataStore()
        val sharedFilesDir = tempFolder.newFolder("restart_survival_files")
        val sharedCacheDir = tempFolder.newFolder("restart_survival_cache")

        // First app session: long debounce so process terminates while backup work is pending
        val session1 = createTestStack(
            name = "restart_s1",
            cloud = cloud,
            dataStore = sharedDataStore,
            explicitFilesDir = sharedFilesDir,
            explicitCacheDir = sharedCacheDir,
            hasFamily = true,
            editDebounceMs = 60_000L,
            startupReadyInitially = true,
        )
        session1.settingsRepository.updateGridColumns(6)
        assertTrue(session1.settingsRepository.automaticBackupPendingFlow.first())
        assertTrue(session1.autoBackupManager.getSnapshots().isEmpty())

        // Simulate app termination before debounce fires
        session1.scope.cancel()

        // Second app session on the same filesDir and DataStore
        val session2 = createTestStack(
            name = "restart_s2",
            cloud = cloud,
            dataStore = sharedDataStore,
            explicitFilesDir = sharedFilesDir,
            explicitCacheDir = sharedCacheDir,
            hasFamily = true,
            editDebounceMs = 60L,
            startupReadyInitially = false,
        )
        try {
            // Before markStartupReady, pending work stays queued without running against half-initialized state
            delay(120)
            assertTrue(session2.autoBackupManager.getSnapshots().isEmpty())
            assertTrue(session2.settingsRepository.automaticBackupPendingFlow.first())

            // Once startup completes, pending backup flushes automatically
            session2.autoBackupManager.markStartupReady()
            awaitSnapshotCount(session2.autoBackupManager, expected = 1)
            withTimeout(5_000) {
                while (session2.settingsRepository.automaticBackupPendingFlow.first()) {
                    delay(25)
                }
            }
            assertEquals(1, session2.autoBackupManager.getSnapshots().size)
            assertFalse(session2.settingsRepository.automaticBackupPendingFlow.first())
        } finally {
            session2.scope.cancel()
        }
    }

    @Test
    fun failedBackup_preservesExistingRecoveryCopies_andRetainsPendingFlag() = runBlocking {
        val cloud = InMemoryCloudFolder()
        val dataStore = InMemoryPrefsDataStore()
        val failExport = AtomicBoolean(false)
        val stack = createTestStack(
            name = "failed_backup_preserves",
            cloud = cloud,
            dataStore = dataStore,
            hasFamily = true,
            editDebounceMs = 60L,
            startupReadyInitially = true,
            failExportFlag = failExport,
        )
        try {
            // Create 2 valid recovery copies first
            stack.settingsRepository.updateGridColumns(4)
            awaitSnapshotCount(stack.autoBackupManager, expected = 1)

            stack.settingsRepository.updateGridColumns(5)
            awaitSnapshotCount(stack.autoBackupManager, expected = 2)
            withTimeout(5_000) {
                while (stack.settingsRepository.automaticBackupPendingFlow.first()) {
                    delay(25)
                }
            }
            val preservedNames = stack.autoBackupManager.getSnapshots().map { it.fileName }
            assertEquals(2, preservedNames.size)

            // Inject export failure and make a 3rd edit
            failExport.set(true)
            stack.settingsRepository.updateGridColumns(6)

            withTimeout(5_000) {
                while (stack.autoBackupManager.state.value.lastOperationOutcome != AutomaticBackupOutcome.FAILED) {
                    delay(25)
                }
            }

            // Existing recovery copies must remain intact and pending work must stay armed
            val afterFailure = stack.autoBackupManager.getSnapshots()
            assertEquals(preservedNames, afterFailure.map { it.fileName })
            assertTrue(afterFailure.all { it.file.exists() && it.sizeBytes > 0L })
            assertTrue(stack.settingsRepository.automaticBackupPendingFlow.first())

            // Recovering from failure flushes cleanly on next trigger
            failExport.set(false)
            val recoveryRun = stack.autoBackupManager.runBackup().getOrThrow()
            assertTrue(recoveryRun.createdNewSnapshot)
            assertEquals(3, stack.autoBackupManager.getSnapshots().size)
            assertFalse(stack.settingsRepository.automaticBackupPendingFlow.first())
        } finally {
            stack.scope.cancel()
        }
    }

    @Test
    fun sharedFolderBoardSharing_tracksPublicationSummary_andOffersOnlyPublishedBoardsToChildPreservingAssignment() =
        runBlocking {
            val cloud = InMemoryCloudFolder()
            val folderUri = mockTreeUri("content://com.google.android.apps.docs.storage/tree/SharedBoardsOnly")

            val caregiverDs = InMemoryPrefsDataStore()
            val caregiver = createTestStack(
                name = "caregiver_pub",
                cloud = cloud,
                dataStore = caregiverDs,
                hasFamily = true,
                editDebounceMs = 60L,
                startupReadyInitially = true,
            )
            val childDs = InMemoryPrefsDataStore()
            val child = createTestStack(
                name = "child_sub",
                cloud = cloud,
                dataStore = childDs,
                hasFamily = false,
                editDebounceMs = 60L,
                startupReadyInitially = true,
            )

            try {
                caregiver.sharedFolderBackupManager.onFolderSelectedSuspend(folderUri).getOrThrow()
                val publishedChild = UserProfile(
                    profileId = "published_maya_id",
                    profileName = "Maya Published",
                    activeLanguageCode = "he",
                    layout = mapOf("0" to TileLayoutState(tileId = "maya_tile", cellIndex = 0)),
                )
                File(caregiver.filesDir, "profiles/profile_published_maya_id.json").apply {
                    parentFile?.mkdirs()
                    writeText(json.encodeToString(publishedChild))
                }
                caregiver.profileRepository.reload()

                val record = caregiver.boardSharingManager.publishBoard("published_maya_id").getOrThrow()
                val summary = caregiver.boardSharingManager.caregiverState.value.publishedBoardsByProfile["published_maya_id"]
                assertNotNull("Caregiver state must expose most recent publication summary", summary)
                assertEquals(1L, summary!!.revision)
                assertEquals(record.publishedAtEpochMs, summary.publishedAtEpochMs)

                // Child device has local-only profiles AND a pre-existing assignment before connecting folder
                val localOnlySibling = UserProfile(
                    profileId = "local_only_sibling",
                    profileName = "Local Unshared Sibling",
                    activeLanguageCode = "he",
                )
                File(child.filesDir, "profiles/profile_local_only_sibling.json").apply {
                    parentFile?.mkdirs()
                    writeText(json.encodeToString(localOnlySibling))
                }
                child.profileRepository.reload()
                child.boardSharingManager.assignChildProfile("existing_assigned_id", "Existing Assigned").getOrThrow()

                // Connect shared folder on child device -> must preserve existing assignment and list ONLY published boards!
                val folderDisplayName = child.boardSharingManager.onChildFolderSelected(folderUri).getOrThrow()
                assertEquals("SharedBoards", folderDisplayName)
                withTimeout(5_000) {
                    while (child.boardSharingManager.caregiverState.value.availablePublishedBoardsInChildFolder.isEmpty()) {
                        delay(25)
                    }
                }
                assertEquals(
                    listOf("published_maya_id"),
                    child.boardSharingManager.caregiverState.value.availablePublishedBoardsInChildFolder.map { it.profileId },
                )
                assertEquals("existing_assigned_id", child.settingsRepository.childAssignedProfileIdFlow.first())
                assertEquals("Existing Assigned", child.settingsRepository.childAssignedProfileNameFlow.first())
            } finally {
                caregiver.scope.cancel()
                child.scope.cancel()
            }
        }

    private suspend fun awaitSnapshotCount(manager: AutomaticBackupManager, expected: Int) {
        withTimeout(5_000) {
            while (manager.getSnapshots().size < expected || manager.isOperationRunning()) {
                delay(25)
            }
        }
    }

    private fun buildTherapistZip(
        profileId: String,
        profileName: String,
        tileId: String,
        tileLabel: String,
    ): File {
        val out = tempFolder.newFile("therapist_${profileId}_${System.nanoTime()}.zip")
        val profile = UserProfile(
            profileId = profileId,
            profileName = profileName,
            activeLanguageCode = "he",
            layout = mapOf("0" to TileLayoutState(tileId = tileId, cellIndex = 0)),
        )
        val tile = TileDefinition(
            id = tileId,
            label = tileLabel,
            ttsText = tileLabel,
            languageCode = "he",
            type = TileType.BASIC,
        )
        ZipOutputStream(FileOutputStream(out)).use { zos ->
            zos.putNextEntry(ZipEntry("profiles/profile_$profileId.json"))
            zos.write(json.encodeToString(profile).toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("tiles/he/export_user_defined.json"))
            zos.write(json.encodeToString(listOf(tile)).toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        return out
    }

    private suspend fun createTestStack(
        name: String,
        cloud: InMemoryCloudFolder,
        dataStore: InMemoryPrefsDataStore,
        explicitFilesDir: File? = null,
        explicitCacheDir: File? = null,
        hasFamily: Boolean,
        legacySwitchInitialValue: Boolean? = null,
        editDebounceMs: Long,
        startupReadyInitially: Boolean,
        failExportFlag: AtomicBoolean? = null,
    ): SimplificationStack {
        val filesDir = explicitFilesDir ?: tempFolder.newFolder("${name}_files")
        val cacheDir = explicitCacheDir ?: tempFolder.newFolder("${name}_cache")
        val context = mock(Context::class.java)
        val assetManager = mock(AssetManager::class.java)
        whenever(context.filesDir).thenReturn(filesDir)
        whenever(context.cacheDir).thenReturn(cacheDir)
        whenever(context.applicationContext).thenReturn(context)
        whenever(context.assets).thenReturn(assetManager)
        whenever(context.getString(anyInt())).thenReturn("Status message")

        val assetBytes = listOf(
            File("src/main/assets/initial_data.zip"),
            File("app/src/main/assets/initial_data.zip"),
        ).first { it.isFile }.readBytes()
        doAnswer { ByteArrayInputStream(assetBytes) }.whenever(assetManager).open(anyString())

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val settingsRepository = SettingsRepository(context, dataStore)
        if (legacySwitchInitialValue != null) {
            settingsRepository.updateAutomaticBackupsEnabled(legacySwitchInitialValue)
        }

        val entitlement = ConfigurableFamilyEntitlementProvider(
            initialState = FamilyEntitlementState(
                tier = if (hasFamily) ProfilePlanTier.FAMILY else ProfilePlanTier.FREE,
            ),
        )
        val roleSessionManager = RoleSessionManager(initialRole = AppActorRole.CAREGIVER)

        val dao = mock(AACTileDao::class.java)
        whenever(dao.getAllTilesSync()).thenReturn(emptyList())
        val database = mock(AACDatabase::class.java)
        whenever(database.aacTileDao()).thenReturn(dao)

        val profileRepository = ProfileRepository(
            context = context,
            settingsRepository = settingsRepository,
            scope = scope,
            familyEntitlementProvider = entitlement,
        ).also { it.reload() }

        val aacRepository = AACRepository(
            aacTileDao = dao,
            context = context,
            profileRepository = profileRepository,
            settingsRepository = settingsRepository,
        ).also { it.reload() }

        val backupService = BackupService(
            context = context,
            repository = aacRepository,
            database = database,
            settingsRepository = settingsRepository,
        )

        val autoBackupManager = object : AutomaticBackupManager(
            context = context,
            backupService = backupService,
            profileRepository = profileRepository,
            aacRepository = aacRepository,
            settingsRepository = settingsRepository,
            scope = scope,
            familyEntitlementProvider = entitlement,
            editDebounceMs = editDebounceMs,
            startupReadyInitially = startupReadyInitially,
        ) {
            override suspend fun runBackup(simulateFailure: Boolean): Result<AutomaticBackupRunResult> {
                return super.runBackup(simulateFailure || (failExportFlag?.get() == true))
            }
        }

        val scopedService = ScopedProfilePackageService(
            context = context,
            profileRepository = profileRepository,
            aacRepository = aacRepository,
            database = database,
            ioDispatcher = Dispatchers.IO,
        )

        profileRepository.setBoardContentChangedListener { autoBackupManager.onContentChanged() }
        aacRepository.setBoardContentChangedListener { autoBackupManager.onContentChanged() }
        settingsRepository.setBoardContentChangedListener { autoBackupManager.onContentChanged() }
        scopedService.setBoardContentChangedListener { autoBackupManager.onContentChanged() }

        val storageClient = CloudStorageClientFake(cloud)
        val uriParser: (String) -> Uri = { raw -> mockTreeUri(raw) }

        val sharedFolderBackupManager = SharedFolderBackupManager(
            context = context,
            storageClient = storageClient,
            automaticBackupManager = autoBackupManager,
            settingsRepository = settingsRepository,
            scope = scope,
            familyEntitlementProvider = entitlement,
            roleSessionManager = roleSessionManager,
            ioDispatcher = Dispatchers.IO,
            uriParser = uriParser,
        )

        val boardSharingManager = BoardSharingManager(
            context = context,
            storageClient = storageClient,
            scopedProfilePackageService = scopedService,
            profileRepository = profileRepository,
            settingsRepository = settingsRepository,
            familyEntitlementProvider = entitlement,
            roleSessionManager = roleSessionManager,
            scope = scope,
            ioDispatcher = Dispatchers.IO,
            uriParser = uriParser,
        )

        return SimplificationStack(
            filesDir = filesDir,
            scope = scope,
            settingsRepository = settingsRepository,
            profileRepository = profileRepository,
            aacRepository = aacRepository,
            autoBackupManager = autoBackupManager,
            sharedFolderBackupManager = sharedFolderBackupManager,
            boardSharingManager = boardSharingManager,
        )
    }

    private class SimplificationStack(
        val filesDir: File,
        val scope: CoroutineScope,
        val settingsRepository: SettingsRepository,
        val profileRepository: ProfileRepository,
        val aacRepository: AACRepository,
        val autoBackupManager: AutomaticBackupManager,
        val sharedFolderBackupManager: SharedFolderBackupManager,
        val boardSharingManager: BoardSharingManager,
    )

    private class InMemoryCloudFolder {
        val files = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    }

    private class CloudStorageClientFake(
        private val cloud: InMemoryCloudFolder,
    ) : SharedFolderStorageClient {
        @Volatile
        private var readGranted = false

        @Volatile
        private var writeGranted = false

        override suspend fun takePersistableFolderPermission(
            treeUri: Uri,
            writeRequired: Boolean,
        ): Result<String> = runCatching {
            readGranted = true
            writeGranted = writeRequired
            "SharedBoards"
        }

        override suspend fun takePersistableFolderPermission(treeUri: Uri): Result<String> =
            takePersistableFolderPermission(treeUri, writeRequired = true)

        override suspend fun hasPersistedPermission(treeUri: Uri, writeRequired: Boolean): Boolean =
            if (writeRequired) readGranted && writeGranted else readGranted

        override suspend fun hasPersistedPermission(treeUri: Uri): Boolean =
            hasPersistedPermission(treeUri, writeRequired = true)

        override suspend fun getFolderDisplayName(treeUri: Uri): Result<String> =
            Result.success("SharedBoards")

        override suspend fun refreshFolder(treeUri: Uri): Boolean = true

        override suspend fun listFiles(treeUri: Uri): Result<List<SharedFolderEntry>> = runCatching {
            if (!readGranted) throw SecurityException("No read permission")
            cloud.files.map { (name, bytes) ->
                SharedFolderEntry(
                    documentId = "doc_$name",
                    documentUri = mock(Uri::class.java),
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
            if (!writeGranted) throw SecurityException("Read-only access")
            val bytes = content.toByteArray(Charsets.UTF_8)
            cloud.files[fileName] = bytes
            SharedFolderEntry("doc_$fileName", mock(Uri::class.java), fileName, mimeType, bytes.size.toLong(), 1_000L)
        }

        override suspend fun readTextFile(treeUri: Uri, fileName: String): Result<String> = runCatching {
            if (!readGranted) throw SecurityException("No read permission")
            val bytes = cloud.files[fileName] ?: throw IOException("Missing $fileName")
            String(bytes, Charsets.UTF_8)
        }

        override suspend fun writeFileFromLocal(
            treeUri: Uri,
            fileName: String,
            mimeType: String,
            sourceFile: File,
        ): Result<SharedFolderEntry> = runCatching {
            if (!writeGranted) throw SecurityException("Read-only access")
            val bytes = sourceFile.readBytes()
            cloud.files[fileName] = bytes
            SharedFolderEntry("doc_$fileName", mock(Uri::class.java), fileName, mimeType, bytes.size.toLong(), 1_000L)
        }

        override suspend fun readFileToLocal(
            treeUri: Uri,
            fileName: String,
            destinationFile: File,
        ): Result<Unit> = runCatching {
            if (!readGranted) throw SecurityException("No read permission")
            val bytes = cloud.files[fileName] ?: throw IOException("Missing $fileName")
            destinationFile.parentFile?.mkdirs()
            destinationFile.writeBytes(bytes)
        }

        override suspend fun deleteFile(treeUri: Uri, fileName: String): Result<Boolean> = runCatching {
            if (!writeGranted) throw SecurityException("Read-only access")
            cloud.files.remove(fileName) != null
        }
    }

    private fun mockTreeUri(raw: String): Uri {
        val uri = mock(Uri::class.java)
        whenever(uri.toString()).thenReturn(raw)
        whenever(uri.authority).thenReturn("com.google.android.apps.docs.storage")
        return uri
    }

    private class InMemoryPrefsDataStore(
        initial: Preferences = emptyPreferences(),
    ) : DataStore<Preferences> {
        private val mutex = Mutex()
        private val state = MutableStateFlow(initial)
        override val data: Flow<Preferences> = state

        override suspend fun updateData(
            transform: suspend (t: Preferences) -> Preferences,
        ): Preferences = mutex.withLock {
            val updated = transform(state.value)
            state.value = updated
            updated
        }
    }
}
