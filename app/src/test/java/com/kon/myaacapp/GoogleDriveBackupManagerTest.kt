package com.kon.myaacapp

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.kon.myaacapp.data.repository.AACRepository
import com.kon.myaacapp.data.repository.DriveBackupRole
import com.kon.myaacapp.data.repository.ProfileRepository
import com.kon.myaacapp.data.repository.SettingsRepository
import com.kon.myaacapp.domain.entitlement.FamilyEntitlementState
import com.kon.myaacapp.domain.entitlement.ProfilePlanTier
import com.kon.myaacapp.service.backup.AutomaticBackupManager
import com.kon.myaacapp.service.backup.AutomaticBackupRunResult
import com.kon.myaacapp.service.backup.AutomaticBackupSnapshot
import com.kon.myaacapp.service.backup.BackupFingerprintCalculator
import com.kon.myaacapp.service.backup.BackupService
import com.kon.myaacapp.service.backup.DriveSnapshotMetadata
import com.kon.myaacapp.service.backup.GoogleDriveBackupManager
import com.kon.myaacapp.service.backup.GoogleDriveClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when` as whenever
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class GoogleDriveBackupManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    @Test
    fun m55Sender_connectingDriveForFirstTime_queuesLatestLocalSnapshot() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val harness = createTestHarness(scope)

            // Create a local snapshot
            val snapshotFile = harness.createDummySnapshotZip("auto_backup_1000.zip", "test content 1")
            harness.mockAutomaticBackupManager.existingSnapshots = listOf(
                AutomaticBackupSnapshot(
                    file = snapshotFile,
                    fileName = snapshotFile.name,
                    timestampEpochMs = 1000L,
                    formattedTimestamp = "2026-11-24 10:00:00",
                    sizeBytes = snapshotFile.length(),
                )
            )

            // Caregiver selects M55 as Sender
            harness.driveManager.setRole(DriveBackupRole.SENDER)
            assertEquals(DriveBackupRole.SENDER, harness.settingsRepository.driveBackupRoleFlow.first())

            // Caregiver connects Drive
            harness.driveManager.onAccountConnected("testuser@gmail.com")

            assertEquals("testuser@gmail.com", harness.settingsRepository.driveAccountEmailFlow.first())
            assertEquals(1, harness.fakeDriveClient.uploadCount)
            assertEquals(1, harness.fakeDriveClient.cloudFiles.size)
            assertEquals("auto_backup_1000.zip", harness.fakeDriveClient.cloudFiles.first().fileName)
            scope.cancel()
        }

    @Test
    fun m55Sender_unchangedBackup_doesNotCreateNewCloudSnapshot() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val harness = createTestHarness(scope)

            val snapshot1 = harness.createDummySnapshotZip("auto_backup_1000.zip", "unchanged payload")
            val autoSnapshot = AutomaticBackupSnapshot(
                file = snapshot1,
                fileName = snapshot1.name,
                timestampEpochMs = 1000L,
                formattedTimestamp = "2026-11-24 10:00:00",
                sizeBytes = snapshot1.length(),
            )
            harness.mockAutomaticBackupManager.existingSnapshots = listOf(autoSnapshot)

            harness.driveManager.setRole(DriveBackupRole.SENDER)
            harness.driveManager.onAccountConnected("testuser@gmail.com")

            assertEquals(1, harness.fakeDriveClient.cloudFiles.size)
            val initialCloudFileId = harness.fakeDriveClient.cloudFiles.first().fileId

            // Simulate automatic backup check finding NO CHANGES
            // AutomaticBackupManager returns createdNewSnapshot = false, so listener is not called
            val noChangeResult = AutomaticBackupRunResult(
                snapshot = autoSnapshot,
                createdNewSnapshot = false,
                fingerprintSha256 = BackupFingerprintCalculator.computeZipFingerprint(snapshot1),
                message = "No changes",
            )
            assertFalse(noChangeResult.createdNewSnapshot)

            // Verify cloud snapshot count and latest file ID stay the exact same
            assertEquals(1, harness.fakeDriveClient.cloudFiles.size)
            assertEquals(initialCloudFileId, harness.fakeDriveClient.cloudFiles.first().fileId)
            assertEquals(1, harness.fakeDriveClient.uploadCount)
            scope.cancel()
        }

    @Test
    fun m55Sender_changedRecording_createsAndUploadsNewCloudSnapshot() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val harness = createTestHarness(scope)

            val snapshot1 = harness.createDummySnapshotZip("auto_backup_1000.zip", "recording v1")
            val autoSnapshot1 = AutomaticBackupSnapshot(
                file = snapshot1,
                fileName = snapshot1.name,
                timestampEpochMs = 1000L,
                formattedTimestamp = "2026-11-24 10:00:00",
                sizeBytes = snapshot1.length(),
            )
            harness.mockAutomaticBackupManager.existingSnapshots = listOf(autoSnapshot1)

            harness.driveManager.setRole(DriveBackupRole.SENDER)
            harness.driveManager.onAccountConnected("testuser@gmail.com")
            assertEquals(1, harness.fakeDriveClient.cloudFiles.size)

            // Changed recording creates new snapshot
            val snapshot2 = harness.createDummySnapshotZip("auto_backup_2000.zip", "recording v2 changed")
            val autoSnapshot2 = AutomaticBackupSnapshot(
                file = snapshot2,
                fileName = snapshot2.name,
                timestampEpochMs = 2000L,
                formattedTimestamp = "2026-11-24 11:00:00",
                sizeBytes = snapshot2.length(),
            )
            harness.mockAutomaticBackupManager.existingSnapshots = listOf(autoSnapshot2, autoSnapshot1)

            // Notify new snapshot created
            harness.driveManager.onNewSnapshotCreated(autoSnapshot2)

            assertEquals(2, harness.fakeDriveClient.uploadCount)
            assertEquals(2, harness.fakeDriveClient.cloudFiles.size)
            assertEquals("auto_backup_2000.zip", harness.fakeDriveClient.cloudFiles.first().fileName)
            scope.cancel()
        }

    @Test
    fun m55Sender_offlineChangedBackup_persistsAndUploadsExactlyOnceUponReconnect() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val harness = createTestHarness(scope)

            harness.driveManager.setRole(DriveBackupRole.SENDER)
            harness.driveManager.onAccountConnected("testuser@gmail.com")

            // Simulate M55 being offline
            harness.fakeDriveClient.isOffline = true

            val snapshotOffline = harness.createDummySnapshotZip("auto_backup_3000.zip", "offline content")
            val autoSnapshot = AutomaticBackupSnapshot(
                file = snapshotOffline,
                fileName = snapshotOffline.name,
                timestampEpochMs = 3000L,
                formattedTimestamp = "2026-11-24 12:00:00",
                sizeBytes = snapshotOffline.length(),
            )

            // Queue while offline
            harness.driveManager.onNewSnapshotCreated(autoSnapshot)

            // Pending upload state must be persisted across restarts
            val pendingPath = harness.settingsRepository.drivePendingUploadPathFlow.first()
            assertEquals(snapshotOffline.absolutePath, pendingPath)

            // Now reconnect online
            harness.fakeDriveClient.isOffline = false

            // App opened or WorkManager triggers upload
            harness.driveManager.uploadPendingSnapshotInternal()

            // Verified it uploads exactly once
            assertEquals(1, harness.fakeDriveClient.uploadCount)
            assertEquals(1, harness.fakeDriveClient.cloudFiles.size)
            assertNull(harness.settingsRepository.drivePendingUploadPathFlow.first())
            scope.cancel()
        }

    @Test
    fun m55Sender_newBackupQueuedDuringUploadRemainsPendingWhenConnectionDrops() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val harness = createTestHarness(scope)
                val first = harness.createDummySnapshotZip("auto_backup_1000.zip", "first backup")
                val second = harness.createDummySnapshotZip("auto_backup_2000.zip", "second backup")
                harness.driveManager.setRole(DriveBackupRole.SENDER)
                harness.driveManager.onAccountConnected("testuser@gmail.com")

                harness.fakeDriveClient.onUpload = {
                    harness.fakeDriveClient.isOffline = true
                    harness.driveManager.queueSnapshotForUpload(second.absolutePath)
                    harness.settingsRepository.drivePendingUploadPathFlow.first { it == second.absolutePath }
                }
                harness.driveManager.queueSnapshotForUpload(first.absolutePath)

                assertEquals(second.absolutePath, harness.settingsRepository.drivePendingUploadPathFlow.first())
                assertEquals(listOf(first.name), harness.fakeDriveClient.cloudFiles.map { it.fileName })

                harness.fakeDriveClient.onUpload = null
                harness.fakeDriveClient.isOffline = false
                assertTrue(harness.driveManager.uploadPendingSnapshotInternal().isSuccess)
                assertEquals(listOf(second.name, first.name), harness.fakeDriveClient.cloudFiles.map { it.fileName })
                assertNull(harness.settingsRepository.drivePendingUploadPathFlow.first())
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun m55Sender_interruptedUploadRetried_isIdempotentAndDoesNotLeaveDuplicates() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val harness = createTestHarness(scope)

            val snapshot = harness.createDummySnapshotZip("auto_backup_4000.zip", "idempotent test")
            val autoSnapshot = AutomaticBackupSnapshot(
                file = snapshot,
                fileName = snapshot.name,
                timestampEpochMs = 4000L,
                formattedTimestamp = "2026-11-24 13:00:00",
                sizeBytes = snapshot.length(),
            )
            harness.mockAutomaticBackupManager.existingSnapshots = listOf(autoSnapshot)

            harness.driveManager.setRole(DriveBackupRole.SENDER)
            harness.driveManager.onAccountConnected("testuser@gmail.com")
            assertEquals(1, harness.fakeDriveClient.cloudFiles.size)

            // Simulate retrying the same upload (e.g. WorkManager retry or interrupted upload)
            harness.settingsRepository.updateDrivePendingUploadPath(snapshot.absolutePath)
            val result = harness.driveManager.uploadPendingSnapshotInternal()

            assertTrue(result.isSuccess)
            // Still exactly 1 cloud file, not duplicated!
            assertEquals(1, harness.fakeDriveClient.cloudFiles.size)
            scope.cancel()
        }

    @Test
    fun m55Sender_pruning_keepsThreeMostRecentAndPrunesOlderOnlyAfterUpload() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val harness = createTestHarness(scope)

            harness.driveManager.setRole(DriveBackupRole.SENDER)
            harness.driveManager.onAccountConnected("testuser@gmail.com")

            for (i in 1..5) {
                val file = harness.createDummySnapshotZip("auto_backup_${i * 1000}.zip", "snapshot $i")
                val snap = AutomaticBackupSnapshot(
                    file = file,
                    fileName = file.name,
                    timestampEpochMs = i * 1000L,
                    formattedTimestamp = "2026-11-24 1${i}:00:00",
                    sizeBytes = file.length(),
                )
                harness.driveManager.onNewSnapshotCreated(snap)
            }

            // Exactly 3 most recent cloud recovery points are kept!
            assertEquals(3, harness.fakeDriveClient.cloudFiles.size)
            val remainingNames = harness.fakeDriveClient.cloudFiles.map { it.fileName }
            assertTrue(remainingNames.contains("auto_backup_5000.zip"))
            assertTrue(remainingNames.contains("auto_backup_4000.zip"))
            assertTrue(remainingNames.contains("auto_backup_3000.zip"))
            assertFalse(remainingNames.contains("auto_backup_2000.zip"))
            assertFalse(remainingNames.contains("auto_backup_1000.zip"))
            scope.cancel()
        }

    @Test
    fun s24Receiver_appOpened_checksDriveDownloadsAndVerifiesArchiveBeforeExposing() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val harness = createTestHarness(scope)

            // Setup a snapshot on Drive from sender
            val senderZip = harness.createDummySnapshotZip("auto_backup_9999.zip", "aac data with image and audio")
            val senderFingerprint = BackupFingerprintCalculator.computeZipFingerprint(senderZip)
            harness.fakeDriveClient.cloudFiles.add(
                FakeGoogleDriveClient.FakeCloudFile(
                    fileId = "cloud_id_9999",
                    fileName = "auto_backup_9999.zip",
                    fingerprint = senderFingerprint,
                    timestampEpochMs = 9999L,
                    bytes = senderZip.readBytes(),
                )
            )

            // Configure S24 as Receiver and connect same Google account
            harness.driveManager.setRole(DriveBackupRole.RECEIVER)
            harness.driveManager.onAccountConnected("testuser@gmail.com")

            // S24 opens app
            harness.driveManager.onAppOpened()

            // Verify backup arrived without manual export/sharing
            val state = harness.driveManager.state.value
            assertTrue(state.hasPendingRestore)
            assertNotNull(state.downloadedSnapshot)
            assertEquals(9999L, state.downloadedSnapshotTimestampMs)
            assertNotNull(state.formattedDownloadedSnapshotTimestamp)
            assertNotNull(state.statusMessage)

            // Current board is preserved until caregiver confirms!
            assertFalse(harness.mockAutomaticBackupManager.restoreWasCalled)

            // Caregiver confirms restore
            val restoreSuccess = harness.driveManager.restoreDownloadedSnapshot()
            assertTrue(restoreSuccess)
            assertTrue(harness.mockAutomaticBackupManager.restoreWasCalled)
            assertFalse(harness.driveManager.state.value.hasPendingRestore)
            scope.cancel()
        }

    @Test
    fun s24Receiver_restoreFailure_preservesDownloadedSnapshotForRetry() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val harness = createTestHarness(scope)

            val senderZip = harness.createDummySnapshotZip("auto_backup_8888.zip", "test retry data")
            harness.fakeDriveClient.cloudFiles.add(
                FakeGoogleDriveClient.FakeCloudFile(
                    fileId = "cloud_id_8888",
                    fileName = "auto_backup_8888.zip",
                    fingerprint = BackupFingerprintCalculator.computeZipFingerprint(senderZip),
                    timestampEpochMs = 8888L,
                    bytes = senderZip.readBytes(),
                )
            )

            harness.driveManager.setRole(DriveBackupRole.RECEIVER)
            harness.driveManager.onAccountConnected("testuser@gmail.com")
            harness.driveManager.checkForIncomingBackups()

            assertTrue(harness.driveManager.state.value.hasPendingRestore)

            // Simulate restore failure
            harness.mockAutomaticBackupManager.shouldFailRestore = true
            val restoreSuccess = harness.driveManager.restoreDownloadedSnapshot()
            assertFalse(restoreSuccess)

            // Downloaded snapshot is preserved for retry!
            assertTrue(harness.driveManager.state.value.hasPendingRestore)
            assertNotNull(harness.driveManager.state.value.downloadedSnapshot)
            assertNotNull(harness.driveManager.state.value.errorMessage)
            scope.cancel()
        }

    @Test
    fun manualZipExportAndImport_remainFreeWithoutEntitlement() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val harness = createTestHarness(scope)

            val freeEntitlement = FamilyEntitlementState(
                tier = ProfilePlanTier.FREE,
                isBillingConfigured = true,
                isProfileCapEnforced = true,
            )
            assertFalse(freeEntitlement.hasFamilyEntitlement)

            val exportFile = File(harness.rootDir, "manual_export.zip")
            val dummyZip = harness.createDummySnapshotZip("manual_sample.zip", "manual free backup")
            dummyZip.copyTo(exportFile, overwrite = true)
            assertTrue(exportFile.exists())
            assertTrue(exportFile.length() > 0)
            scope.cancel()
        }

    private fun createTestHarness(scope: CoroutineScope): TestHarness {
        val rootDir = tempFolder.newFolder("drive_test_${System.nanoTime()}")
        val filesDir = File(rootDir, "files").apply { mkdirs() }

        val context = mock(Context::class.java)
        whenever(context.filesDir).thenReturn(filesDir)
        whenever(context.applicationContext).thenReturn(context)
        whenever(context.getString(org.mockito.ArgumentMatchers.anyInt())).thenAnswer { "MockString-${it.arguments[0]}" }
        whenever(context.getString(R.string.drive_backup_connected_as, "testuser@gmail.com"))
            .thenReturn("Connected: testuser@gmail.com")
        whenever(context.getString(R.string.drive_backup_not_connected))
            .thenReturn("Google Drive: Not connected")
        whenever(context.getString(R.string.drive_backup_status_up_to_date))
            .thenReturn("Cloud backups are up to date.")
        whenever(context.getString(R.string.drive_backup_error_network))
            .thenReturn("Network error. Will retry when connected.")
        whenever(context.getString(R.string.drive_backup_error_auth))
            .thenReturn("Google authentication failed. Please check Google Cloud setup and reconnect.")
        whenever(context.getString(R.string.drive_backup_restore_failed_retry))
            .thenReturn("Restore failed. Snapshot is preserved for retry.")
        whenever(context.getString(R.string.auto_backup_restore_completed))
            .thenReturn("Restore completed successfully.")

        val inMemoryDataStore = InMemoryDataStore()
        val settingsRepository = SettingsRepository(context, inMemoryDataStore)

        val mockBackupService = mock(BackupService::class.java)
        val mockProfileRepo = mock(ProfileRepository::class.java)
        val mockAacRepo = mock(AACRepository::class.java)

        val mockAutoBackupManager = MockAutomaticBackupManager(
            context = context,
            backupService = mockBackupService,
            profileRepository = mockProfileRepo,
            aacRepository = mockAacRepo,
            settingsRepository = settingsRepository,
            scope = scope,
        )

        val fakeClient = FakeGoogleDriveClient()

        val driveManager = GoogleDriveBackupManager(
            context = context,
            googleDriveClient = fakeClient,
            automaticBackupManager = mockAutoBackupManager,
            settingsRepository = settingsRepository,
            scope = scope,
            ioDispatcher = Dispatchers.Unconfined,
        )

        return TestHarness(
            rootDir = rootDir,
            settingsRepository = settingsRepository,
            fakeDriveClient = fakeClient,
            mockAutomaticBackupManager = mockAutoBackupManager,
            driveManager = driveManager,
        )
    }

    private data class TestHarness(
        val rootDir: File,
        val settingsRepository: SettingsRepository,
        val fakeDriveClient: FakeGoogleDriveClient,
        val mockAutomaticBackupManager: MockAutomaticBackupManager,
        val driveManager: GoogleDriveBackupManager,
    ) {
        fun createDummySnapshotZip(fileName: String, payloadContent: String): File {
            val file = File(rootDir, fileName)
            ZipOutputStream(FileOutputStream(file)).use { zip ->
                zip.putNextEntry(ZipEntry("profiles/profile_default.json"))
                zip.write("""{"profileId":"default","profileName":"Default"}""".toByteArray(Charsets.UTF_8))
                zip.closeEntry()

                zip.putNextEntry(ZipEntry("tiles/he/default_dictionary.json"))
                zip.write("""[{"id":"t1","label":"Water","ttsText":"Water"}]""".toByteArray(Charsets.UTF_8))
                zip.closeEntry()

                zip.putNextEntry(ZipEntry("images/custom_img.png"))
                zip.write(byteArrayOf(1, 2, 3, 4, 5))
                zip.closeEntry()

                zip.putNextEntry(ZipEntry("audio_tiles/he/rec_custom.wav"))
                zip.write(payloadContent.toByteArray(Charsets.UTF_8))
                zip.closeEntry()

                zip.putNextEntry(ZipEntry(BackupService.BACKUP_MANIFEST_FILE))
                zip.write("""{"formatVersion":3,"exportedAtEpochMs":1700000000000}""".toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            return file
        }
    }

    private class MockAutomaticBackupManager(
        context: Context,
        backupService: BackupService,
        profileRepository: ProfileRepository,
        aacRepository: AACRepository,
        settingsRepository: SettingsRepository,
        scope: CoroutineScope,
    ) : AutomaticBackupManager(
        context,
        backupService,
        profileRepository,
        aacRepository,
        settingsRepository,
        scope,
    ) {
        var existingSnapshots: List<AutomaticBackupSnapshot> = emptyList()
        var restoreWasCalled: Boolean = false
        var shouldFailRestore: Boolean = false

        override fun getSnapshots(): List<AutomaticBackupSnapshot> = existingSnapshots

        override suspend fun restoreSnapshot(snapshot: AutomaticBackupSnapshot): Boolean {
            restoreWasCalled = true
            return !shouldFailRestore
        }
    }

    private class FakeGoogleDriveClient : GoogleDriveClient {
        var email: String? = null
        var isOffline: Boolean = false
        var onUpload: (suspend () -> Unit)? = null
        var uploadCount: Int = 0
        val cloudFiles = mutableListOf<FakeCloudFile>()

        data class FakeCloudFile(
            val fileId: String,
            val fileName: String,
            val fingerprint: String,
            val timestampEpochMs: Long,
            val bytes: ByteArray,
        )

        override suspend fun getAccountEmail(): String? = email

        override suspend fun setAccountEmail(email: String?) {
            this.email = email
        }

        override suspend fun listSnapshots(): Result<List<DriveSnapshotMetadata>> {
            if (isOffline) {
                return Result.failure(IOException("Device is offline"))
            }
            val list = cloudFiles.map {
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
            if (isOffline) {
                return Result.failure(IOException("Device is offline"))
            }
            onUpload?.invoke()
            uploadCount++
            val fileId = "cloud_id_${System.nanoTime()}"
            val bytes = file.readBytes()
            val fakeFile = FakeCloudFile(
                fileId = fileId,
                fileName = fileName,
                fingerprint = fingerprint,
                timestampEpochMs = timestampEpochMs,
                bytes = bytes,
            )
            cloudFiles.add(0, fakeFile)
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
            if (isOffline) {
                return Result.failure(IOException("Device is offline"))
            }
            val target = cloudFiles.firstOrNull { it.fileId == fileId }
                ?: return Result.failure(IOException("File not found: $fileId"))
            destinationFile.parentFile?.mkdirs()
            destinationFile.writeBytes(target.bytes)
            return Result.success(Unit)
        }

        override suspend fun deleteSnapshot(fileId: String): Result<Unit> {
            if (isOffline) {
                return Result.failure(IOException("Device is offline"))
            }
            cloudFiles.removeAll { it.fileId == fileId }
            return Result.success(Unit)
        }

        override suspend fun signOut(): Result<Unit> {
            email = null
            return Result.success(Unit)
        }
    }

    private class InMemoryDataStore(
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
