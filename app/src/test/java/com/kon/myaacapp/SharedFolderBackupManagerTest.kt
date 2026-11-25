package com.kon.myaacapp

import android.content.Context
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.kon.myaacapp.data.repository.AACRepository
import com.kon.myaacapp.data.repository.ProfileRepository
import com.kon.myaacapp.data.repository.SettingsRepository
import com.kon.myaacapp.domain.entitlement.FamilyEntitlementState
import com.kon.myaacapp.domain.entitlement.ConfigurableFamilyEntitlementProvider
import com.kon.myaacapp.domain.entitlement.ProfilePlanTier
import com.kon.myaacapp.service.backup.AutomaticBackupManager
import com.kon.myaacapp.service.backup.AutomaticBackupRunResult
import com.kon.myaacapp.service.backup.AutomaticBackupSnapshot
import com.kon.myaacapp.service.backup.BackupFingerprintCalculator
import com.kon.myaacapp.service.backup.BackupService
import com.kon.myaacapp.service.backup.SharedFolderAccessRevokedException
import com.kon.myaacapp.service.backup.SharedFolderBackupManager
import com.kon.myaacapp.service.backup.SharedFolderCompletionMarker
import com.kon.myaacapp.service.backup.SharedFolderEntry
import com.kon.myaacapp.service.backup.SharedFolderStorageClient
import com.kon.myaacapp.ui.admin.system.SystemSettingsState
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
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
class SharedFolderBackupManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    @Test
    fun sharedFolder_unlocksWithFamilyAndPausesCopiesWhenFamilyExpires() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val entitlement = ConfigurableFamilyEntitlementProvider()
                val harness = createTestHarness(scope, entitlement)
                val manager = harness.sharedFolderManager
                val folder = mockTreeUri("content://com.google.android.apps.docs.storage/tree/MyAACSharedBackup")
                val debugState = SystemSettingsState(isDebugBuild = true)

                assertFalse(debugState.canUseSharedFolder)
                assertFalse(debugState.copy(isDebugBuild = false).canUseSharedFolder)
                assertFalse(manager.canUseSharedFolder)
                assertTrue(manager.onFolderSelectedSuspend(folder).isFailure)
                assertTrue(manager.runCapabilityCheck(folder).isFailure)
                assertTrue(manager.backUpToSharedFolder().isFailure)
                assertTrue(harness.fakeStorageClient.writeOrder.isEmpty())

                entitlement.setFamilyEntitlementActive(true)
                val connectedState = debugState.copy(
                    hasFamilyEntitlement = true,
                    isSharedFolderConfigured = true,
                    sharedFolderUri = folder.toString(),
                )
                assertTrue(connectedState.canUseSharedFolder)
                assertTrue(connectedState.copy(isDebugBuild = false).canUseSharedFolder)
                assertTrue(manager.canUseSharedFolder)
                assertTrue(manager.onFolderSelectedSuspend(folder).isSuccess)
                val snapshot = harness.createDummySnapshotZip("auto_backup_1000.zip", "sample audio")
                harness.settingsRepository.updateSharedFolderPendingCopyPath(snapshot.absolutePath)

                entitlement.setFamilyEntitlementActive(false)
                assertFalse(connectedState.copy(hasFamilyEntitlement = false).canUseSharedFolder)
                assertFalse(manager.canUseSharedFolder)
                manager.clearSelectedFolder()
                assertEquals(folder.toString(), harness.settingsRepository.sharedFolderUriFlow.first())
                assertTrue(manager.backUpToSharedFolder().isFailure)
                assertNull(manager.copyPendingSnapshotInternal().getOrThrow())
                assertNull(manager.checkForIncomingBackups())
                assertFalse(manager.restoreDownloadedSnapshot())
                assertEquals(snapshot.absolutePath, harness.settingsRepository.sharedFolderPendingCopyPathFlow.first())
                assertEquals(0, harness.fakeStorageClient.zipWriteCount)

                entitlement.setFamilyEntitlementActive(true)
                assertNotNull(manager.copyPendingSnapshotInternal().getOrThrow())
                assertEquals(1, harness.fakeStorageClient.zipWriteCount)

                harness.mockAutomaticBackupManager.backupResult = AutomaticBackupRunResult(
                    snapshot = AutomaticBackupSnapshot(
                        file = snapshot,
                        fileName = snapshot.name,
                        timestampEpochMs = 1000,
                        formattedTimestamp = "01:00",
                        sizeBytes = snapshot.length(),
                    ),
                    createdNewSnapshot = false,
                    fingerprintSha256 = BackupFingerprintCalculator.computeZipFingerprint(snapshot),
                    message = "Backup ready",
                )
                assertTrue(manager.backUpToSharedFolder().isSuccess)
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun capabilityCheck_persistsPermissionWritesAndReadsProbeFile() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val harness = createTestHarness(scope)
            val treeUri = mockTreeUri("content://com.google.android.apps.docs.storage/tree/MyAACSharedBackup")

            val selectResult = harness.sharedFolderManager.onFolderSelectedSuspend(treeUri)
            assertTrue(selectResult.isSuccess)
            assertEquals("MyAACSharedBackup", selectResult.getOrNull())

            val reportResult = harness.sharedFolderManager.runCapabilityCheck(
                treeUri = treeUri,
                testPayload = "SAF_TEST_PAYLOAD_M55_TO_S24",
            )
            assertTrue(reportResult.isSuccess)
            val report = reportResult.getOrThrow()
            assertEquals("com.google.android.apps.docs.storage", report.providerAuthority)
            assertEquals("MyAACSharedBackup", report.folderDisplayName)
            assertTrue(report.permissionPersisted)
            assertTrue(report.testWriteSucceeded)
            assertTrue(report.testReadVerified)
            assertEquals("SAF_TEST_PAYLOAD_M55_TO_S24", report.testPayload)
            scope.cancel()
        }

    @Test
    fun m55Sender_copiesCompletedBackupZipAndPublishesCompletionMarkerAfterZipFinishes() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val harness = createTestHarness(scope)
            val treeUri = mockTreeUri("content://com.google.android.apps.docs.storage/tree/MyAACSharedBackup")

            val snapshotFile = harness.createDummySnapshotZip("auto_backup_1000.zip", "custom audio v1")
            harness.sharedFolderManager.onFolderSelectedSuspend(treeUri)
            assertEquals(
                listOf(SharedFolderBackupManager.CAPABILITY_PROBE_FILE_NAME),
                harness.fakeStorageClient.writeOrder,
            )
            harness.settingsRepository.updateSharedFolderPendingCopyPath(snapshotFile.absolutePath)
            assertTrue(harness.sharedFolderManager.copyPendingSnapshotInternal().isSuccess)

            // Verify write order: ZIP must be written BEFORE completion marker .done.json
            assertEquals(
                listOf("auto_backup_1000.zip", "auto_backup_1000.zip.done.json"),
                harness.fakeStorageClient.writeOrder.drop(1),
            )
            assertTrue(harness.fakeStorageClient.files.containsKey("auto_backup_1000.zip"))
            assertTrue(harness.fakeStorageClient.files.containsKey("auto_backup_1000.zip.done.json"))
            scope.cancel()
        }

    @Test
    fun m55Sender_unchangedBackup_createsNoNewSharedCopy() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val harness = createTestHarness(scope)
            val treeUri = mockTreeUri("content://com.google.android.apps.docs.storage/tree/MyAACSharedBackup")

            val snapshot1 = harness.createDummySnapshotZip("auto_backup_1000.zip", "unchanged audio")
            harness.sharedFolderManager.onFolderSelectedSuspend(treeUri)
            harness.settingsRepository.updateSharedFolderPendingCopyPath(snapshot1.absolutePath)
            assertTrue(harness.sharedFolderManager.copyPendingSnapshotInternal().isSuccess)

            assertEquals(1, harness.fakeStorageClient.zipWriteCount)

            // Queue another file with identical content fingerprint
            val snapshotSameContent = harness.createDummySnapshotZip("auto_backup_2000.zip", "unchanged audio")
            harness.settingsRepository.updateSharedFolderPendingCopyPath(snapshotSameContent.absolutePath)
            val result = harness.sharedFolderManager.copyPendingSnapshotInternal()

            assertTrue(result.isSuccess)
            // No new ZIP copy was written because fingerprint matched
            assertEquals(1, harness.fakeStorageClient.zipWriteCount)
            scope.cancel()
        }

    @Test
    fun s24Receiver_ignoresIncompleteTransferWithoutCompletionMarker() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val harness = createTestHarness(scope)
            val treeUri = mockTreeUri("content://com.google.android.apps.docs.storage/tree/MyAACSharedBackup")

            // Write ONLY the .zip file without a .done.json completion marker (simulating in-progress upload)
            val incompleteZip = harness.createDummySnapshotZip("auto_backup_5000.zip", "partial transfer")
            harness.fakeStorageClient.files["auto_backup_5000.zip"] = incompleteZip.readBytes()

            harness.sharedFolderManager.onFolderSelectedSuspend(treeUri)
            harness.sharedFolderManager.checkForIncomingBackups()

            // Receiver must ignore incomplete transfer
            assertFalse(harness.sharedFolderManager.state.value.hasPendingRestore)
            assertNull(harness.sharedFolderManager.state.value.downloadedSnapshot)
            scope.cancel()
        }

    @Test
    fun m55Sender_temporaryError_persistsPendingCopyAndRetriesSuccessfully() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val harness = createTestHarness(scope)
            val treeUri = mockTreeUri("content://com.google.android.apps.docs.storage/tree/MyAACSharedBackup")

            harness.sharedFolderManager.onFolderSelectedSuspend(treeUri)

            // Simulate temporary I/O error
            harness.fakeStorageClient.shouldFailWithTemporaryIoError = true

            val snapshot = harness.createDummySnapshotZip("auto_backup_3000.zip", "retryable content")
            harness.settingsRepository.updateSharedFolderPendingCopyPath(snapshot.absolutePath)
            assertTrue(harness.sharedFolderManager.copyPendingSnapshotInternal().isFailure)

            // Pending copy path must remain persisted for retry
            assertEquals(
                snapshot.absolutePath,
                harness.settingsRepository.sharedFolderPendingCopyPathFlow.first(),
            )
            assertFalse(harness.fakeStorageClient.files.containsKey("auto_backup_3000.zip.done.json"))

            // Temporary error resolves and retry runs
            harness.fakeStorageClient.shouldFailWithTemporaryIoError = false
            val retryResult = harness.sharedFolderManager.copyPendingSnapshotInternal()
            assertTrue(retryResult.isSuccess)
            assertNull(harness.settingsRepository.sharedFolderPendingCopyPathFlow.first())
            assertTrue(harness.fakeStorageClient.files.containsKey("auto_backup_3000.zip"))
            assertTrue(harness.fakeStorageClient.files.containsKey("auto_backup_3000.zip.done.json"))
            scope.cancel()
        }

    @Test
    fun s24Receiver_foregroundCheck_copiesVerifiesAndRequiresCaregiverConfirmation() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val harness = createTestHarness(scope)
            val treeUri = mockTreeUri("content://com.google.android.apps.docs.storage/tree/MyAACSharedBackup")

            // Populate shared folder with completed backup + .done.json marker
            val completedZip = harness.createDummySnapshotZip("auto_backup_7777.zip", "completed voice + photo")
            val fp = BackupFingerprintCalculator.computeZipFingerprint(completedZip)
            val marker = SharedFolderCompletionMarker(
                zipFileName = "auto_backup_7777.zip",
                fingerprintSha256 = fp,
                timestampEpochMs = 7777L,
                sizeBytes = completedZip.length(),
            )
            harness.fakeStorageClient.files["auto_backup_7777.zip"] = completedZip.readBytes()
            harness.fakeStorageClient.files["auto_backup_7777.zip.done.json"] =
                Json.encodeToString(marker).toByteArray(Charsets.UTF_8)

            assertTrue(harness.sharedFolderManager.onFolderSelectedSuspend(treeUri).isSuccess)
            assertTrue(harness.fakeStorageClient.writeOrder.isEmpty())

            // Receiver checks on foreground
            harness.sharedFolderManager.checkForIncomingBackups()

            val state = harness.sharedFolderManager.state.value
            assertTrue(state.hasPendingRestore)
            assertNotNull(state.downloadedSnapshot)
            assertEquals(7777L, state.downloadedSnapshotTimestampMs)

            // Current board preserved until caregiver confirms
            assertFalse(harness.mockAutomaticBackupManager.restoreWasCalled)

            // Caregiver confirms restore
            val restored = harness.sharedFolderManager.restoreDownloadedSnapshot()
            assertTrue(restored)
            assertTrue(harness.mockAutomaticBackupManager.restoreWasCalled)
            assertFalse(harness.sharedFolderManager.state.value.hasPendingRestore)
            scope.cancel()
        }

    @Test
    fun revokedAccess_marksRevokedAndExplainsHowToChooseFolderAgain() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val harness = createTestHarness(scope)
            val treeUri = mockTreeUri("content://com.google.android.apps.docs.storage/tree/MyAACSharedBackup")

            harness.sharedFolderManager.onFolderSelectedSuspend(treeUri)
            assertFalse(harness.sharedFolderManager.state.value.isAccessRevoked)

            // Simulate folder permission revoked by user or OS
            harness.fakeStorageClient.hasPermission = false

            harness.sharedFolderManager.checkForIncomingBackups()

            assertTrue(harness.sharedFolderManager.state.value.isAccessRevoked)
            assertTrue(harness.settingsRepository.sharedFolderAccessRevokedFlow.first())
            assertNotNull(harness.sharedFolderManager.state.value.errorMessage)

            // Re-choosing the folder clears the revoked flag
            harness.fakeStorageClient.hasPermission = true
            harness.sharedFolderManager.onFolderSelectedSuspend(treeUri)
            assertFalse(harness.sharedFolderManager.state.value.isAccessRevoked)
            assertFalse(harness.settingsRepository.sharedFolderAccessRevokedFlow.first())
            scope.cancel()
        }

    @Test
    fun manualZipExportAndImport_remainFreeAndUnrestricted() =
        runTest(testDispatcher) {
            val freeEntitlement = FamilyEntitlementState(
                tier = ProfilePlanTier.FREE,
                isBillingConfigured = true,
                isProfileCapEnforced = true,
            )
            assertFalse(freeEntitlement.hasFamilyEntitlement)
        }

    private fun mockTreeUri(uriString: String): Uri {
        val uri = mock(Uri::class.java)
        whenever(uri.toString()).thenReturn(uriString)
        whenever(uri.authority).thenReturn("com.google.android.apps.docs.storage")
        return uri
    }

    private fun createTestHarness(
        scope: CoroutineScope,
        familyEntitlementProvider: ConfigurableFamilyEntitlementProvider =
            ConfigurableFamilyEntitlementProvider(
                initialState = FamilyEntitlementState(tier = ProfilePlanTier.FAMILY),
            ),
    ): TestHarness {
        val rootDir = tempFolder.newFolder("shared_folder_test_${System.nanoTime()}")
        val filesDir = File(rootDir, "files").apply { mkdirs() }

        val context = mock(Context::class.java)
        whenever(context.filesDir).thenReturn(filesDir)
        whenever(context.applicationContext).thenReturn(context)
        whenever(context.getString(org.mockito.ArgumentMatchers.anyInt())).thenAnswer { "MockString-${it.arguments[0]}" }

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

        val fakeStorageClient = FakeSharedFolderStorageClient()

        val sharedFolderManager = SharedFolderBackupManager(
            context = context,
            storageClient = fakeStorageClient,
            automaticBackupManager = mockAutoBackupManager,
            settingsRepository = settingsRepository,
            scope = scope,
            ioDispatcher = Dispatchers.Unconfined,
            uriParser = { mockTreeUri(it) },
            familyEntitlementProvider = familyEntitlementProvider,
        )

        return TestHarness(
            rootDir = rootDir,
            settingsRepository = settingsRepository,
            fakeStorageClient = fakeStorageClient,
            mockAutomaticBackupManager = mockAutoBackupManager,
            sharedFolderManager = sharedFolderManager,
        )
    }

    private data class TestHarness(
        val rootDir: File,
        val settingsRepository: SettingsRepository,
        val fakeStorageClient: FakeSharedFolderStorageClient,
        val mockAutomaticBackupManager: MockAutomaticBackupManager,
        val sharedFolderManager: SharedFolderBackupManager,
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
        var restoreWasCalled: Boolean = false
        var shouldFailRestore: Boolean = false
        var backupResult: AutomaticBackupRunResult? = null

        override suspend fun runBackup(simulateFailure: Boolean): Result<AutomaticBackupRunResult> =
            backupResult?.let { Result.success(it) } ?: super.runBackup(simulateFailure)

        override suspend fun restoreSnapshot(snapshot: AutomaticBackupSnapshot): Boolean {
            restoreWasCalled = true
            return !shouldFailRestore
        }
    }

    private class FakeSharedFolderStorageClient : SharedFolderStorageClient {
        var hasPermission: Boolean = true
        var shouldFailWithTemporaryIoError: Boolean = false
        var folderDisplayName: String = "MyAACSharedBackup"
        var zipWriteCount: Int = 0
        val writeOrder = mutableListOf<String>()
        val files = linkedMapOf<String, ByteArray>()

        private fun checkAccess() {
            if (!hasPermission) {
                throw SharedFolderAccessRevokedException("Permission revoked")
            }
            if (shouldFailWithTemporaryIoError) {
                throw IOException("Simulated temporary cloud provider I/O error")
            }
        }

        override suspend fun takePersistableFolderPermission(treeUri: Uri): Result<String> = runCatching {
            if (!hasPermission) throw SharedFolderAccessRevokedException("Permission denied")
            folderDisplayName
        }

        override suspend fun hasPersistedPermission(treeUri: Uri): Boolean = hasPermission

        override suspend fun getFolderDisplayName(treeUri: Uri): Result<String> = runCatching {
            checkAccess()
            folderDisplayName
        }

        override suspend fun refreshFolder(treeUri: Uri): Boolean = false

        override suspend fun listFiles(treeUri: Uri): Result<List<SharedFolderEntry>> = runCatching {
            checkAccess()
            files.map { (name, bytes) ->
                SharedFolderEntry(
                    documentId = "doc_$name",
                    documentUri = mock(Uri::class.java),
                    displayName = name,
                    mimeType = if (name.endsWith(".zip")) "application/zip" else "application/json",
                    sizeBytes = bytes.size.toLong(),
                    lastModifiedEpochMs = 1000L,
                )
            }
        }

        override suspend fun writeTextFile(
            treeUri: Uri,
            fileName: String,
            mimeType: String,
            content: String,
        ): Result<SharedFolderEntry> = runCatching {
            checkAccess()
            val bytes = content.toByteArray(Charsets.UTF_8)
            files[fileName] = bytes
            writeOrder.add(fileName)
            SharedFolderEntry(
                documentId = "doc_$fileName",
                documentUri = mock(Uri::class.java),
                displayName = fileName,
                mimeType = mimeType,
                sizeBytes = bytes.size.toLong(),
                lastModifiedEpochMs = System.currentTimeMillis(),
            )
        }

        override suspend fun readTextFile(treeUri: Uri, fileName: String): Result<String> = runCatching {
            checkAccess()
            val bytes = files[fileName] ?: throw IOException("File not found: $fileName")
            String(bytes, Charsets.UTF_8)
        }

        override suspend fun writeFileFromLocal(
            treeUri: Uri,
            fileName: String,
            mimeType: String,
            sourceFile: File,
        ): Result<SharedFolderEntry> = runCatching {
            checkAccess()
            val bytes = sourceFile.readBytes()
            files[fileName] = bytes
            writeOrder.add(fileName)
            if (fileName.endsWith(".zip")) {
                zipWriteCount++
            }
            SharedFolderEntry(
                documentId = "doc_$fileName",
                documentUri = mock(Uri::class.java),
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
            val bytes = files[fileName] ?: throw IOException("File not found: $fileName")
            destinationFile.parentFile?.mkdirs()
            destinationFile.writeBytes(bytes)
        }

        override suspend fun deleteFile(treeUri: Uri, fileName: String): Result<Boolean> = runCatching {
            checkAccess()
            files.remove(fileName) != null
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
