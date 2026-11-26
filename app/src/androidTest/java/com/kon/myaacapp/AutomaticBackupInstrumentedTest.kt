package com.kon.myaacapp

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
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
import com.kon.myaacapp.service.backup.AutomaticBackupOutcome
import com.kon.myaacapp.service.backup.AutomaticBackupWorker
import com.kon.myaacapp.service.backup.BackupFingerprintCalculator
import com.kon.myaacapp.service.backup.BackupService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class AutomaticBackupInstrumentedTest {

    private lateinit var targetContext: Context
    private lateinit var application: Application
    private lateinit var testRootDir: File
    private val createdStacks = mutableListOf<IsolatedUserStack>()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Before
    fun setUp() {
        targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        application = targetContext.applicationContext as Application
        testRootDir = File(targetContext.filesDir, "auto_backup_test_${UUID.randomUUID()}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        AutomaticBackupWorker.overrideBackupManagerForTesting = null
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

    private fun createUserStack(
        userTag: String,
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
            familyEntitlementProvider = entitlementProvider,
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
        ).also { createdStacks += it }
    }

    /**
     * Verification 1:
     * Run two backups without making changes.
     * Verify that exactly one ZIP remains and the second run reports no changes.
     */
    @Test
    fun verification1_twoBackupsWithoutChanges_keepsSingleZipAndReportsNoChanges() = runBlocking {
        val stack = createUserStack("duplicate_skip", isFamilyActive = true)
        stack.settingsRepository.updateInterfaceLanguageCode("en")
        seedBoardWithProfileAndTile(stack, profileId = "default", tileLabel = "Hello")

        // First backup creates snapshot #1
        val firstRun = stack.autoBackupManager.runBackup().getOrThrow()
        assertTrue("First backup must create a new snapshot", firstRun.createdNewSnapshot)
        val snapshotsAfterFirst = stack.autoBackupManager.getSnapshots()
        assertEquals(1, snapshotsAfterFirst.size)
        val originalSnapshot = snapshotsAfterFirst[0]
        val firstCheckedTime = stack.autoBackupManager.state.value.lastCheckedEpochMs
        assertNotNull(firstCheckedTime)

        delay(25)

        // Second backup without any changes skips creating a duplicate ZIP
        val secondRun = stack.autoBackupManager.runBackup().getOrThrow()
        assertFalse("Second backup must not create a new snapshot", secondRun.createdNewSnapshot)
        assertEquals("No changes since profiles were last saved.", secondRun.message)
        assertEquals(AutomaticBackupOutcome.NO_CHANGES, stack.autoBackupManager.state.value.lastOperationOutcome)
        assertEquals("No changes since profiles were last saved.", stack.autoBackupManager.state.value.lastOperationMessage)
        assertEquals(true, stack.autoBackupManager.state.value.isLastOperationSuccess)

        val snapshotsAfterSecond = stack.autoBackupManager.getSnapshots()
        assertEquals("Exactly one ZIP must remain", 1, snapshotsAfterSecond.size)
        assertEquals(originalSnapshot.fileName, snapshotsAfterSecond[0].fileName)
        assertEquals(originalSnapshot.timestampEpochMs, snapshotsAfterSecond[0].timestampEpochMs)

        val secondCheckedTime = stack.autoBackupManager.state.value.lastCheckedEpochMs
        assertNotNull(secondCheckedTime)
        assertTrue("Last checked time must advance", secondCheckedTime!! >= firstCheckedTime!!)

        // No temporary .tmp files left behind
        val backupDir = File(stack.filesDir, AutomaticBackupManager.BACKUP_DIR_NAME)
        val tmpFiles = backupDir.listFiles { f -> f.name.endsWith(AutomaticBackupManager.TMP_SUFFIX) }.orEmpty()
        assertEquals(0, tmpFiles.size)

        // Also verify Hebrew localization when interface language is "he"
        stack.settingsRepository.updateInterfaceLanguageCode("he")
        val thirdRun = stack.autoBackupManager.runBackup().getOrThrow()
        assertFalse(thirdRun.createdNewSnapshot)
        assertEquals("אין שינויים מאז שמירת הפרופילים האחרונה.", thirdRun.message)
    }

    /**
     * Verification 2:
     * Verify that identical entry contents produce the same fingerprint when ZIP metadata or entry order differs,
     * and verify previously saved backups work without migration.
     */
    @Test
    fun verification2_identicalContentsWithDifferentZipMetadataOrOrder_produceSameFingerprint() = runBlocking {
        val stack = createUserStack("fingerprint_metadata", isFamilyActive = true)
        seedBoardWithProfileAndTile(stack, profileId = "default", tileLabel = "Sample")

        // Export a real backup ZIP
        val exportedZip = File(stack.filesDir, "base_export.zip")
        assertTrue(stack.backupService.exportDatabase(exportedZip))

        // Read all entries from the exported ZIP
        val rawEntries = mutableListOf<Pair<String, ByteArray>>()
        ZipFile(exportedZip).use { zip ->
            val enum = zip.entries()
            while (enum.hasMoreElements()) {
                val entry = enum.nextElement()
                if (!entry.isDirectory) {
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    rawEntries += entry.name to bytes
                }
            }
        }

        // Write a re-packed ZIP with reversed order, different ZipEntry timestamps, STORED compression,
        // and changed exportedAtEpochMs in manifest
        val repackedZip = File(stack.filesDir, "repacked_export.zip")
        ZipOutputStream(repackedZip.outputStream()).use { zos ->
            rawEntries.reversed().forEach { (name, bytes) ->
                val data = if (name == BackupService.BACKUP_MANIFEST_FILE) {
                    val text = bytes.toString(Charsets.UTF_8)
                    text.replace(Regex("\"exportedAtEpochMs\"\\s*:\\s*\\d+"), "\"exportedAtEpochMs\": 999999999999")
                        .toByteArray(Charsets.UTF_8)
                } else {
                    bytes
                }
                val entry = ZipEntry(name).apply {
                    time = 1_500_000_000_000L
                    method = ZipEntry.STORED
                    size = data.size.toLong()
                    compressedSize = data.size.toLong()
                    crc = CRC32().apply { update(data) }.value
                }
                zos.putNextEntry(entry)
                zos.write(data)
                zos.closeEntry()
            }
        }

        val fpOriginal = BackupFingerprintCalculator.computeZipFingerprint(exportedZip)
        val fpRepacked = BackupFingerprintCalculator.computeZipFingerprint(repackedZip)
        assertEquals("Fingerprints must match across entry order, timestamps, compression, and manifest export timestamp", fpOriginal, fpRepacked)

        // Verify previously saved backup placed directly on disk works without migration
        val autoDir = File(stack.filesDir, AutomaticBackupManager.BACKUP_DIR_NAME).apply { mkdirs() }
        val legacySavedSnapshot = File(autoDir, "${AutomaticBackupManager.SNAPSHOT_PREFIX}1700000000000${AutomaticBackupManager.SNAPSHOT_SUFFIX}")
        exportedZip.copyTo(legacySavedSnapshot, overwrite = true)
        exportedZip.delete()
        repackedZip.delete()

        val runAfterLegacy = stack.autoBackupManager.runBackup().getOrThrow()
        assertFalse("Should detect no changes against pre-existing snapshot without migration", runAfterLegacy.createdNewSnapshot)
        assertEquals(1, stack.autoBackupManager.getSnapshots().size)
        assertEquals(legacySavedSnapshot.name, stack.autoBackupManager.getSnapshots()[0].fileName)
    }

    /**
     * Verification 3:
     * Change only a custom image, then only a recording.
     * Verify that each change creates a snapshot and both media versions restore correctly.
     */
    @Test
    fun verification3_imageOnlyAndRecordingOnlyChanges_createSnapshotsAndRestoreBothVersions() = runBlocking {
        val stack = createUserStack("media_changes", isFamilyActive = true)

        val profile = UserProfile(
            profileId = "profile_media_v",
            profileName = "Media Child",
            activeLanguageCode = "he",
        )
        File(stack.filesDir, "profiles/profile_profile_media_v.json").apply {
            parentFile?.mkdirs()
            writeText(json.encodeToString(profile))
        }
        stack.profileRepository.reload()
        stack.settingsRepository.updateActiveProfileId("profile_media_v")

        val imageV1 = createTestPngBytes(Color.RED)
        val imageV2 = createTestPngBytes(Color.BLUE)
        val audioV1 = createTestWavBytes(seedByte = 0x11)
        val audioV2 = createTestWavBytes(seedByte = 0x55)

        val imageFile = File(stack.filesDir, "images/tile_photo.png").apply {
            parentFile?.mkdirs()
            writeBytes(imageV1)
        }
        val audioFile = File(stack.filesDir, "audio_tiles/he/tile_rec.wav").apply {
            parentFile?.mkdirs()
            writeBytes(audioV1)
        }

        val tile = TileDefinition(
            id = "tile_media_v",
            label = "Media Tile",
            ttsText = "Media Tile",
            imageUri = imageFile.absolutePath,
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

        // Snapshot 1: Image V1 + Audio V1
        val run1 = stack.autoBackupManager.runBackup().getOrThrow()
        assertTrue(run1.createdNewSnapshot)
        val snap1 = run1.snapshot

        // Change ONLY custom image -> Image V2 (Audio stays V1)
        imageFile.writeBytes(imageV2)
        val run2 = stack.autoBackupManager.runBackup().getOrThrow()
        assertTrue("Changing only custom image must create a new snapshot", run2.createdNewSnapshot)
        val snap2 = run2.snapshot
        assertNotEquals(snap1.fileName, snap2.fileName)

        // Change ONLY recording -> Audio V2 (Image stays V2)
        audioFile.writeBytes(audioV2)
        val run3 = stack.autoBackupManager.runBackup().getOrThrow()
        assertTrue("Changing only recording must create a new snapshot", run3.createdNewSnapshot)
        val snap3 = run3.snapshot
        assertNotEquals(snap2.fileName, snap3.fileName)

        assertEquals(3, stack.autoBackupManager.getSnapshots().size)

        // Restore Snap2 -> must restore Image V2 + Audio V1
        assertTrue(stack.autoBackupManager.restoreSnapshot(snap2))
        val tileAfterSnap2 = stack.aacRepository.baseDefinitions.value.first { it.id == "tile_media_v" }
        assertArrayEquals("Snap2 must have Image V2", imageV2, File(tileAfterSnap2.imageUri!!).readBytes())
        assertArrayEquals("Snap2 must have Audio V1", audioV1, File(tileAfterSnap2.audioUri!!).readBytes())

        // Restore Snap3 -> must restore Image V2 + Audio V2
        assertTrue(stack.autoBackupManager.restoreSnapshot(snap3))
        val tileAfterSnap3 = stack.aacRepository.baseDefinitions.value.first { it.id == "tile_media_v" }
        assertArrayEquals("Snap3 must have Image V2", imageV2, File(tileAfterSnap3.imageUri!!).readBytes())
        assertArrayEquals("Snap3 must have Audio V2", audioV2, File(tileAfterSnap3.audioUri!!).readBytes())

        // Restore Snap1 -> must restore Image V1 + Audio V1
        assertTrue(stack.autoBackupManager.restoreSnapshot(snap1))
        val tileAfterSnap1 = stack.aacRepository.baseDefinitions.value.first { it.id == "tile_media_v" }
        assertArrayEquals("Snap1 must have Image V1", imageV1, File(tileAfterSnap1.imageUri!!).readBytes())
        assertArrayEquals("Snap1 must have Audio V1", audioV1, File(tileAfterSnap1.audioUri!!).readBytes())
    }

    /**
     * Verification 4:
     * Verify A -> B -> A creates three recovery points.
     * Create a fourth distinct state and verify that only the oldest snapshot is pruned.
     * A skipped duplicate or simulated failure must leave the existing snapshots intact.
     */
    @Test
    fun verification4_aToBToACreatesThree_fourthPrunesOldest_duplicateAndFailureLeaveIntact() = runBlocking {
        val stack = createUserStack("aba_pruning_failure", isFamilyActive = true)
        val tileFile = seedBoardWithProfileAndTile(stack, profileId = "default", tileLabel = "State A")

        // State A -> Snapshot A1
        val snapA1 = stack.autoBackupManager.runBackup().getOrThrow().also {
            assertTrue(it.createdNewSnapshot)
        }.snapshot

        // State B (also tests archived profile + board settings change detection!)
        val archivedProfile = UserProfile(profileId = "archived_extra", profileName = "Archived", activeLanguageCode = "he")
        val archivedFile = File(stack.filesDir, "profiles/profile_archived_extra.json").apply {
            writeText(json.encodeToString(archivedProfile))
        }
        writeTileLabel(tileFile, "State B")
        stack.settingsRepository.updateGridColumns(4)
        stack.profileRepository.reload()
        stack.aacRepository.reload()

        val snapB = stack.autoBackupManager.runBackup().getOrThrow().also {
            assertTrue("State B must create snapshot", it.createdNewSnapshot)
        }.snapshot

        // Revert back to State A -> must save new A as a third recovery point!
        archivedFile.delete()
        writeTileLabel(tileFile, "State A")
        stack.settingsRepository.updateGridColumns(3)
        stack.profileRepository.reload()
        stack.aacRepository.reload()

        val snapA2 = stack.autoBackupManager.runBackup().getOrThrow().also {
            assertTrue("A -> B -> A must save the new A as a recovery point", it.createdNewSnapshot)
        }.snapshot

        val threePoints = stack.autoBackupManager.getSnapshots()
        assertEquals("A -> B -> A must produce 3 recovery points", 3, threePoints.size)
        assertEquals(listOf(snapA2.fileName, snapB.fileName, snapA1.fileName), threePoints.map { it.fileName })

        // Skipped duplicate on A2 leaves all 3 intact
        val skippedDup = stack.autoBackupManager.runBackup().getOrThrow()
        assertFalse(skippedDup.createdNewSnapshot)
        assertEquals(listOf(snapA2.fileName, snapB.fileName, snapA1.fileName), stack.autoBackupManager.getSnapshots().map { it.fileName })

        // Simulated failure leaves all 3 intact
        val failed = stack.autoBackupManager.runBackup(simulateFailure = true)
        assertTrue(failed.isFailure)
        assertEquals(listOf(snapA2.fileName, snapB.fileName, snapA1.fileName), stack.autoBackupManager.getSnapshots().map { it.fileName })

        // Fourth distinct state C -> prunes ONLY oldest (snapA1)
        writeTileLabel(tileFile, "State C")
        stack.aacRepository.reload()

        val snapC = stack.autoBackupManager.runBackup().getOrThrow().also {
            assertTrue(it.createdNewSnapshot)
        }.snapshot

        val afterFourth = stack.autoBackupManager.getSnapshots()
        assertEquals(3, afterFourth.size)
        assertFalse("Oldest snapshot A1 must be pruned", snapA1.file.exists())
        assertTrue("Snapshot B must remain", snapB.file.exists())
        assertTrue("Snapshot A2 must remain", snapA2.file.exists())
        assertTrue("Snapshot C must remain", snapC.file.exists())
        assertEquals(listOf(snapC.fileName, snapA2.fileName, snapB.fileName), afterFourth.map { it.fileName })

        // Existing snapshot B remains fully restorable
        assertTrue(stack.autoBackupManager.restoreSnapshot(snapB))
        val restoredTile = stack.aacRepository.baseDefinitions.value.first { it.id == "tile_1" }
        assertEquals("State B", restoredTile.label)
        assertTrue("Archived profile from state B must be restored", stack.profileRepository.profiles.value.any { it.profileId == "archived_extra" })
    }

    /**
     * Verification 5:
     * Exercise the WorkManager path and automatic Family Plus activation without opt-in.
     * Assert that even when the legacy automatic_backups_enabled preference is false,
     * Family Plus schedules the periodic job and runs backups, a changed board produces a new ZIP,
     * an identical board produces none, and losing Family Plus cancels the periodic job.
     */
    @Test
    fun verification5_workManagerPath_worksWithoutOptInWhenLegacySwitchOff_changedCreatesNewZip_identicalSkips(): Unit = runBlocking {
        val stack = createUserStack("workmanager_dedup", isFamilyActive = true)
        // Simulate a device where the old "Automatic backups" switch had been turned off
        stack.settingsRepository.updateAutomaticBackupsEnabled(false)
        stack.settingsRepository.updateInterfaceLanguageCode("en")
        val tileFile = seedBoardWithProfileAndTile(stack, profileId = "default", tileLabel = "WM Initial")

        val workManager = WorkManager.getInstance(targetContext)
        AutomaticBackupWorker.overrideBackupManagerForTesting = stack.autoBackupManager

        try {
            // 1. Verify automatic backups are enabled without opt-in and periodic job is scheduled
            assertFalse(stack.settingsRepository.automaticBackupsEnabledFlow.first())
            assertTrue(stack.autoBackupManager.shouldRunScheduledBackup())
            withTimeout(5_000) {
                workManager.getWorkInfosForUniqueWorkFlow(AutomaticBackupManager.PERIODIC_WORK_NAME)
                    .first { jobs -> jobs.any { !it.state.isFinished } }
            }

            // 2. Run WorkManager one-time job for initial board -> creates 1st ZIP
            stack.autoBackupManager.triggerOneTimeWorkNow()
            awaitOneTimeWorkFinished(workManager)

            val afterFirstRun = stack.autoBackupManager.getSnapshots()
            assertEquals("First WorkManager run must create 1 snapshot", 1, afterFirstRun.size)
            val firstZipName = afterFirstRun[0].fileName

            // 3. Run WorkManager one-time job again on identical board -> produces NO new ZIP
            stack.autoBackupManager.triggerOneTimeWorkNow()
            awaitOneTimeWorkFinished(workManager)

            val afterIdenticalRun = stack.autoBackupManager.getSnapshots()
            assertEquals("Identical board WorkManager run must not create a new ZIP", 1, afterIdenticalRun.size)
            assertEquals("Existing ZIP filename must be unchanged", firstZipName, afterIdenticalRun[0].fileName)
            assertEquals(AutomaticBackupOutcome.NO_CHANGES, stack.autoBackupManager.state.value.lastOperationOutcome)

            // 4. Modify the board and run WorkManager one-time job -> produces a new ZIP
            writeTileLabel(tileFile, "WM Updated")
            stack.aacRepository.reload()

            stack.autoBackupManager.triggerOneTimeWorkNow()
            awaitOneTimeWorkFinished(workManager)

            val afterChangedRun = stack.autoBackupManager.getSnapshots()
            assertEquals("Changed board WorkManager run must create a 2nd snapshot", 2, afterChangedRun.size)
            assertNotEquals("New snapshot must have a new filename", firstZipName, afterChangedRun[0].fileName)

            // Pause the periodic job on Family Plus downgrade and resume automatically on upgrade
            stack.entitlementProvider.setFamilyEntitlementActive(false)
            assertFalse(stack.autoBackupManager.shouldRunScheduledBackup())
            withTimeout(5_000) {
                workManager.getWorkInfosForUniqueWorkFlow(AutomaticBackupManager.PERIODIC_WORK_NAME)
                    .first { jobs -> jobs.isNotEmpty() && jobs.all { it.state.isFinished } }
            }
            assertEquals(2, stack.autoBackupManager.getSnapshots().size)

            stack.entitlementProvider.setFamilyEntitlementActive(true)
            assertTrue(stack.autoBackupManager.shouldRunScheduledBackup())
            withTimeout(5_000) {
                workManager.getWorkInfosForUniqueWorkFlow(AutomaticBackupManager.PERIODIC_WORK_NAME)
                    .first { jobs -> jobs.any { !it.state.isFinished } }
            }
        } finally {
            AutomaticBackupWorker.overrideBackupManagerForTesting = null
            workManager.cancelUniqueWork(AutomaticBackupManager.PERIODIC_WORK_NAME)
            workManager.cancelUniqueWork(AutomaticBackupManager.ONE_TIME_WORK_NAME)
            workManager.cancelUniqueWork(AutomaticBackupManager.PENDING_EDIT_WORK_NAME)
        }
    }

    /**
     * Verification 6:
     * Verify saved edits trigger a debounced local backup, rapid edits are grouped into one snapshot,
     * ordinary board usage (click counts, profile switches) creates no backup, and pending backup
     * work survives an app restart.
     */
    @Test
    fun verification6_savedEditsGroupRapidChanges_ignoreBoardClicks_andSurviveRestart() = runBlocking {
        val stack = createUserStack("edit_triggers_and_restart", isFamilyActive = true)
        val fastManager = AutomaticBackupManager(
            context = stack.context,
            backupService = stack.backupService,
            profileRepository = stack.profileRepository,
            aacRepository = stack.aacRepository,
            settingsRepository = stack.settingsRepository,
            scope = stack.scope,
            familyEntitlementProvider = stack.entitlementProvider,
            editDebounceMs = 150L,
            startupReadyInitially = true,
        )
        stack.profileRepository.setBoardContentChangedListener { fastManager.onContentChanged() }
        stack.aacRepository.setBoardContentChangedListener { fastManager.onContentChanged() }
        stack.settingsRepository.setBoardContentChangedListener { fastManager.onContentChanged() }

        seedBoardWithProfileAndTile(stack, profileId = "default", tileLabel = "Initial")

        // Ordinary board usage (click counts) must NOT trigger a backup
        repeat(4) {
            stack.aacRepository.incrementClickCount("tile_1", null)
        }
        delay(300)
        assertEquals(0, fastManager.getSnapshots().size)
        assertFalse(stack.settingsRepository.automaticBackupPendingFlow.first())

        // Group rapid edits (tile insert + layout changes) into 1 local snapshot
        stack.settingsRepository.updateGridColumns(4)
        stack.settingsRepository.updateGridRows(4)
        stack.aacRepository.insertTile(
            com.kon.myaacapp.data.local.entity.AACTile(
                id = "grouped_tile",
                label = "Cookie",
                ttsText = "Cookie",
                isCategory = false,
                cellIndex = 1,
                languageCode = "he",
            ),
        )
        withTimeout(5_000) {
            while (fastManager.getSnapshots().isEmpty() || fastManager.isOperationRunning()) {
                delay(25)
            }
        }
        delay(250)
        assertEquals("Rapid edits must group into 1 snapshot", 1, fastManager.getSnapshots().size)

        // Simulate pending backup surviving restart: mark pending with a new edit on a long-debounce manager,
        // cancel scope, then boot a fresh manager on the same filesDir & DataStore.
        val restartScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            stack.settingsRepository.setBoardContentChangedListener(null)
            stack.settingsRepository.updateGridColumns(6)
            stack.settingsRepository.updateAutomaticBackupPending(true)

            val restartedManager = AutomaticBackupManager(
                context = stack.context,
                backupService = stack.backupService,
                profileRepository = stack.profileRepository,
                aacRepository = stack.aacRepository,
                settingsRepository = stack.settingsRepository,
                scope = restartScope,
                familyEntitlementProvider = stack.entitlementProvider,
                editDebounceMs = 80L,
                startupReadyInitially = false,
            )
            delay(150)
            assertEquals("Must wait for markStartupReady before flushing pending backup", 1, restartedManager.getSnapshots().size)

            restartedManager.markStartupReady()
            withTimeout(5_000) {
                while (restartedManager.getSnapshots().size < 2 || restartedManager.isOperationRunning()) {
                    delay(25)
                }
            }
            assertEquals("Pending backup must flush after restart", 2, restartedManager.getSnapshots().size)
            assertFalse(stack.settingsRepository.automaticBackupPendingFlow.first())
        } finally {
            restartScope.coroutineContext[kotlinx.coroutines.Job]?.cancelAndJoin()
            WorkManager.getInstance(targetContext).cancelUniqueWork(AutomaticBackupManager.PENDING_EDIT_WORK_NAME)
        }
    }

    /**
     * Free tier preservation & release build check:
     * Verify that the Free tier can still manually export and restore a complete ZIP,
     * and existing profile entitlement rules apply after restore.
     */
    @Test
    fun freeTierCanManuallyExportAndRestoreCompleteZip_andProfileRulesApply() = runBlocking {
        val stack = createUserStack("free_tier", isFamilyActive = false)

        val pDefault = UserProfile(profileId = "default", profileName = "Default", activeLanguageCode = "he")
        val p1 = UserProfile(profileId = "custom_p1", profileName = "Child 1", activeLanguageCode = "he")
        val p2 = UserProfile(profileId = "custom_p2", profileName = "Child 2", activeLanguageCode = "he")

        listOf(pDefault, p1, p2).forEach { profile ->
            File(stack.filesDir, "profiles/profile_${profile.profileId}.json").apply {
                parentFile?.mkdirs()
                writeText(json.encodeToString(profile))
            }
        }
        File(stack.filesDir, "tiles/he/default_dictionary.json").apply {
            parentFile?.mkdirs()
            writeText("[]")
        }
        stack.profileRepository.reload()

        val manualZip = File(testRootDir, "manual_free_backup.zip")
        val exportSuccess = stack.backupService.exportDatabase(manualZip)
        assertTrue("Manual ZIP export must succeed on Free tier", exportSuccess)
        assertTrue("Manual ZIP must be non-empty", manualZip.length() > 0L)

        ZipFile(manualZip).use { zip ->
            assertNotNull(zip.getEntry("profiles/profile_default.json"))
            assertNotNull(zip.getEntry("profiles/profile_custom_p1.json"))
            assertNotNull(zip.getEntry("profiles/profile_custom_p2.json"))
        }

        File(stack.filesDir, "profiles").deleteRecursively()
        stack.profileRepository.reload()

        val restoreReport = stack.backupService.importDatabaseWithReport(
            file = manualZip,
            onCommittedReload = {
                stack.profileRepository.reload()
                stack.aacRepository.reload()
            },
        )
        assertTrue("Manual restore must succeed on Free tier", restoreReport.success)

        val partition = stack.profileRepository.profileAvailability.value
        assertEquals("Total 3 profiles restored", 3, stack.profileRepository.profiles.value.size)
        assertEquals("Free allows at most 2 available profiles", 2, partition.availableProfiles.size)
        assertEquals("Excess profile is archived on Free", 1, partition.archivedProfiles.size)
    }

    private suspend fun awaitOneTimeWorkFinished(workManager: WorkManager) {
        var finishedState: WorkInfo.State? = null
        repeat(60) {
            val infos = workManager.getWorkInfosForUniqueWork(AutomaticBackupManager.ONE_TIME_WORK_NAME).get()
            if (infos.isNotEmpty() && infos[0].state.isFinished) {
                finishedState = infos[0].state
                assertEquals("WorkManager job should succeed", WorkInfo.State.SUCCEEDED, finishedState)
                return
            }
            delay(200)
        }
        throw AssertionError("Timed out waiting for WorkManager one-time job to finish; last state=$finishedState")
    }

    private suspend fun seedBoardWithProfileAndTile(
        stack: IsolatedUserStack,
        profileId: String,
        tileLabel: String,
    ): File {
        val profile = UserProfile(profileId = profileId, profileName = "Profile $profileId", activeLanguageCode = "he")
        File(stack.filesDir, "profiles/profile_${profileId}.json").apply {
            parentFile?.mkdirs()
            writeText(json.encodeToString(profile))
        }
        val tileFile = File(stack.filesDir, "tiles/he/default_dictionary.json").apply {
            parentFile?.mkdirs()
        }
        writeTileLabel(tileFile, tileLabel)
        stack.profileRepository.reload()
        stack.settingsRepository.updateActiveProfileId(profileId)
        stack.aacRepository.reload()
        return tileFile
    }

    private fun writeTileLabel(tileFile: File, label: String) {
        val tile = TileDefinition(
            id = "tile_1",
            label = label,
            ttsText = label,
            languageCode = "he",
            type = TileType.BASIC,
        )
        tileFile.writeText(json.encodeToString(listOf(tile)))
    }

    private fun createTestPngBytes(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, baos)
        bitmap.recycle()
        return baos.toByteArray()
    }

    private fun createTestWavBytes(seedByte: Byte): ByteArray {
        return byteArrayOf(
            'R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte(),
            0x28, 0x00, 0x00, 0x00,
            'W'.code.toByte(), 'A'.code.toByte(), 'V'.code.toByte(), 'E'.code.toByte(),
            seedByte, 0x11, 0x22, 0x33,
        )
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
    )

    private class IsolatedAppContext(
        base: Context,
        private val customFilesDir: File,
    ) : ContextWrapper(base) {
        override fun getFilesDir(): File = customFilesDir
        override fun getApplicationContext(): Context = this
    }
}
