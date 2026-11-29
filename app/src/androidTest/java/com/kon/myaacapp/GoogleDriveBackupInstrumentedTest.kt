package com.kon.myaacapp

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kon.myaacapp.data.local.AACDatabase
import com.kon.myaacapp.data.repository.AACRepository
import com.kon.myaacapp.data.repository.DriveBackupRole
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
import com.kon.myaacapp.service.backup.AutomaticBackupOutcome
import com.kon.myaacapp.service.backup.AutomaticBackupSnapshot
import com.kon.myaacapp.service.backup.BackupFingerprintCalculator
import com.kon.myaacapp.service.backup.BackupService
import com.kon.myaacapp.service.backup.DriveSnapshotMetadata
import com.kon.myaacapp.service.backup.GoogleDriveBackupManager
import com.kon.myaacapp.service.backup.GoogleDriveClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class GoogleDriveBackupInstrumentedTest {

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
        testRootDir = File(targetContext.filesDir, "test_drive_backup_$uniqueId").apply {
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
     * Connect same Google account on M55 and S24.
     * On M55, create a snapshot with custom image and voice recording.
     * Open app on S24 and verify backup arrives without exporting, sharing, or selecting file.
     * Confirm restore on S24 and check profile, tile, image, and recording all work.
     */
    @Test
    fun verification1_m55SenderToS24Receiver_customImageAndAudioRecording_restoresSuccessfullyOnS24() = runBlocking {
        val sharedCloud = InMemoryCloudDriveStorage()

        // 1. Setup M55 as Sender
        val m55 = createUserStack("m55_sender", sharedCloud, isFamilyActive = true)
        m55.driveManager.setRole(DriveBackupRole.SENDER)

        // Seed M55 with custom profile, custom image, and custom audio recording
        val profile = UserProfile(
            profileId = "m55_child_profile",
            profileName = "Alex",
            activeLanguageCode = "he",
        )
        File(m55.filesDir, "profiles/profile_m55_child_profile.json").apply {
            parentFile?.mkdirs()
            writeText(json.encodeToString(profile))
        }
        m55.profileRepository.reload()
        m55.settingsRepository.updateActiveProfileId("m55_child_profile")

        val customImageBytes = createTestPngBytes(Color.MAGENTA)
        val customAudioBytes = createTestWavBytes(seedByte = 0x33)

        val imageFile = File(m55.filesDir, "images/alex_photo.png").apply {
            parentFile?.mkdirs()
            writeBytes(customImageBytes)
        }
        val audioFile = File(m55.filesDir, "audio_tiles/he/alex_rec.wav").apply {
            parentFile?.mkdirs()
            writeBytes(customAudioBytes)
        }

        val tile = TileDefinition(
            id = "tile_alex_needs",
            label = "Water Please",
            ttsText = "Water Please",
            imageUri = imageFile.absolutePath,
            audioUri = audioFile.absolutePath,
            languageCode = "he",
            type = TileType.BASIC,
            isCustomAudio = true,
        )
        File(m55.filesDir, "tiles/he/export_user_defined.json").apply {
            parentFile?.mkdirs()
            writeText(json.encodeToString(listOf(tile)))
        }
        m55.aacRepository.reload()

        // M55 creates snapshot
        val backupResult = m55.autoBackupManager.runBackup().getOrThrow()
        assertTrue("M55 backup must create snapshot", backupResult.createdNewSnapshot)

        // Caregiver connects Drive for first time -> queues latest existing local snapshot
        m55.driveManager.onAccountConnected("caregiver@gmail.com")

        // Queue and upload to cloud
        awaitCloudCount(sharedCloud, 1)
        assertEquals(1, sharedCloud.files.size)
        val cloudSnapshot = sharedCloud.files.first()

        // 2. Setup S24 as Receiver with initial different board
        val s24 = createUserStack("s24_receiver", sharedCloud, isFamilyActive = true)
        val s24InitialProfile = UserProfile(
            profileId = "s24_initial",
            profileName = "Initial S24",
            activeLanguageCode = "he",
        )
        File(s24.filesDir, "profiles/profile_s24_initial.json").apply {
            parentFile?.mkdirs()
            writeText(json.encodeToString(s24InitialProfile))
        }
        s24.profileRepository.reload()
        s24.settingsRepository.updateActiveProfileId("s24_initial")

        // S24 caregiver connects same Google account and selects RECEIVER
        s24.driveManager.setRole(DriveBackupRole.RECEIVER)
        s24.driveManager.onAccountConnected("caregiver@gmail.com")

        // S24 opens app -> discovers and downloads snapshot
        s24.driveManager.checkForIncomingBackups()

        val s24State = s24.driveManager.state.value
        assertTrue("S24 must show backup ready to restore", s24State.hasPendingRestore)
        assertNotNull(s24State.downloadedSnapshot)

        // Verify S24 current board was preserved before caregiver confirms
        assertEquals("Initial S24", s24.profileRepository.activeProfile.value?.profileName)

        // Caregiver confirms restore on S24
        val restoreSuccess = s24.driveManager.restoreDownloadedSnapshot()
        assertTrue("Restore must succeed on S24", restoreSuccess)

        // Verify profile, tile, custom image, and voice recording all work on S24
        s24.profileRepository.reload()
        s24.aacRepository.reload()

        val restoredProfiles = s24.profileRepository.profiles.value
        assertTrue("Restored profiles must contain Alex", restoredProfiles.any { it.profileId == "m55_child_profile" })

        val s24Tiles = s24.aacRepository.baseDefinitions.value
        val restoredTile = s24Tiles.firstOrNull { it.id == "tile_alex_needs" }
        assertNotNull("Restored tile must exist", restoredTile)
        assertEquals("Water Please", restoredTile?.label)

        val restoredImage = File(restoredTile!!.imageUri!!)
        assertTrue("Restored custom image must exist on S24", restoredImage.exists())
        assertEquals(customImageBytes.size.toLong(), restoredImage.length())

        val restoredAudio = File(restoredTile.audioUri!!)
        assertTrue("Restored custom audio must exist on S24", restoredAudio.exists())
        assertEquals(customAudioBytes.size.toLong(), restoredAudio.length())
    }

    /**
     * Verification 2:
     * Run unchanged backup on M55: cloud snapshot count and latest file ID stay the same.
     * Change only the recording and verify new snapshot arrives.
     */
    @Test
    fun verification2_unchangedBackupKeepsSameCloudCount_andChangedRecordingArrives() = runBlocking {
        val sharedCloud = InMemoryCloudDriveStorage()
        val m55 = createUserStack("m55_idempotent", sharedCloud, isFamilyActive = true)
        m55.driveManager.setRole(DriveBackupRole.SENDER)
        m55.driveManager.onAccountConnected("caregiver@gmail.com")

        val audioFile = File(m55.filesDir, "audio_tiles/he/rec1.wav").apply {
            parentFile?.mkdirs()
            writeBytes(createTestWavBytes(seedByte = 0x11))
        }
        val tile = TileDefinition(
            id = "tile_rec_test",
            label = "Sound Tile",
            ttsText = "Sound Tile",
            audioUri = audioFile.absolutePath,
            languageCode = "he",
            type = TileType.BASIC,
            isCustomAudio = true,
        )
        File(m55.filesDir, "tiles/he/export_user_defined.json").apply {
            parentFile?.mkdirs()
            writeText(json.encodeToString(listOf(tile)))
        }
        m55.aacRepository.reload()

        // 1. Initial backup
        val run1 = m55.autoBackupManager.runBackup().getOrThrow()
        assertTrue(run1.createdNewSnapshot)
        awaitCloudCount(sharedCloud, 1)
        assertEquals(1, sharedCloud.files.size)
        val initialFileId = sharedCloud.files.first().fileId

        // 2. Unchanged backup
        delay(20)
        val run2 = m55.autoBackupManager.runBackup().getOrThrow()
        assertFalse("Unchanged backup must not create new snapshot", run2.createdNewSnapshot)
        m55.driveManager.uploadPendingSnapshotInternal()

        // Verify cloud snapshot count and file ID stay identical
        assertEquals("Cloud count must remain 1", 1, sharedCloud.files.size)
        assertEquals("Latest file ID must stay same", initialFileId, sharedCloud.files.first().fileId)

        // 3. Change only recording
        delay(20)
        audioFile.writeBytes(createTestWavBytes(seedByte = 0x99.toByte()))
        val run3 = m55.autoBackupManager.runBackup().getOrThrow()
        assertTrue("Changed recording must create new snapshot", run3.createdNewSnapshot)
        awaitCloudCount(sharedCloud, 2)

        assertEquals("Cloud count must now be 2", 2, sharedCloud.files.size)
        val newFileId = sharedCloud.files.first().fileId
        assertFalse("New snapshot ID must be different", newFileId == initialFileId)
    }

    /**
     * Verification 3:
     * Create changed backup while M55 is offline, reconnect, and verify it uploads exactly once.
     */
    @Test
    fun verification3_offlineChangedBackup_uploadsExactlyOnceUponReconnect() = runBlocking {
        val sharedCloud = InMemoryCloudDriveStorage()
        val m55 = createUserStack("m55_offline", sharedCloud, isFamilyActive = true)
        m55.driveManager.setRole(DriveBackupRole.SENDER)

        // Seed board
        seedBoard(m55, "Offline Tile 1")
        val run1 = m55.autoBackupManager.runBackup().getOrThrow()
        assertTrue(run1.createdNewSnapshot)

        m55.driveManager.onAccountConnected("caregiver@gmail.com")
        awaitCloudCount(sharedCloud, 1)
        assertEquals(1, sharedCloud.files.size)

        // M55 goes offline
        sharedCloud.isOffline = true

        // Modify board while offline
        delay(20)
        seedBoard(m55, "Offline Tile 2 - Modified")
        val offlineRun = m55.autoBackupManager.runBackup().getOrThrow()
        assertTrue(offlineRun.createdNewSnapshot)

        val expectedPath = offlineRun.snapshot.file.absolutePath
        withTimeout(10_000L) {
            m55.settingsRepository.drivePendingUploadPathFlow.first { it == expectedPath }
        }

        // Upload attempted while offline
        val offlineResult = m55.driveManager.uploadPendingSnapshotInternal()
        assertTrue(offlineResult.isFailure)

        // Pending state must be persisted across restarts
        val pendingPath = m55.settingsRepository.drivePendingUploadPathFlow.first()
        assertEquals(expectedPath, pendingPath)
        assertTrue(File(expectedPath).exists())

        // Reconnect online
        sharedCloud.isOffline = false

        // Upload triggers upon reconnect
        val onlineResult = m55.driveManager.uploadPendingSnapshotInternal()
        assertTrue(onlineResult.isSuccess)

        // Verify it uploaded exactly once (total 2 snapshots in cloud)
        awaitCloudCount(sharedCloud, 2)
        assertEquals(2, sharedCloud.files.size)
        assertNull(m55.settingsRepository.drivePendingUploadPathFlow.first())

        // Calling upload again should be idempotent and not create duplicate
        val secondTry = m55.driveManager.uploadPendingSnapshotInternal()
        assertTrue(secondTry.isSuccess)
        assertEquals(2, sharedCloud.files.size)
    }

    /**
     * Verification 4:
     * Pruning keeps three most recent completed cloud recovery points and prunes older only after successful upload.
     */
    @Test
    fun verification4_pruningKeepsThreeMostRecentCloudRecoveryPoints() = runBlocking {
        val sharedCloud = InMemoryCloudDriveStorage()
        val m55 = createUserStack("m55_pruning", sharedCloud, isFamilyActive = true)
        m55.driveManager.setRole(DriveBackupRole.SENDER)
        m55.driveManager.onAccountConnected("caregiver@gmail.com")

        for (i in 1..5) {
            delay(25)
            seedBoard(m55, "Tile Version $i")
            val run = m55.autoBackupManager.runBackup().getOrThrow()
            assertTrue(run.createdNewSnapshot)
            m55.driveManager.uploadPendingSnapshotInternal()
            awaitCloudCount(sharedCloud, minOf(i, 3))
        }

        // Must keep exactly the 3 most recent completed cloud recovery points
        assertEquals(3, sharedCloud.files.size)
    }

    private suspend fun awaitCloudCount(
        sharedCloud: InMemoryCloudDriveStorage,
        expected: Int,
        timeoutMs: Long = 4000L,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (sharedCloud.files.size == expected) return
            delay(25)
        }
    }

    private suspend fun seedBoard(stack: IsolatedUserStack, tileLabel: String) {
        val audioFile = File(stack.filesDir, "audio_tiles/he/rec_${System.nanoTime()}.wav").apply {
            parentFile?.mkdirs()
            writeBytes(createTestWavBytes(seedByte = (tileLabel.hashCode() % 128).toByte()))
        }
        val tile = TileDefinition(
            id = "tile_seeded_${System.nanoTime()}",
            label = tileLabel,
            ttsText = tileLabel,
            audioUri = audioFile.absolutePath,
            languageCode = "he",
            type = TileType.BASIC,
            isCustomAudio = true,
        )
        File(stack.filesDir, "tiles/he/export_user_defined.json").apply {
            parentFile?.mkdirs()
            writeText(json.encodeToString(listOf(tile)))
        }
        stack.aacRepository.reload()
    }

    private fun createUserStack(
        userTag: String,
        sharedCloud: InMemoryCloudDriveStorage,
        isFamilyActive: Boolean = true,
    ): IsolatedUserStack {
        val runId = UUID.randomUUID().toString()
        val filesDir = File(testRootDir, "user_${userTag}_$runId").apply { mkdirs() }
        val dataStoreFile = File(testRootDir, "ds_${userTag}_$runId.preferences_pb")
        val dbName = "autobackup_${userTag}_$runId.db"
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

        val driveClient = CloudDriveClientAdapter(sharedCloud)

        val driveManager = GoogleDriveBackupManager(
            context = context,
            googleDriveClient = driveClient,
            automaticBackupManager = autoBackupManager,
            settingsRepository = settingsRepository,
            scope = scope,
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
            driveClient = driveClient,
            driveManager = driveManager,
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
        val numSamples = sampleRate / 2 // 0.5 sec
        val dataSize = numSamples * 2
        val buffer = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)

        buffer.put("RIFF".toByteArray(Charsets.US_ASCII))
        buffer.putInt(36 + dataSize)
        buffer.put("WAVE".toByteArray(Charsets.US_ASCII))
        buffer.put("fmt ".toByteArray(Charsets.US_ASCII))
        buffer.putInt(16)
        buffer.putShort(1.toShort()) // PCM
        buffer.putShort(1.toShort()) // mono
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

    class InMemoryCloudDriveStorage {
        var isOffline = false
        val files = mutableListOf<CloudDriveFile>()

        data class CloudDriveFile(
            val fileId: String,
            val fileName: String,
            val fingerprint: String,
            val timestampEpochMs: Long,
            val bytes: ByteArray,
        )
    }

    private class CloudDriveClientAdapter(
        private val storage: InMemoryCloudDriveStorage,
    ) : GoogleDriveClient {
        private var email: String? = null

        override suspend fun getAccountEmail(): String? = email
        override suspend fun setAccountEmail(email: String?) { this.email = email }

        override suspend fun listSnapshots(): Result<List<DriveSnapshotMetadata>> {
            if (storage.isOffline) return Result.failure(IOException("Offline"))
            val list = storage.files.map {
                DriveSnapshotMetadata(
                    fileId = it.fileId,
                    fileName = it.fileName,
                    fingerprint = it.fingerprint,
                    timestampEpochMs = it.timestampEpochMs,
                    sizeBytes = it.bytes.size.toLong(),
                    createdTimeEpochMs = it.timestampEpochMs,
                )
            }.sortedByDescending { it.timestampEpochMs }
            return Result.success(list)
        }

        override suspend fun uploadSnapshot(
            file: File,
            fileName: String,
            fingerprint: String,
            timestampEpochMs: Long,
        ): Result<DriveSnapshotMetadata> {
            if (storage.isOffline) return Result.failure(IOException("Offline"))
            val fileId = "drive_file_${System.nanoTime()}"
            val bytes = file.readBytes()
            val cloudFile = InMemoryCloudDriveStorage.CloudDriveFile(
                fileId = fileId,
                fileName = fileName,
                fingerprint = fingerprint,
                timestampEpochMs = timestampEpochMs,
                bytes = bytes,
            )
            storage.files.add(0, cloudFile)
            return Result.success(
                DriveSnapshotMetadata(
                    fileId = fileId,
                    fileName = fileName,
                    fingerprint = fingerprint,
                    timestampEpochMs = timestampEpochMs,
                    sizeBytes = bytes.size.toLong(),
                    createdTimeEpochMs = timestampEpochMs,
                )
            )
        }

        override suspend fun downloadSnapshot(fileId: String, destinationFile: File): Result<Unit> {
            if (storage.isOffline) return Result.failure(IOException("Offline"))
            val found = storage.files.firstOrNull { it.fileId == fileId }
                ?: return Result.failure(IOException("File not found: $fileId"))
            destinationFile.parentFile?.mkdirs()
            destinationFile.writeBytes(found.bytes)
            return Result.success(Unit)
        }

        override suspend fun deleteSnapshot(fileId: String): Result<Unit> {
            if (storage.isOffline) return Result.failure(IOException("Offline"))
            storage.files.removeAll { it.fileId == fileId }
            return Result.success(Unit)
        }

        override suspend fun signOut(): Result<Unit> {
            email = null
            return Result.success(Unit)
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
        val driveClient: GoogleDriveClient,
        val driveManager: GoogleDriveBackupManager,
    )
}
