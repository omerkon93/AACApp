package com.kon.myaacapp

import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.content.res.AssetManager
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.kon.myaacapp.data.local.AACDatabase
import com.kon.myaacapp.data.local.dao.AACTileDao
import com.kon.myaacapp.data.repository.AACRepository
import com.kon.myaacapp.data.repository.ProfileRepository
import com.kon.myaacapp.data.repository.SettingsRepository
import com.kon.myaacapp.domain.entitlement.ConfigurableFamilyEntitlementProvider
import com.kon.myaacapp.domain.model.TileDefinition
import com.kon.myaacapp.domain.model.TileLayoutState
import com.kon.myaacapp.domain.model.TileType
import com.kon.myaacapp.domain.model.UserProfile
import com.kon.myaacapp.domain.role.AppActorRole
import com.kon.myaacapp.domain.role.RoleAccessDeniedException
import com.kon.myaacapp.domain.role.RoleSessionManager
import com.kon.myaacapp.domain.service.BackupManager
import com.kon.myaacapp.service.backup.AutomaticBackupManager
import com.kon.myaacapp.service.backup.BackupFingerprintCalculator
import com.kon.myaacapp.service.backup.BackupService
import com.kon.myaacapp.service.backup.BoardPublicationRecord
import com.kon.myaacapp.service.backup.BoardSharingManager
import com.kon.myaacapp.service.backup.ChildBoardSyncStatus
import com.kon.myaacapp.service.backup.ChildBoardUpdateOutcome
import com.kon.myaacapp.service.backup.ScopedProfilePackageService
import com.kon.myaacapp.service.backup.SharedFolderBackupManager
import com.kon.myaacapp.service.backup.SharedFolderCompletionMarker
import com.kon.myaacapp.service.backup.SharedFolderEntry
import com.kon.myaacapp.service.backup.SharedFolderStorageClient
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
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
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
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class BoardSharingAndScopedUpdateTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    @Test
    fun mobileDataOptInPublishesToAuthorizedFolderAndTheNativeChildCanReadIt() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val cloud = InMemorySharedCloudFolder()
                val nativeFolder = "content://com.google.android.apps.docs.storage/tree/FamilyBoardFolder"
                val directFolder = "myaac-googledrive://folder/chosen?name=FamilyBoardFolder&account=caregiver"
                val profileId = "mobile_board"
                val caregiver = createDeviceStack("mobile-publisher", cloud, scope, AppActorRole.CAREGIVER, true)
                caregiver.sharedFolderBackupManager.onFolderSelectedSuspend(mockTreeUri(nativeFolder)).getOrThrow()
                val archive = createTherapistArchiveWithMedia(
                    profileId = profileId,
                    profileName = "Mobile Board",
                    tileId = "mobile_tile",
                    tileLabel = "Mobile label",
                    imageBytes = byteArrayOf(1, 2, 3),
                    audioBytes = byteArrayOf(4, 5, 6),
                )
                caregiver.boardSharingManager.importTherapistProfileFromStream(archive.inputStream()).getOrThrow()
                assertEquals(1L, caregiver.boardSharingManager.publishBoard(profileId).getOrThrow().revision)

                caregiver.settingsRepository.updateGoogleDriveBoardUpload(true, directFolder)
                val directPublication = caregiver.boardSharingManager.publishBoard(profileId).getOrThrow()
                assertEquals(2L, directPublication.revision)
                assertEquals(directFolder, cloud.writeFolders[directPublication.archiveFileName])
                assertEquals(2, cloud.files.keys.count { it.startsWith(BoardPublicationRecord.RECORD_PREFIX) })

                val child = createDeviceStack("mobile-child", cloud, scope, AppActorRole.CAREGIVER, true)
                child.boardSharingManager.onChildFolderSelected(mockTreeUri(nativeFolder)).getOrThrow()
                child.boardSharingManager.assignChildProfile(profileId, "Mobile Board").getOrThrow()
                child.roleSessionManager.enterChildMode()
                val outcome = child.boardSharingManager.getLatestBoardForChild()
                assertTrue(outcome is ChildBoardUpdateOutcome.Updated)
                assertEquals(2L, (outcome as ChildBoardUpdateOutcome.Updated).revision)

                caregiver.settingsRepository.updateGoogleDriveBoardUpload(false)
                val nativePublication = caregiver.boardSharingManager.publishBoard(profileId).getOrThrow()
                assertEquals(3L, nativePublication.revision)
                assertEquals(nativeFolder, cloud.writeFolders[nativePublication.archiveFileName])
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun therapistImportAndPublishWithMedia_updatesAssignedChildProfileAndPreservesOtherProfilesSettingsAndSelection() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val cloudFolder = InMemorySharedCloudFolder()
                val folderUriStr = "content://com.google.android.apps.docs.storage/tree/FamilyBoardFolder"
                val folderUri = mockTreeUri(folderUriStr)

                // 1. Caregiver device setup
                val caregiver = createDeviceStack(
                    name = "caregiver_1",
                    cloudFolder = cloudFolder,
                    scope = scope,
                    initialRole = AppActorRole.CAREGIVER,
                    hasFamily = true,
                )
                caregiver.sharedFolderBackupManager.onFolderSelectedSuspend(folderUri).getOrThrow()

                val caregiverExistingProfile = UserProfile(
                    profileId = "caregiver_other",
                    profileName = "Caregiver Local",
                    activeLanguageCode = "he",
                    layout = mapOf("0" to TileLayoutState(tileId = "keep_tile", cellIndex = 0)),
                )
                caregiver.writeProfile(caregiverExistingProfile)
                caregiver.settingsRepository.updateGridColumns(6)

                // Create a therapist profile ZIP containing a custom image & custom recording
                val therapistZip = createTherapistArchiveWithMedia(
                    profileId = "child_noa_id",
                    profileName = "Noa",
                    tileId = "tile_juice",
                    tileLabel = "Apple Juice (Therapist Draft)",
                    imageBytes = byteArrayOf(10, 20, 30, 40),
                    audioBytes = byteArrayOf(50, 60, 70, 80, 90),
                )

                // Caregiver imports therapist profile for review -> must NOT auto-publish or alter other profiles/settings
                val imported = caregiver.boardSharingManager.importTherapistProfileFromStream(
                    inputStream = therapistZip.inputStream(),
                    fileNameHint = therapistZip.name,
                ).getOrThrow()

                assertEquals("child_noa_id", imported.profileId)
                assertEquals(6, caregiver.settingsRepository.gridColumnsFlow.first())
                assertTrue(
                    caregiver.profileRepository.profiles.value.any { it.profileId == "caregiver_other" },
                )
                assertTrue(
                    "Importing therapist profile must not auto-publish to shared folder",
                    cloudFolder.files.keys.none { it.startsWith(BoardPublicationRecord.RECORD_PREFIX) },
                )

                // Caregiver reviews/edits the tile label and explicitly publishes the approved board
                caregiver.updateUserTileLabel(
                    lang = "he",
                    tileId = "tile_juice",
                    newLabel = "Apple Juice (Approved)",
                )
                val pubRecord = caregiver.boardSharingManager.publishBoard("child_noa_id").getOrThrow()
                assertEquals(1L, pubRecord.revision)
                assertEquals("child_noa_id", pubRecord.profileId)

                // Verify archive was uploaded BEFORE the publication record JSON
                val archiveIdx = cloudFolder.writeOrder.indexOf(pubRecord.archiveFileName)
                val recordName = BoardPublicationRecord.recordFileNameForProfile("child_noa_id")
                val recordIdx = cloudFolder.writeOrder.indexOf(recordName)
                assertTrue("Archive ZIP must be written before publication record", archiveIdx in 0 until recordIdx)

                // 2. Child device setup: has its own sibling profile + custom app settings + active selection on sibling
                val child = createDeviceStack(
                    name = "child_device",
                    cloudFolder = cloudFolder,
                    scope = scope,
                    initialRole = AppActorRole.CAREGIVER,
                    hasFamily = true,
                )
                val siblingProfile = UserProfile(
                    profileId = "sibling_dan_id",
                    profileName = "Dan",
                    activeLanguageCode = "en",
                    layout = mapOf("0" to TileLayoutState(tileId = "dan_ball", cellIndex = 0)),
                )
                val initialChildNoa = UserProfile(
                    profileId = "child_noa_id",
                    profileName = "Noa",
                    activeLanguageCode = "he",
                    layout = emptyMap(),
                )
                child.writeProfile(siblingProfile)
                child.writeProfile(initialChildNoa)
                child.settingsRepository.updateActiveProfileId("sibling_dan_id")
                child.settingsRepository.updateSelectedCustomProfileId("sibling_dan_id")
                child.settingsRepository.updateGridColumns(5)
                child.settingsRepository.updateGridRows(4)
                child.settingsRepository.updateSpeakOnTilePress(false)
                child.settingsRepository.updateInterfaceLanguageCode("en")

                // Caregiver connects child device to folder in read-only mode and assigns Noa's profileId
                child.boardSharingManager.onChildFolderSelected(folderUri).getOrThrow()
                assertFalse(
                    "Child folder permission must be persisted read-only without write access",
                    child.storageClient.hasPersistedPermission(folderUri, writeRequired = true),
                )
                assertTrue(
                    child.storageClient.hasPersistedPermission(folderUri, writeRequired = false),
                )
                child.boardSharingManager.assignChildProfile("child_noa_id", "Noa").getOrThrow()

                // Lock into CHILD mode and run "Get latest board"
                child.roleSessionManager.enterChildMode()
                assertTrue(child.boardSharingManager.childState.value.isSetupComplete)

                val outcome = child.boardSharingManager.getLatestBoardForChild()
                assertTrue("Expected Updated outcome, got $outcome", outcome is ChildBoardUpdateOutcome.Updated)
                assertEquals(1L, (outcome as ChildBoardUpdateOutcome.Updated).revision)

                // Verify assigned profile layout + custom image + custom recording were applied
                val updatedNoa = child.profileRepository.profiles.value.first { it.profileId == "child_noa_id" }
                assertEquals("tile_juice", updatedNoa.layout["0"]?.tileId)

                val updatedJuiceDef = child.aacRepository.baseDefinitions.value.first {
                    it.id == "tile_juice" && it.languageCode == "he"
                }
                assertEquals("Apple Juice (Approved)", updatedJuiceDef.label)
                assertNotNull(updatedJuiceDef.imageUri)
                assertNotNull(updatedJuiceDef.audioUri)
                assertArrayEquals(byteArrayOf(10, 20, 30, 40), File(updatedJuiceDef.imageUri!!).readBytes())
                assertArrayEquals(byteArrayOf(50, 60, 70, 80, 90), File(updatedJuiceDef.audioUri!!).readBytes())

                // Verify sibling profile, app settings, and active profile selection were left completely untouched!
                val untouchedDan = child.profileRepository.profiles.value.first { it.profileId == "sibling_dan_id" }
                assertEquals("dan_ball", untouchedDan.layout["0"]?.tileId)
                assertEquals("sibling_dan_id", child.settingsRepository.activeProfileIdFlow.first())
                assertEquals("sibling_dan_id", child.settingsRepository.selectedCustomProfileIdFlow.first())
                assertEquals(5, child.settingsRepository.gridColumnsFlow.first())
                assertEquals(4, child.settingsRepository.gridRowsFlow.first())
                assertFalse(child.settingsRepository.speakOnTilePressFlow.first())
                assertEquals("en", child.settingsRepository.interfaceLanguageCodeFlow.first())
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun updateForAnotherProfile_sameDisplayName_andNewerFullBackup_areIgnoredByChild() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val cloudFolder = InMemorySharedCloudFolder()
                val folderUriStr = "content://com.google.android.apps.docs.storage/tree/FamilyBoardFolder"
                val folderUri = mockTreeUri(folderUriStr)

                val caregiver = createDeviceStack(
                    name = "caregiver_other_pub",
                    cloudFolder = cloudFolder,
                    scope = scope,
                    initialRole = AppActorRole.CAREGIVER,
                    hasFamily = true,
                )
                caregiver.sharedFolderBackupManager.onFolderSelectedSuspend(folderUri).getOrThrow()

                // Publish a board for a DIFFERENT profileId that happens to share the exact same display name "Noa"!
                val sameNameDifferentId = UserProfile(
                    profileId = "different_profile_id_999",
                    profileName = "Noa",
                    activeLanguageCode = "he",
                    layout = mapOf("0" to TileLayoutState(tileId = "wrong_profile_tile", cellIndex = 0)),
                )
                caregiver.writeProfile(sameNameDifferentId)
                caregiver.writeUserTiles(
                    lang = "he",
                    tiles = listOf(
                        TileDefinition(
                            id = "wrong_profile_tile",
                            label = "Wrong Profile Tile",
                            ttsText = "Wrong Profile Tile",
                            languageCode = "he",
                        ),
                    ),
                )
                caregiver.boardSharingManager.publishBoard("different_profile_id_999").getOrThrow()

                // Also place a newer full automatic backup + .done.json marker in the same shared folder!
                val fullBackupZip = File(caregiver.filesDir, "auto_backup_9999999.zip")
                ZipOutputStream(FileOutputStream(fullBackupZip)).use { zos ->
                    zos.putNextEntry(ZipEntry("profiles/profile_assigned_noa_id.json"))
                    zos.write(
                        json.encodeToString(
                            UserProfile(
                                profileId = "assigned_noa_id",
                                profileName = "Noa",
                                activeLanguageCode = "he",
                                layout = mapOf("0" to TileLayoutState(tileId = "unapproved_backup_tile", cellIndex = 0)),
                            ),
                        ).toByteArray(Charsets.UTF_8),
                    )
                    zos.closeEntry()
                }
                val fp = BackupFingerprintCalculator.computeZipFingerprint(fullBackupZip)
                cloudFolder.files["auto_backup_9999999.zip"] = fullBackupZip.readBytes()
                cloudFolder.files["auto_backup_9999999.zip.done.json"] = json.encodeToString(
                    SharedFolderCompletionMarker(
                        zipFileName = "auto_backup_9999999.zip",
                        timestampEpochMs = 9_999_999L,
                        sizeBytes = fullBackupZip.length(),
                        fingerprintSha256 = fp,
                    ),
                ).toByteArray(Charsets.UTF_8)

                // Child device assigned to "assigned_noa_id"
                val child = createDeviceStack(
                    name = "child_strict_id",
                    cloudFolder = cloudFolder,
                    scope = scope,
                    initialRole = AppActorRole.CAREGIVER,
                    hasFamily = true,
                )
                val originalChildProfile = UserProfile(
                    profileId = "assigned_noa_id",
                    profileName = "Noa",
                    activeLanguageCode = "he",
                    layout = mapOf("0" to TileLayoutState(tileId = "safe_original_tile", cellIndex = 0)),
                )
                child.writeProfile(originalChildProfile)
                child.boardSharingManager.onChildFolderSelected(folderUri).getOrThrow()
                child.boardSharingManager.assignChildProfile("assigned_noa_id", "Noa").getOrThrow()
                child.roleSessionManager.enterChildMode()

                val outcome = child.boardSharingManager.getLatestBoardForChild()
                assertTrue(
                    "Child must ignore both other profileId (same display name) and full backup files",
                    outcome is ChildBoardUpdateOutcome.AlreadyUpToDate,
                )
                assertEquals(0, child.storageClient.archiveReadCount)
                val currentProfile = child.profileRepository.profiles.value.first { it.profileId == "assigned_noa_id" }
                assertEquals("safe_original_tile", currentProfile.layout["0"]?.tileId)
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun interruptedOrCorruptDownload_andMidCommitFailure_preserveChildCurrentBoardAndMedia() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val cloudFolder = InMemorySharedCloudFolder()
                val folderUriStr = "content://com.google.android.apps.docs.storage/tree/FamilyBoardFolder"
                val folderUri = mockTreeUri(folderUriStr)

                val caregiver = createDeviceStack(
                    name = "caregiver_safety",
                    cloudFolder = cloudFolder,
                    scope = scope,
                    initialRole = AppActorRole.CAREGIVER,
                    hasFamily = true,
                )
                caregiver.sharedFolderBackupManager.onFolderSelectedSuspend(folderUri).getOrThrow()

                // Publish Revision 1
                val rev1Zip = createTherapistArchiveWithMedia(
                    profileId = "child_safe_id",
                    profileName = "Maya",
                    tileId = "tile_cookie",
                    tileLabel = "Cookie v1",
                    imageBytes = byteArrayOf(1, 1, 1, 1),
                    audioBytes = byteArrayOf(2, 2, 2, 2),
                )
                caregiver.boardSharingManager.importTherapistProfileFromStream(rev1Zip.inputStream()).getOrThrow()
                caregiver.boardSharingManager.publishBoard("child_safe_id").getOrThrow()

                val child = createDeviceStack(
                    name = "child_safety",
                    cloudFolder = cloudFolder,
                    scope = scope,
                    initialRole = AppActorRole.CAREGIVER,
                    hasFamily = true,
                )
                child.boardSharingManager.onChildFolderSelected(folderUri).getOrThrow()
                child.boardSharingManager.assignChildProfile("child_safe_id", "Maya").getOrThrow()
                child.roleSessionManager.enterChildMode()

                // Apply Revision 1 cleanly first
                val rev1Outcome = child.boardSharingManager.getLatestBoardForChild()
                assertTrue(rev1Outcome is ChildBoardUpdateOutcome.Updated)
                assertEquals(1L, (rev1Outcome as ChildBoardUpdateOutcome.Updated).revision)

                // Publish Revision 2 with updated label & media
                val rev2Zip = createTherapistArchiveWithMedia(
                    profileId = "child_safe_id",
                    profileName = "Maya",
                    tileId = "tile_cookie",
                    tileLabel = "Cookie v2",
                    imageBytes = byteArrayOf(9, 9, 9, 9, 9),
                    audioBytes = byteArrayOf(8, 8, 8, 8, 8),
                )
                caregiver.boardSharingManager.importTherapistProfileFromStream(rev2Zip.inputStream()).getOrThrow()
                val rev2Record = caregiver.boardSharingManager.publishBoard("child_safe_id").getOrThrow()
                assertEquals(2L, rev2Record.revision)

                // Failure A: Interrupted / truncated download
                val truncatedOutcome = child.boardSharingManager.getLatestBoardForChild(
                    downloadInterceptorForTest = { downloadedFile ->
                        val half = downloadedFile.readBytes().copyOf(20)
                        downloadedFile.writeBytes(half)
                    },
                )
                assertTrue(truncatedOutcome is ChildBoardUpdateOutcome.Failed)
                assertChildStillHasRev1(child)

                // Failure B: Corrupt bytes (same file size, bad SHA-256)
                val corruptOutcome = child.boardSharingManager.getLatestBoardForChild(
                    downloadInterceptorForTest = { downloadedFile ->
                        val bytes = downloadedFile.readBytes()
                        bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 0xFF).toByte()
                        downloadedFile.writeBytes(bytes)
                    },
                )
                assertTrue(corruptOutcome is ChildBoardUpdateOutcome.Failed)
                assertChildStillHasRev1(child)

                // Failure C: Mid-commit I/O exception triggers atomic rollback
                val midCommitOutcome = child.boardSharingManager.getLatestBoardForChild(
                    onCommitStepForTest = {
                        throw IOException("Simulated disk full mid-commit")
                    },
                )
                assertTrue(midCommitOutcome is ChildBoardUpdateOutcome.Failed)
                assertChildStillHasRev1(child)

                // Clean retry applies Revision 2!
                val cleanRev2Outcome = child.boardSharingManager.getLatestBoardForChild()
                assertTrue(cleanRev2Outcome is ChildBoardUpdateOutcome.Updated)
                assertEquals(2L, (cleanRev2Outcome as ChildBoardUpdateOutcome.Updated).revision)

                val defV2 = child.aacRepository.baseDefinitions.value.first {
                    it.id == "tile_cookie" && it.languageCode == "he"
                }
                assertEquals("Cookie v2", defV2.label)
                assertArrayEquals(byteArrayOf(9, 9, 9, 9, 9), File(defV2.imageUri!!).readBytes())
                assertArrayEquals(byteArrayOf(8, 8, 8, 8, 8), File(defV2.audioUri!!).readBytes())
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun publicationAlreadyOnPublisherAndChildCanApplyAfterFolderListingBecomesStale() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val cloudFolder = InMemorySharedCloudFolder()
                val folderUriStr = "content://com.google.android.apps.docs.storage/tree/FamilyBoardFolder"
                val folderUri = mockTreeUri(folderUriStr)

                val caregiver = createDeviceStack(
                    name = "caregiver_repeat",
                    cloudFolder = cloudFolder,
                    scope = scope,
                    initialRole = AppActorRole.CAREGIVER,
                    hasFamily = true,
                )
                caregiver.sharedFolderBackupManager.onFolderSelectedSuspend(folderUri).getOrThrow()

                val zip = createTherapistArchiveWithMedia(
                    profileId = "child_repeat_id",
                    profileName = "ori",
                    tileId = "tile_water",
                    tileLabel = "Water",
                    imageBytes = byteArrayOf(3, 4, 5),
                    audioBytes = byteArrayOf(6, 7, 8),
                )
                caregiver.boardSharingManager.importTherapistProfileFromStream(zip.inputStream()).getOrThrow()
                val publication = caregiver.boardSharingManager.publishBoard("child_repeat_id").getOrThrow()
                caregiver.boardSharingManager.onChildFolderSelected(folderUri).getOrThrow()
                caregiver.boardSharingManager.assignChildProfile("child_repeat_id", "ori").getOrThrow()
                assertEquals(
                    ChildBoardSyncStatus.ALREADY_UP_TO_DATE,
                    caregiver.boardSharingManager.checkChildUpdateAvailability(),
                )
                assertEquals(0, caregiver.storageClient.archiveReadCount)

                val child = createDeviceStack(
                    name = "child_repeat",
                    cloudFolder = cloudFolder,
                    scope = scope,
                    initialRole = AppActorRole.CAREGIVER,
                    hasFamily = true,
                )
                child.boardSharingManager.onChildFolderSelected(folderUri).getOrThrow()
                child.boardSharingManager.assignChildProfile("child_repeat_id", "ori").getOrThrow()
                child.roleSessionManager.enterChildMode()

                assertEquals(
                    ChildBoardSyncStatus.UPDATE_AVAILABLE,
                    child.boardSharingManager.checkChildUpdateAvailability(),
                )
                child.storageClient.hiddenListedFile = publication.archiveFileName
                val first = child.boardSharingManager.getLatestBoardForChild()
                assertTrue(first is ChildBoardUpdateOutcome.Updated)
                assertEquals(1, child.storageClient.archiveReadCount)

                val second = child.boardSharingManager.getLatestBoardForChild()
                assertTrue(second is ChildBoardUpdateOutcome.AlreadyUpToDate)
                assertEquals(1L, (second as ChildBoardUpdateOutcome.AlreadyUpToDate).revision)
                assertEquals(
                    "Repeated update must not re-download the archive",
                    1,
                    child.storageClient.archiveReadCount,
                )
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun childRole_cannotPublishSetupFolderOrRunFullRestore() =
        runTest(testDispatcher) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val cloudFolder = InMemorySharedCloudFolder()
                val folderUriStr = "content://com.google.android.apps.docs.storage/tree/FamilyBoardFolder"
                val folderUri = mockTreeUri(folderUriStr)

                val device = createDeviceStack(
                    name = "role_enforced_device",
                    cloudFolder = cloudFolder,
                    scope = scope,
                    initialRole = AppActorRole.CAREGIVER,
                    hasFamily = true,
                )
                device.sharedFolderBackupManager.onFolderSelectedSuspend(folderUri).getOrThrow()

                val profile = UserProfile(
                    profileId = "p_child",
                    profileName = "Child",
                    activeLanguageCode = "he",
                )
                device.writeProfile(profile)

                // Switch into CHILD role
                device.roleSessionManager.enterChildMode()
                assertEquals(AppActorRole.CHILD, device.roleSessionManager.currentRole.value)

                // 1. Child trying to publish a board -> rejected with RoleAccessDeniedException
                val publishAttempt = device.boardSharingManager.publishBoard("p_child")
                assertTrue(publishAttempt.isFailure)
                assertTrue(publishAttempt.exceptionOrNull() is RoleAccessDeniedException)
                assertTrue(
                    cloudFolder.files.keys.none { it.startsWith(BoardPublicationRecord.RECORD_PREFIX) },
                )

                // 2. Child trying to configure folder or assign profile -> rejected
                assertTrue(
                    device.boardSharingManager.onChildFolderSelected(folderUri)
                        .exceptionOrNull() is RoleAccessDeniedException,
                )
                assertTrue(
                    device.boardSharingManager.assignChildProfile("p_child", "Child")
                        .exceptionOrNull() is RoleAccessDeniedException,
                )

                // 3. Child trying to back up or run full restore from SharedFolderBackupManager -> rejected
                val sharedBackupAttempt = device.sharedFolderBackupManager.backUpToSharedFolder()
                assertTrue(sharedBackupAttempt.isFailure)
                assertTrue(sharedBackupAttempt.exceptionOrNull() is RoleAccessDeniedException)
                assertFalse(device.sharedFolderBackupManager.restoreDownloadedSnapshot())

                // 4. Child trying to run full BackupManager.importDatabase -> rejected
                val application = mock(Application::class.java)
                whenever(application.getString(anyInt())).thenReturn("Blocked")
                val backupManager = BackupManager(
                    application = application,
                    backupService = device.backupService,
                    repository = device.aacRepository,
                    profileRepository = device.profileRepository,
                    scope = scope,
                    roleSessionManager = device.roleSessionManager,
                )
                backupManager.importDatabase(folderUri, mock(ContentResolver::class.java))
                val importResult = backupManager.result.value
                assertNotNull(importResult)
                assertFalse(importResult!!.isSuccess)
            } finally {
                scope.cancel()
            }
        }

    private fun assertChildStillHasRev1(child: DeviceTestStack) {
        assertEquals(1L, child.boardSharingManager.childState.value.appliedRevision)
        val def = child.aacRepository.baseDefinitions.value.first {
            it.id == "tile_cookie" && it.languageCode == "he"
        }
        assertEquals("Cookie v1", def.label)
        assertArrayEquals(byteArrayOf(1, 1, 1, 1), File(def.imageUri!!).readBytes())
        assertArrayEquals(byteArrayOf(2, 2, 2, 2), File(def.audioUri!!).readBytes())
    }

    private fun createTherapistArchiveWithMedia(
        profileId: String,
        profileName: String,
        tileId: String,
        tileLabel: String,
        imageBytes: ByteArray,
        audioBytes: ByteArray,
    ): File {
        val outZip = tempFolder.newFile("therapist_${profileId}_${System.nanoTime()}.zip")
        val profile = UserProfile(
            profileId = profileId,
            profileName = profileName,
            activeLanguageCode = "he",
            layout = mapOf(
                "0" to TileLayoutState(
                    tileId = tileId,
                    cellIndex = 0,
                ),
            ),
        )
        val tileDef = TileDefinition(
            id = tileId,
            label = tileLabel,
            ttsText = tileLabel,
            imageUri = "images/${tileId}.png",
            audioUri = "audio_tiles/he/${tileId}.wav",
            languageCode = "he",
            type = TileType.BASIC,
            isCustomAudio = true,
        )
        ZipOutputStream(FileOutputStream(outZip)).use { zos ->
            zos.putNextEntry(ZipEntry("profiles/profile_$profileId.json"))
            zos.write(json.encodeToString(profile).toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("tiles/he/export_user_defined.json"))
            zos.write(json.encodeToString(listOf(tileDef)).toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("images/${tileId}.png"))
            zos.write(imageBytes)
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("audio_tiles/he/${tileId}.wav"))
            zos.write(audioBytes)
            zos.closeEntry()
        }
        return outZip
    }

    private suspend fun createDeviceStack(
        name: String,
        cloudFolder: InMemorySharedCloudFolder,
        scope: CoroutineScope,
        initialRole: AppActorRole,
        hasFamily: Boolean,
    ): DeviceTestStack {
        val filesDir = tempFolder.newFolder("${name}_files")
        val cacheDir = tempFolder.newFolder("${name}_cache")
        val context = mock(Context::class.java)
        val assetManager = mock(AssetManager::class.java)
        whenever(context.filesDir).thenReturn(filesDir)
        whenever(context.cacheDir).thenReturn(cacheDir)
        whenever(context.applicationContext).thenReturn(context)
        whenever(context.assets).thenReturn(assetManager)
        whenever(context.getString(anyInt())).thenReturn("Localized Message")

        val assetBytes = resolveAssetFile("initial_data.zip").readBytes()
        doAnswer { ByteArrayInputStream(assetBytes) }.whenever(assetManager).open(anyString())

        val settingsRepository = SettingsRepository(context, InMemoryDataStore())
        val entitlement = ConfigurableFamilyEntitlementProvider(
            initialState = com.kon.myaacapp.domain.entitlement.FamilyEntitlementState(
                tier = if (hasFamily) {
                    com.kon.myaacapp.domain.entitlement.ProfilePlanTier.FAMILY
                } else {
                    com.kon.myaacapp.domain.entitlement.ProfilePlanTier.FREE
                },
            ),
        )
        val roleSessionManager = RoleSessionManager(initialRole = initialRole)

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

        val autoBackupManager = AutomaticBackupManager(
            context = context,
            backupService = backupService,
            profileRepository = profileRepository,
            aacRepository = aacRepository,
            settingsRepository = settingsRepository,
            scope = scope,
            familyEntitlementProvider = entitlement,
        )

        val storageClient = StrictPermissionFakeStorageClient(cloudFolder)
        val uriParser: (String) -> Uri = { raw -> mockTreeUri(raw) }

        val sharedFolderBackupManager = SharedFolderBackupManager(
            context = context,
            storageClient = storageClient,
            automaticBackupManager = autoBackupManager,
            settingsRepository = settingsRepository,
            scope = scope,
            familyEntitlementProvider = entitlement,
            roleSessionManager = roleSessionManager,
            ioDispatcher = Dispatchers.Unconfined,
            uriParser = uriParser,
        )

        val scopedService = ScopedProfilePackageService(
            context = context,
            profileRepository = profileRepository,
            aacRepository = aacRepository,
            database = database,
            ioDispatcher = Dispatchers.Unconfined,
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
            ioDispatcher = Dispatchers.Unconfined,
            uriParser = uriParser,
        )

        return DeviceTestStack(
            filesDir = filesDir,
            settingsRepository = settingsRepository,
            profileRepository = profileRepository,
            aacRepository = aacRepository,
            backupService = backupService,
            storageClient = storageClient,
            roleSessionManager = roleSessionManager,
            sharedFolderBackupManager = sharedFolderBackupManager,
            boardSharingManager = boardSharingManager,
        )
    }

    private inner class DeviceTestStack(
        val filesDir: File,
        val settingsRepository: SettingsRepository,
        val profileRepository: ProfileRepository,
        val aacRepository: AACRepository,
        val backupService: BackupService,
        val storageClient: StrictPermissionFakeStorageClient,
        val roleSessionManager: RoleSessionManager,
        val sharedFolderBackupManager: SharedFolderBackupManager,
        val boardSharingManager: BoardSharingManager,
    ) {
        suspend fun writeProfile(profile: UserProfile) {
            val f = File(filesDir, "profiles/profile_${profile.profileId}.json")
            f.parentFile?.mkdirs()
            f.writeText(json.encodeToString(profile), Charsets.UTF_8)
            profileRepository.reload()
        }

        suspend fun writeUserTiles(lang: String, tiles: List<TileDefinition>) {
            val f = File(filesDir, "tiles/$lang/export_user_defined.json")
            f.parentFile?.mkdirs()
            f.writeText(json.encodeToString(tiles), Charsets.UTF_8)
            aacRepository.reload()
        }

        suspend fun updateUserTileLabel(lang: String, tileId: String, newLabel: String) {
            val f = File(filesDir, "tiles/$lang/export_user_defined.json")
            val existing = json.decodeFromString<List<TileDefinition>>(f.readText())
            val updated = existing.map {
                if (it.id == tileId) it.copy(label = newLabel, ttsText = newLabel) else it
            }
            f.writeText(json.encodeToString(updated), Charsets.UTF_8)
            aacRepository.reload()
        }
    }

    private class InMemorySharedCloudFolder {
        val files = linkedMapOf<String, ByteArray>()
        val writeOrder = mutableListOf<String>()
        val writeFolders = mutableMapOf<String, String>()
    }

    /**
     * Enforces read-only vs read-write persisted URI permissions per device!
     * If a device took read-only permission (`writeRequired == false`), any attempt
     * to call `writeTextFile`, `writeFileFromLocal`, or `deleteFile` throws `SecurityException`.
     */
    private class StrictPermissionFakeStorageClient(
        private val cloud: InMemorySharedCloudFolder,
    ) : SharedFolderStorageClient {
        private var readGranted = false
        private var writeGranted = false
        var archiveReadCount = 0
        var hiddenListedFile: String? = null

        override suspend fun takePersistableFolderPermission(
            treeUri: Uri,
            writeRequired: Boolean,
        ): Result<String> = runCatching {
            readGranted = true
            writeGranted = writeRequired
            "FamilyBoardFolder"
        }

        override suspend fun takePersistableFolderPermission(treeUri: Uri): Result<String> =
            takePersistableFolderPermission(treeUri, writeRequired = true)

        override suspend fun hasPersistedPermission(treeUri: Uri, writeRequired: Boolean): Boolean {
            return if (writeRequired) readGranted && writeGranted else readGranted
        }

        override suspend fun hasPersistedPermission(treeUri: Uri): Boolean =
            hasPersistedPermission(treeUri, writeRequired = true)

        override suspend fun getFolderDisplayName(treeUri: Uri): Result<String> =
            Result.success("FamilyBoardFolder")

        override suspend fun refreshFolder(treeUri: Uri): Boolean = true

        override suspend fun listFiles(treeUri: Uri): Result<List<SharedFolderEntry>> = runCatching {
            if (!readGranted) throw SecurityException("Read permission not granted")
            cloud.files.filterKeys { it != hiddenListedFile }.map { (name, bytes) ->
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
            if (!writeGranted) throw SecurityException("Read-only folder access cannot write $fileName")
            val bytes = content.toByteArray(Charsets.UTF_8)
            cloud.files[fileName] = bytes
            cloud.writeOrder += fileName
            cloud.writeFolders[fileName] = treeUri.toString()
            SharedFolderEntry("doc_$fileName", mock(Uri::class.java), fileName, mimeType, bytes.size.toLong(), 1_000L)
        }

        override suspend fun readTextFile(treeUri: Uri, fileName: String): Result<String> = runCatching {
            if (!readGranted) throw SecurityException("Read permission not granted")
            val bytes = cloud.files[fileName] ?: throw IOException("Missing $fileName")
            String(bytes, Charsets.UTF_8)
        }

        override suspend fun writeFileFromLocal(
            treeUri: Uri,
            fileName: String,
            mimeType: String,
            sourceFile: File,
        ): Result<SharedFolderEntry> = runCatching {
            if (!writeGranted) throw SecurityException("Read-only folder access cannot write $fileName")
            val bytes = sourceFile.readBytes()
            cloud.files[fileName] = bytes
            cloud.writeOrder += fileName
            cloud.writeFolders[fileName] = treeUri.toString()
            SharedFolderEntry("doc_$fileName", mock(Uri::class.java), fileName, mimeType, bytes.size.toLong(), 1_000L)
        }

        override suspend fun readFileToLocal(
            treeUri: Uri,
            fileName: String,
            destinationFile: File,
        ): Result<Unit> = runCatching {
            if (!readGranted) throw SecurityException("Read permission not granted")
            if (fileName == hiddenListedFile) {
                hiddenListedFile = null
                throw IOException("Provider has a stale listing for $fileName")
            }
            val bytes = cloud.files[fileName] ?: throw IOException("Missing $fileName")
            if (fileName.endsWith(".zip")) {
                archiveReadCount++
            }
            destinationFile.parentFile?.mkdirs()
            destinationFile.writeBytes(bytes)
        }

        override suspend fun deleteFile(treeUri: Uri, fileName: String): Result<Boolean> = runCatching {
            if (!writeGranted) throw SecurityException("Read-only folder access cannot delete $fileName")
            cloud.files.remove(fileName) != null
        }
    }

    private fun mockTreeUri(uriString: String): Uri {
        val uri = mock(Uri::class.java)
        whenever(uri.toString()).thenReturn(uriString)
        whenever(uri.authority).thenReturn("com.google.android.apps.docs.storage")
        return uri
    }

    private fun resolveAssetFile(name: String): File {
        val candidates = listOf(
            File("src/main/assets/$name"),
            File("app/src/main/assets/$name"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate asset $name")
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
