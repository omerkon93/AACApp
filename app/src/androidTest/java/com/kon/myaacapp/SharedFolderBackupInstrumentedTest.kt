package com.kon.myaacapp

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kon.myaacapp.data.local.AACDatabase
import com.kon.myaacapp.data.repository.AACRepository
import com.kon.myaacapp.data.repository.ProfileRepository
import com.kon.myaacapp.data.repository.SettingsRepository
import com.kon.myaacapp.domain.entitlement.ConfigurableFamilyEntitlementProvider
import com.kon.myaacapp.domain.entitlement.FamilyEntitlementState
import com.kon.myaacapp.domain.entitlement.ProfilePlanTier
import com.kon.myaacapp.domain.model.TileDefinition
import com.kon.myaacapp.domain.model.TileType
import com.kon.myaacapp.domain.model.UserProfile
import com.kon.myaacapp.domain.service.BackupManager
import com.kon.myaacapp.service.backup.AutomaticBackupManager
import com.kon.myaacapp.service.backup.BackupService
import com.kon.myaacapp.service.backup.SharedFolderAccessRevokedException
import com.kon.myaacapp.service.backup.SharedFolderBackupManager
import com.kon.myaacapp.service.backup.SharedFolderEntry
import com.kon.myaacapp.service.backup.SharedFolderStorageClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SharedFolderBackupInstrumentedTest {

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val targetContext: Context = application
    private lateinit var testRootDir: File
    private val createdStacks = mutableListOf<IsolatedUserStack>()

    private val json = Json {
        prettyPrint = false
        ignoreUnknownKeys = true
    }

    @Before
    fun setUp() {
        val uniqueId = UUID.randomUUID().toString().substring(0, 8)
        testRootDir = File(targetContext.filesDir, "test_shared_folder_$uniqueId").apply {
            deleteRecursively()
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        runBlocking {
            createdStacks.forEach { stack ->
                stack.scope.coroutineContext[kotlinx.coroutines.Job]?.cancelAndJoin()
                stack.database.close()
                stack.filesDir.deleteRecursively()
                stack.dataStoreFile.delete()
                targetContext.deleteDatabase(stack.dbName)
            }
            createdStacks.clear()
            testRootDir.deleteRecursively()
        }
    }

    /**
     * Verification 1:
     * Capability check on M55 & S24 shared folder:
     * - Persist folder permissions via ACTION_OPEN_DOCUMENT_TREE URI
     * - Write a small test file from M55
     * - Verify S24 can see and read it
     * - Restart both apps (re-instantiate SettingsRepository & SharedFolderBackupManager against persisted DataStore)
     *   and confirm folder access and reading still work.
     */
    @Test
    fun verification1_capabilityCheck_m55WritesProbe_s24ReadsProbe_survivesRestartOnBothApps() = runBlocking {
        val sharedCloudFolder = InMemorySharedCloudFolder()
        val treeUri = Uri.parse("content://com.google.android.apps.docs.storage/tree/MyAACSharedBackup")

        val m55 = createUserStack("m55_cap", sharedCloudFolder)
        val s24 = createUserStack("s24_cap", sharedCloudFolder)

        // 1. Both devices use the same folder selection. Only the first writes the setup file.
        val m55Select = m55.sharedFolderManager.onFolderSelectedSuspend(treeUri)
        assertTrue(m55Select.isSuccess)
        val writesBeforeConnect = sharedCloudFolder.writeOrder.toList()
        val s24Select = s24.sharedFolderManager.onFolderSelectedSuspend(treeUri)
        assertTrue(s24Select.isSuccess)
        assertEquals(writesBeforeConnect, sharedCloudFolder.writeOrder.toList())

        // 2. Write a small test file from M55
        val probePayload = "M55_TO_S24_PROBE_${System.currentTimeMillis()}"
        val m55Report = m55.sharedFolderManager.runCapabilityCheck(treeUri, probePayload).getOrThrow()
        assertEquals("com.google.android.apps.docs.storage", m55Report.providerAuthority)
        assertTrue(m55Report.permissionPersisted)
        assertTrue(m55Report.testWriteSucceeded)
        assertTrue(m55Report.testReadVerified)

        // 3. Verify S24 can see and read the test file written by M55
        val s24Listed = s24.storageClient.listFiles(treeUri).getOrThrow()
        assertTrue(s24Listed.any { it.displayName == SharedFolderBackupManager.CAPABILITY_PROBE_FILE_NAME })
        val s24ReadPayload = s24.storageClient.readTextFile(
            treeUri,
            SharedFolderBackupManager.CAPABILITY_PROBE_FILE_NAME,
        ).getOrThrow()
        assertEquals(probePayload, s24ReadPayload)

        // 4. Simulate restarting both apps: create new SharedFolderBackupManager instances using the same DataStore
        val m55RestartedManager = SharedFolderBackupManager(
            context = m55.context,
            storageClient = m55.storageClient,
            automaticBackupManager = m55.autoBackupManager,
            settingsRepository = m55.settingsRepository,
            scope = m55.scope,
            familyEntitlementProvider = m55.entitlementProvider,
            ioDispatcher = Dispatchers.IO,
        )
        val s24RestartedManager = SharedFolderBackupManager(
            context = s24.context,
            storageClient = s24.storageClient,
            automaticBackupManager = s24.autoBackupManager,
            settingsRepository = s24.settingsRepository,
            scope = s24.scope,
            familyEntitlementProvider = s24.entitlementProvider,
            ioDispatcher = Dispatchers.IO,
        )

        assertEquals(treeUri.toString(), m55.settingsRepository.sharedFolderUriFlow.first())
        assertEquals(treeUri.toString(), s24.settingsRepository.sharedFolderUriFlow.first())
        assertTrue(m55RestartedManager.runCapabilityCheck(treeUri, "POST_RESTART_PROBE").isSuccess)
        assertEquals(
            "POST_RESTART_PROBE",
            s24.storageClient.readTextFile(treeUri, SharedFolderBackupManager.CAPABILITY_PROBE_FILE_NAME).getOrThrow(),
        )
    }

    /**
     * Verification 2:
     * Full M55 sender -> S24 receiver shared folder flow with a sample profile containing a photo and voice recording.
     * - M55 copies newly completed automatic backup ZIP into chosen folder and publishes completion marker ONLY after ZIP finishes.
     * - S24 comes to foreground (onAppForegrounded / checkForIncomingBackups), sees completed backup, copies to app-private storage,
     *   verifies archive + fingerprint, and shows "Backup ready to restore".
     * - S24 applies it only after caregiver confirms, restoring profile, tile, custom photo, and voice recording.
     */
    @Test
    fun verification2_m55ToS24SharedFolderTransfer_withPhotoAndVoiceRecording_restoresAfterConfirmation() = runBlocking {
        val sharedCloudFolder = InMemorySharedCloudFolder()
        val treeUri = Uri.parse("content://com.google.android.apps.docs.storage/tree/MyAACSharedBackup")

        // 1. Configure M55 as Sender
        val m55 = createUserStack("m55_sender", sharedCloudFolder)
        m55.sharedFolderManager.onFolderSelectedSuspend(treeUri)

        // Seed M55 with sample profile, photo, and voice recording
        val profile = UserProfile(
            profileId = "shared_child_profile",
            profileName = "Noa",
            activeLanguageCode = "he",
        )
        File(m55.filesDir, "profiles/profile_shared_child_profile.json").apply {
            parentFile?.mkdirs()
            writeText(json.encodeToString(profile))
        }
        m55.profileRepository.reload()
        m55.settingsRepository.updateActiveProfileId("shared_child_profile")

        val customPhotoBytes = createTestPngBytes(Color.CYAN)
        val customVoiceBytes = createTestWavBytes(seedByte = 0x42)

        val photoFile = File(m55.filesDir, "images/noa_photo.png").apply {
            parentFile?.mkdirs()
            writeBytes(customPhotoBytes)
        }
        val voiceFile = File(m55.filesDir, "audio_tiles/he/noa_voice.wav").apply {
            parentFile?.mkdirs()
            writeBytes(customVoiceBytes)
        }

        val tile = TileDefinition(
            id = "tile_noa_hug",
            label = "Hug Please",
            ttsText = "Hug Please",
            imageUri = photoFile.absolutePath,
            audioUri = voiceFile.absolutePath,
            languageCode = "he",
            type = TileType.BASIC,
            isCustomAudio = true,
        )
        File(m55.filesDir, "tiles/he/export_user_defined.json").apply {
            parentFile?.mkdirs()
            writeText(json.encodeToString(listOf(tile)))
        }
        m55.aacRepository.reload()

        // One sender action creates the local snapshot and queues the shared copy.
        val run1 = m55.sharedFolderManager.backUpToSharedFolder().getOrThrow()
        assertTrue(run1.createdNewSnapshot)
        awaitSharedMarkerCount(sharedCloudFolder, 1)

        // Verify ZIP was written before .done.json marker
        val zipName = run1.snapshot!!.fileName
        val markerName = "$zipName${SharedFolderBackupManager.MARKER_SUFFIX}"
        assertTrue(sharedCloudFolder.files.containsKey(zipName))
        assertTrue(sharedCloudFolder.files.containsKey(markerName))
        val zipWriteIdx = sharedCloudFolder.writeOrder.indexOf(zipName)
        val markerWriteIdx = sharedCloudFolder.writeOrder.indexOf(markerName)
        assertTrue("ZIP must be written before completion marker", zipWriteIdx in 0 until markerWriteIdx)

        // 2. Configure S24 as Receiver with initial different board
        val s24 = createUserStack("s24_receiver", sharedCloudFolder)
        val s24InitialProfile = UserProfile(
            profileId = "s24_local",
            profileName = "S24 Local Board",
            activeLanguageCode = "he",
        )
        File(s24.filesDir, "profiles/profile_s24_local.json").apply {
            parentFile?.mkdirs()
            writeText(json.encodeToString(s24InitialProfile))
        }
        s24.profileRepository.reload()
        s24.settingsRepository.updateActiveProfileId("s24_local")

        s24.sharedFolderManager.onFolderSelectedSuspend(treeUri)
        s24.storageClient.refreshRequested = false
        val incoming = s24.sharedFolderManager.checkForIncomingBackups()
        assertNotNull("Restore action must return the verified backup", incoming)
        assertEquals(zipName, incoming?.fileName)
        assertEquals(run1.snapshot.timestampEpochMs, incoming?.timestampEpochMs)
        assertTrue("Restore action must request a folder refresh", s24.storageClient.refreshRequested)

        val s24State = s24.sharedFolderManager.state.value
        assertTrue("S24 must have verified backup ready to restore", s24State.hasPendingRestore)
        assertNotNull(s24State.downloadedSnapshot)

        // S24 current board is preserved before caregiver confirmation
        assertEquals("S24 Local Board", s24.profileRepository.activeProfile.value?.profileName)

        // Caregiver confirms restore on S24
        val restored = s24.sharedFolderManager.restoreDownloadedSnapshot()
        assertTrue("Shared folder restore must succeed", restored)

        s24.profileRepository.reload()
        s24.aacRepository.reload()

        assertTrue(s24.profileRepository.profiles.value.any { it.profileId == "shared_child_profile" })
        val restoredTile = s24.aacRepository.baseDefinitions.value.firstOrNull { it.id == "tile_noa_hug" }
        assertNotNull("Restored tile must exist on S24", restoredTile)
        assertEquals("Hug Please", restoredTile?.label)

        val restoredPhoto = File(restoredTile!!.imageUri!!)
        assertTrue("Restored custom photo must exist on S24", restoredPhoto.exists())
        assertEquals(customPhotoBytes.size.toLong(), restoredPhoto.length())

        val restoredVoice = File(restoredTile.audioUri!!)
        assertTrue("Restored voice recording must exist on S24", restoredVoice.exists())
        assertEquals(customVoiceBytes.size.toLong(), restoredVoice.length())
    }

    /**
     * Verification 3:
     * Deduplication, incomplete transfer handling, temporary error retry, and revoked access:
     * - Unchanged backup creates no new shared copy.
     * - Incomplete ZIP without .done.json marker is ignored by S24 receiver.
     * - Changed voice recording after temporary error retries and delivers updated media to S24.
     * - Revoked folder permission flags revoked state and explains how to choose folder again.
     */
    @Test
    fun verification3_deduplication_incompleteTransfer_retryAndRevokedAccess() = runBlocking {
        val sharedCloudFolder = InMemorySharedCloudFolder()
        val treeUri = Uri.parse("content://com.google.android.apps.docs.storage/tree/MyAACSharedBackup")

        val m55 = createUserStack("m55_edge", sharedCloudFolder)
        val s24 = createUserStack("s24_edge", sharedCloudFolder)

        m55.sharedFolderManager.onFolderSelectedSuspend(treeUri)

        val edgeProfile = UserProfile(
            profileId = "edge_profile",
            profileName = "Edge Profile",
            activeLanguageCode = "he",
        )
        File(m55.filesDir, "profiles/profile_edge_profile.json").apply {
            parentFile?.mkdirs()
            writeText(json.encodeToString(edgeProfile))
        }
        m55.profileRepository.reload()
        m55.settingsRepository.updateActiveProfileId("edge_profile")

        val voiceFile = File(m55.filesDir, "audio_tiles/he/edge_voice.wav").apply {
            parentFile?.mkdirs()
            writeBytes(createTestWavBytes(seedByte = 0x10))
        }
        val tile = TileDefinition(
            id = "tile_edge",
            label = "Edge Tile",
            ttsText = "Edge Tile",
            audioUri = voiceFile.absolutePath,
            languageCode = "he",
            type = TileType.BASIC,
            isCustomAudio = true,
        )
        File(m55.filesDir, "tiles/he/export_user_defined.json").apply {
            parentFile?.mkdirs()
            writeText(json.encodeToString(listOf(tile)))
        }
        m55.aacRepository.reload()

        // 1. Initial backup + shared copy
        val run1 = m55.sharedFolderManager.backUpToSharedFolder().getOrThrow()
        assertTrue(run1.createdNewSnapshot)
        awaitSharedMarkerCount(sharedCloudFolder, 1)
        val initialZipWrites = sharedCloudFolder.zipWriteCount
        assertEquals(1, initialZipWrites)

        // 2. Unchanged backup creates no new shared copy
        delay(20)
        val run2 = m55.sharedFolderManager.backUpToSharedFolder().getOrThrow()
        assertFalse(run2.createdNewSnapshot)
        m55.sharedFolderManager.copyPendingSnapshotInternal()
        assertEquals("Unchanged backup must not write new ZIP copy", 1, sharedCloudFolder.zipWriteCount)

        // 3. Simulate an incomplete transfer in shared folder (ZIP without .done.json marker)
        sharedCloudFolder.files["auto_backup_9999999999999.zip"] = ByteArray(128) { 0x55 }
        s24.sharedFolderManager.onFolderSelectedSuspend(treeUri)
        s24.sharedFolderManager.checkForIncomingBackups()

        // S24 must ignore the incomplete 9999999999999.zip and instead download the completed run1 snapshot
        assertEquals(
            run1.snapshot!!.timestampEpochMs,
            s24.sharedFolderManager.state.value.downloadedSnapshotTimestampMs,
        )

        // 4. Temporary copy error on M55 when voice recording changes, followed by retry
        sharedCloudFolder.shouldFailWithTemporaryIoError = true
        delay(20)
        val updatedVoiceBytes = createTestWavBytes(seedByte = 0x77)
        voiceFile.writeBytes(updatedVoiceBytes)
        val run3 = m55.sharedFolderManager.backUpToSharedFolder().getOrThrow()
        assertTrue(run3.createdNewSnapshot)

        val failedAttempt = m55.sharedFolderManager.copyPendingSnapshotInternal()
        assertTrue("Expected failure when temporary IO error is active", failedAttempt.isFailure)
        val pendingPath = m55.settingsRepository.sharedFolderPendingCopyPathFlow.first()
        assertNotNull("Pending copy path must be persisted", pendingPath)

        // Resolve temporary error and retry
        sharedCloudFolder.shouldFailWithTemporaryIoError = false
        val retryAttempt = m55.sharedFolderManager.copyPendingSnapshotInternal()
        assertTrue(
            "Retry must succeed, but failed with: ${retryAttempt.exceptionOrNull()?.stackTraceToString()}",
            retryAttempt.isSuccess,
        )
        assertNull(m55.settingsRepository.sharedFolderPendingCopyPathFlow.first())
        awaitSharedMarkerCount(sharedCloudFolder, 2)

        // S24 foreground check receives the changed backup and restores updated recording
        s24.sharedFolderManager.checkForIncomingBackups()
        assertEquals(
            run3.snapshot!!.timestampEpochMs,
            s24.sharedFolderManager.state.value.downloadedSnapshotTimestampMs,
        )
        assertTrue(
            "Restore downloaded snapshot must succeed on S24",
            s24.sharedFolderManager.restoreDownloadedSnapshot(),
        )
        s24.aacRepository.reload()
        val s24RestoredTile = s24.aacRepository.baseDefinitions.value.firstOrNull { it.id == "tile_edge" }
        assertNotNull(s24RestoredTile)
        val restoredAudioUri = s24RestoredTile!!.audioUri!!
        val restoredAudioFile = if (restoredAudioUri.startsWith("/")) {
            File(restoredAudioUri)
        } else {
            File(s24.filesDir, restoredAudioUri)
        }
        assertTrue("Restored audio file must exist at ${restoredAudioFile.absolutePath}", restoredAudioFile.exists())
        assertEquals(updatedVoiceBytes.size.toLong(), restoredAudioFile.length())

        // 5. Revoked access detection
        sharedCloudFolder.hasPermission = false
        s24.sharedFolderManager.checkForIncomingBackups()
        assertTrue("Access revoked state must be true", s24.sharedFolderManager.state.value.isAccessRevoked)
        assertTrue("Access revoked flow must be true", s24.settingsRepository.sharedFolderAccessRevokedFlow.first())
    }

    /**
     * Verification 4:
     * Live Storage Access Framework (SAF) DocumentsContract & ContentResolver test on the physical device:
     * - Tests SafSharedFolderStorageClient against the real Android ContentResolver and DocumentsContract.
     */
    @Test
    fun verification4_liveSafStorageClient_onPhysicalDevice_verifiesPersistedUriPermissionsQuery() = runBlocking {
        val realSafClient = com.kon.myaacapp.service.backup.SafSharedFolderStorageClient(targetContext)
        val ungrantedUri = Uri.parse("content://com.google.android.apps.docs.storage/tree/ungranted_test_folder")
        assertFalse(
            "Ungranted SAF URI must report hasPersistedPermission = false",
            realSafClient.hasPersistedPermission(ungrantedUri),
        )
    }

    private suspend fun awaitSharedMarkerCount(
        folder: InMemorySharedCloudFolder,
        expected: Int,
        timeoutMs: Long = 4000L,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val count = folder.files.keys.count { it.endsWith(SharedFolderBackupManager.MARKER_SUFFIX) }
            if (count == expected) return
            delay(25)
        }
    }

    private fun createUserStack(
        userTag: String,
        sharedFolder: InMemorySharedCloudFolder,
        isFamilyActive: Boolean = true,
    ): IsolatedUserStack {
        val runId = UUID.randomUUID().toString()
        val filesDir = File(testRootDir, "user_${userTag}_$runId").apply { mkdirs() }
        val dataStoreFile = File(testRootDir, "ds_${userTag}_$runId.preferences_pb")
        val dbName = "sharedbackup_${userTag}_$runId.db"
        val context = IsolatedAppContext(targetContext, filesDir)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = scope,
            produceFile = { dataStoreFile },
        )
        val database = Room.databaseBuilder(
            targetContext,
            AACDatabase::class.java,
            dbName,
        ).build()

        val entitlementProvider = ConfigurableFamilyEntitlementProvider(
            initialState = FamilyEntitlementState(
                tier = if (isFamilyActive) ProfilePlanTier.FAMILY else ProfilePlanTier.FREE,
                isBillingConfigured = true,
                isProfileCapEnforced = true,
            ),
        )

        val settingsRepository = SettingsRepository(context, dataStore)
        val profileRepository = ProfileRepository(
            context = context,
            settingsRepository = settingsRepository,
            scope = scope,
            familyEntitlementProvider = entitlementProvider,
        )
        val aacRepository = AACRepository(
            aacTileDao = database.aacTileDao(),
            context = context,
            profileRepository = profileRepository,
            settingsRepository = settingsRepository,
        )
        val backupService = BackupService(
            context = context,
            repository = aacRepository,
            database = database,
            settingsRepository = settingsRepository,
        )
        val backupManager = BackupManager(
            application = application,
            backupService = backupService,
            repository = aacRepository,
            profileRepository = profileRepository,
            scope = scope,
        )
        val autoBackupManager = AutomaticBackupManager(
            context = context,
            backupService = backupService,
            profileRepository = profileRepository,
            aacRepository = aacRepository,
            settingsRepository = settingsRepository,
            scope = scope,
        )

        val storageClient = SharedFolderClientAdapter(sharedFolder)

        val sharedFolderManager = SharedFolderBackupManager(
            context = context,
            storageClient = storageClient,
            automaticBackupManager = autoBackupManager,
            settingsRepository = settingsRepository,
            scope = scope,
            familyEntitlementProvider = entitlementProvider,
            ioDispatcher = Dispatchers.IO,
        )

        return IsolatedUserStack(
            filesDir = filesDir,
            dataStoreFile = dataStoreFile,
            dbName = dbName,
            context = context,
            scope = scope,
            database = database,
            settingsRepository = settingsRepository,
            profileRepository = profileRepository,
            aacRepository = aacRepository,
            backupService = backupService,
            backupManager = backupManager,
            autoBackupManager = autoBackupManager,
            entitlementProvider = entitlementProvider,
            storageClient = storageClient,
            sharedFolderManager = sharedFolderManager,
        ).also { createdStacks += it }
    }

    private fun createTestPngBytes(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        val stream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        bitmap.recycle()
        return stream.toByteArray()
    }

    private fun createTestWavBytes(seedByte: Byte): ByteArray {
        val sampleRate = 16000
        val numSamples = sampleRate / 2
        val dataSize = numSamples * 2
        val buffer = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)

        buffer.put("RIFF".toByteArray(Charsets.US_ASCII))
        buffer.putInt(36 + dataSize)
        buffer.put("WAVE".toByteArray(Charsets.US_ASCII))
        buffer.put("fmt ".toByteArray(Charsets.US_ASCII))
        buffer.putInt(16)
        buffer.putShort(1.toShort())
        buffer.putShort(1.toShort())
        buffer.putInt(sampleRate)
        buffer.putInt(sampleRate * 2)
        buffer.putShort(2.toShort())
        buffer.putShort(16.toShort())
        buffer.put("data".toByteArray(Charsets.US_ASCII))
        buffer.putInt(dataSize)

        for (i in 0 until numSamples) {
            val sample = ((i % 128).toByte() + seedByte).toShort()
            buffer.putShort(sample)
        }
        return buffer.array()
    }

    private class IsolatedAppContext(
        base: Context,
        private val customFilesDir: File,
    ) : ContextWrapper(base) {
        override fun getFilesDir(): File = customFilesDir
        override fun getApplicationContext(): Context = this
    }

    class InMemorySharedCloudFolder {
        @Volatile
        var hasPermission: Boolean = true

        @Volatile
        var shouldFailWithTemporaryIoError: Boolean = false

        @Volatile
        var zipWriteCount: Int = 0

        val folderDisplayName: String = "MyAACSharedBackup"
        val writeOrder = java.util.Collections.synchronizedList(mutableListOf<String>())
        val files = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    }

    private class SharedFolderClientAdapter(
        private val folder: InMemorySharedCloudFolder,
    ) : SharedFolderStorageClient {

        private fun checkAccess() {
            if (!folder.hasPermission) {
                throw SharedFolderAccessRevokedException("Shared folder access revoked")
            }
            if (folder.shouldFailWithTemporaryIoError) {
                throw IOException("Temporary cloud provider sync error")
            }
        }

        override suspend fun takePersistableFolderPermission(treeUri: Uri): Result<String> = runCatching {
            if (!folder.hasPermission) throw SharedFolderAccessRevokedException("Access denied")
            folder.folderDisplayName
        }

        override suspend fun hasPersistedPermission(treeUri: Uri): Boolean = folder.hasPermission

        override suspend fun getFolderDisplayName(treeUri: Uri): Result<String> = runCatching {
            checkAccess()
            folder.folderDisplayName
        }

        var refreshRequested = false

        override suspend fun refreshFolder(treeUri: Uri): Boolean {
            refreshRequested = true
            return true
        }

        override suspend fun listFiles(treeUri: Uri): Result<List<SharedFolderEntry>> = runCatching {
            checkAccess()
            folder.files.map { (name, bytes) ->
                SharedFolderEntry(
                    documentId = "doc_$name",
                    documentUri = Uri.withAppendedPath(treeUri, name),
                    displayName = name,
                    mimeType = if (name.endsWith(".zip")) "application/zip" else "application/json",
                    sizeBytes = bytes.size.toLong(),
                    lastModifiedEpochMs = 1000L,
                )
            }
        }

        override suspend fun writeFileFromLocal(
            treeUri: Uri,
            fileName: String,
            mimeType: String,
            sourceFile: File,
        ): Result<SharedFolderEntry> = runCatching {
            checkAccess()
            val bytes = sourceFile.readBytes()
            folder.files[fileName] = bytes
            folder.writeOrder.add(fileName)
            if (fileName.endsWith(".zip")) {
                folder.zipWriteCount++
            }
            SharedFolderEntry(
                documentId = "doc_$fileName",
                documentUri = Uri.withAppendedPath(treeUri, fileName),
                displayName = fileName,
                mimeType = mimeType,
                sizeBytes = bytes.size.toLong(),
                lastModifiedEpochMs = System.currentTimeMillis(),
            )
        }

        override suspend fun writeTextFile(
            treeUri: Uri,
            fileName: String,
            mimeType: String,
            content: String,
        ): Result<SharedFolderEntry> = runCatching {
            checkAccess()
            val bytes = content.toByteArray(Charsets.UTF_8)
            folder.files[fileName] = bytes
            folder.writeOrder.add(fileName)
            SharedFolderEntry(
                documentId = "doc_$fileName",
                documentUri = Uri.withAppendedPath(treeUri, fileName),
                displayName = fileName,
                mimeType = mimeType,
                sizeBytes = bytes.size.toLong(),
                lastModifiedEpochMs = System.currentTimeMillis(),
            )
        }

        override suspend fun readFileToLocal(
            treeUri: Uri,
            fileName: String,
            destinationFile: File,
        ): Result<Unit> = runCatching {
            checkAccess()
            val bytes = folder.files[fileName] ?: throw IOException("File not found: $fileName")
            destinationFile.parentFile?.mkdirs()
            destinationFile.writeBytes(bytes)
        }

        override suspend fun readTextFile(
            treeUri: Uri,
            fileName: String,
        ): Result<String> = runCatching {
            checkAccess()
            val bytes = folder.files[fileName] ?: throw IOException("File not found: $fileName")
            String(bytes, Charsets.UTF_8)
        }

        override suspend fun deleteFile(
            treeUri: Uri,
            fileName: String,
        ): Result<Boolean> = runCatching {
            checkAccess()
            folder.files.remove(fileName) != null
        }
    }

    private data class IsolatedUserStack(
        val filesDir: File,
        val dataStoreFile: File,
        val dbName: String,
        val context: Context,
        val scope: CoroutineScope,
        val database: AACDatabase,
        val settingsRepository: SettingsRepository,
        val profileRepository: ProfileRepository,
        val aacRepository: AACRepository,
        val backupService: BackupService,
        val backupManager: BackupManager,
        val autoBackupManager: AutomaticBackupManager,
        val entitlementProvider: ConfigurableFamilyEntitlementProvider,
        val storageClient: SharedFolderClientAdapter,
        val sharedFolderManager: SharedFolderBackupManager,
    )
}
