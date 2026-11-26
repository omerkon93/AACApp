package com.kon.myaacapp.service.backup

import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import com.kon.myaacapp.core.locale.LocaleHelper
import com.kon.myaacapp.data.local.AACDatabase
import com.kon.myaacapp.data.local.entity.AACTile
import com.kon.myaacapp.data.repository.AACRepository
import com.kon.myaacapp.data.repository.ProfileRepository
import com.kon.myaacapp.domain.model.TileDefinition
import com.kon.myaacapp.domain.model.TileType
import com.kon.myaacapp.domain.model.UserProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Exports single-profile packages, imports therapist profile files for caregiver review,
 * and applies published profile revisions to a child device with strict profile scoping
 * and atomic rollback.
 *
 * Scoped updates NEVER modify other profiles, app settings, or the active profile selection.
 */
class ScopedProfilePackageService(
    private val context: Context,
    private val profileRepository: ProfileRepository,
    private val aacRepository: AACRepository,
    private val database: AACDatabase = AACDatabase.getDatabase(context),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    @Volatile
    private var onBoardContentChanged: (suspend () -> Unit)? = null

    fun setBoardContentChangedListener(listener: (suspend () -> Unit)?) {
        onBoardContentChanged = listener
    }

    private val mutex = Mutex()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val workRootDir: File
        get() = File(context.filesDir, WORK_ROOT_DIR)

    suspend fun exportSingleProfileArchive(
        profileId: String,
        targetFile: File,
        manifest: PublishedProfileManifest? = null,
    ): Result<UserProfile> = withContext(ioDispatcher) {
        mutex.withLock {
            runCatching {
                profileRepository.reload()
                aacRepository.reload()

                val profile = profileRepository.profiles.value.firstOrNull { it.profileId == profileId }
                    ?: readProfileFileFromDisk(profileId)
                    ?: throw IllegalArgumentException("Profile not found: $profileId")

                val referencedTileIds = collectReferencedTileIds(profile)
                val allDefinitions = aacRepository.baseDefinitions.value
                val relevantDefinitions = allDefinitions.filter { it.id in referencedTileIds }

                val mediaFilesToWrite = LinkedHashMap<String, File>()
                val portableDefinitionsByLang = LinkedHashMap<String, List<TileDefinition>>()

                val groupedByLang = relevantDefinitions.groupBy {
                    LocaleHelper.normalize(it.languageCode.ifBlank { profile.activeLanguageCode })
                }

                for ((lang, defs) in groupedByLang) {
                    portableDefinitionsByLang[lang] = defs.map { def ->
                        val exportedImage = prepareMediaForExport(
                            rawUri = def.imageUri,
                            mediaDirName = IMAGES_DIR,
                            mediaFilesToWrite = mediaFilesToWrite,
                        )
                        val exportedAudio = prepareMediaForExport(
                            rawUri = def.audioUri,
                            mediaDirName = AUDIO_TILES_DIR,
                            mediaFilesToWrite = mediaFilesToWrite,
                        )
                        def.copy(
                            languageCode = lang,
                            imageUri = exportedImage,
                            audioUri = exportedAudio,
                            isCustomAudio = if (exportedAudio == null) false else def.isCustomAudio,
                        )
                    }
                }

                val normalizedActiveLang = LocaleHelper.normalize(
                    profile.activeLanguageCode.ifBlank { "he" },
                )
                if (portableDefinitionsByLang.isEmpty()) {
                    portableDefinitionsByLang[normalizedActiveLang] = emptyList()
                }

                val effectiveManifest = manifest ?: PublishedProfileManifest(
                    publicationId = UUID.randomUUID().toString(),
                    profileId = profile.profileId,
                    profileName = profile.profileName,
                    revision = 0L,
                    publishedAtEpochMs = System.currentTimeMillis(),
                    activeLanguageCode = normalizedActiveLang,
                )

                targetFile.parentFile?.mkdirs()
                val tempZip = File(
                    targetFile.parentFile ?: context.cacheDir,
                    "${targetFile.name}.${UUID.randomUUID()}.tmp",
                )

                try {
                    val writtenEntries = HashSet<String>()
                    ZipOutputStream(FileOutputStream(tempZip).buffered(BUFFER_SIZE)).use { zos ->
                        writeTextZipEntry(
                            zos = zos,
                            entryName = PublishedProfileManifest.MANIFEST_ENTRY_NAME,
                            content = json.encodeToString(effectiveManifest),
                            writtenEntries = writtenEntries,
                        )
                        writeTextZipEntry(
                            zos = zos,
                            entryName = "profiles/profile_${profile.profileId}.json",
                            content = json.encodeToString(profile),
                            writtenEntries = writtenEntries,
                        )
                        for ((lang, defs) in portableDefinitionsByLang) {
                            writeTextZipEntry(
                                zos = zos,
                                entryName = "tiles/$lang/$USER_DEFINED_TILES_FILE",
                                content = json.encodeToString(defs),
                                writtenEntries = writtenEntries,
                            )
                        }
                        for ((entryName, sourceFile) in mediaFilesToWrite) {
                            if (sourceFile.isFile && writtenEntries.add(entryName)) {
                                zos.putNextEntry(ZipEntry(entryName))
                                FileInputStream(sourceFile).buffered(BUFFER_SIZE).use { input ->
                                    input.copyTo(zos, BUFFER_SIZE)
                                }
                                zos.closeEntry()
                            }
                        }
                    }

                    replaceFileAtomically(tempZip, targetFile)
                } finally {
                    if (tempZip.exists()) {
                        tempZip.delete()
                    }
                }

                profile
            }
        }
    }

    /**
     * Imports a profile file (single-profile `.zip`, full therapist `.zip`, or `.json`)
     * into caregiver storage for review and editing WITHOUT publishing it and WITHOUT
     * overwriting other profiles or global app settings.
     */
    suspend fun importProfileForCaregiverReview(
        inputStream: InputStream,
        fileNameHint: String? = null,
    ): Result<UserProfile> = withContext(ioDispatcher) {
        mutex.withLock {
            val importStagingDir = File(workRootDir, "therapist_import_${UUID.randomUUID()}")
            try {
                runCatching {
                    importStagingDir.mkdirs()
                    val candidateFile = File(importStagingDir, "incoming_candidate.bin")
                    val copiedBytes = FileOutputStream(candidateFile).buffered(BUFFER_SIZE).use { out ->
                        inputStream.copyTo(out, BUFFER_SIZE)
                    }
                    if (copiedBytes <= 0L) {
                        throw IOException("Imported profile file is empty")
                    }

                    val importedProfile = if (isZipFile(candidateFile)) {
                        importZipProfileForReviewLocked(candidateFile, importStagingDir)
                    } else {
                        importRawJsonProfileForReviewLocked(candidateFile, fileNameHint)
                    }

                    profileRepository.reload()
                    aacRepository.reload()
                    profileRepository.switchProfile(importedProfile.profileId)
                    onBoardContentChanged?.invoke()
                    importedProfile
                }
            } finally {
                importStagingDir.deleteRecursively()
            }
        }
    }

    /**
     * Strictly validates and applies a published board archive ONLY for [expectedRecord.profileId].
     *
     * Preserves:
     * - The child's current board if download, checksum, manifest, profile ID, or media validation fails
     * - All other profiles on the device
     * - All app settings in SettingsRepository
     * - The active profile selection (`activeProfileId` and `selectedCustomProfileId`)
     */
    suspend fun applyPublishedProfileScoped(
        archiveFile: File,
        expectedRecord: BoardPublicationRecord,
        onCommitStepForTest: (suspend () -> Unit)? = null,
    ): Result<UserProfile> = withContext(ioDispatcher) {
        mutex.withLock {
            val sessionDir = File(workRootDir, "scoped_apply_${UUID.randomUUID()}")
            val stagingPayloadDir = File(sessionDir, "payload")
            val rollbackDir = File(sessionDir, "rollback")
            try {
                runCatching {
                    validateArchiveChecksumAndSize(archiveFile, expectedRecord)

                    if (!stagingPayloadDir.mkdirs()) {
                        throw IOException("Failed to create staging directory")
                    }
                    extractZipSafely(archiveFile, stagingPayloadDir)

                    val manifestFile = File(
                        stagingPayloadDir,
                        PublishedProfileManifest.MANIFEST_ENTRY_NAME,
                    )
                    if (!manifestFile.isFile) {
                        throw IOException("Published board archive is missing manifest")
                    }
                    val manifest = json.decodeFromString<PublishedProfileManifest>(
                        manifestFile.readText().removePrefix("\uFEFF"),
                    )
                    if (manifest.formatVersion != PublishedProfileManifest.CURRENT_MANIFEST_VERSION) {
                        throw IOException("Unsupported published manifest version: ${manifest.formatVersion}")
                    }
                    if (manifest.profileId != expectedRecord.profileId) {
                        throw IOException(
                            "Published manifest profileId '${manifest.profileId}' does not match assigned '${expectedRecord.profileId}'",
                        )
                    }
                    if (manifest.revision != expectedRecord.revision) {
                        throw IOException(
                            "Published manifest revision ${manifest.revision} does not match record revision ${expectedRecord.revision}",
                        )
                    }

                    val stagedProfileFile = File(
                        stagingPayloadDir,
                        "profiles/profile_${expectedRecord.profileId}.json",
                    )
                    if (!stagedProfileFile.isFile) {
                        throw IOException("Published archive is missing profile_${expectedRecord.profileId}.json")
                    }
                    val parsedProfile = json.decodeFromString<UserProfile>(
                        stagedProfileFile.readText().removePrefix("\uFEFF"),
                    )
                    if (parsedProfile.profileId != expectedRecord.profileId ||
                        parsedProfile.profileName.isBlank()
                    ) {
                        throw IOException("Invalid UserProfile inside published archive")
                    }

                    val stagedTilesByLang = readStagedTileDefinitionsByLanguage(stagingPayloadDir)
                    if (stagedTilesByLang.isEmpty()) {
                        throw IOException("Published archive has no tile dictionary files")
                    }

                    val referencedTileIds = collectReferencedTileIds(parsedProfile)
                    val safeKey = BoardPublicationRecord.publicationKeyForProfile(expectedRecord.profileId)
                    val mediaNamespace = "published_$safeKey"

                    val preparedMediaPlan = prepareNamespaceMediaAndDefinitions(
                        stagingPayloadDir = stagingPayloadDir,
                        stagedTilesByLang = stagedTilesByLang,
                        referencedTileIds = referencedTileIds,
                        mediaNamespace = mediaNamespace,
                        strictMediaValidation = true,
                    )

                    commitScopedUpdateAtomicallyLocked(
                        targetProfile = parsedProfile,
                        mediaNamespace = mediaNamespace,
                        preparedPlan = preparedMediaPlan,
                        rollbackDir = rollbackDir,
                        onCommitStepForTest = onCommitStepForTest,
                    )

                    ensureStarterAssetsIfMissing(
                        LocaleHelper.normalize(parsedProfile.activeLanguageCode.ifBlank { "he" }),
                    )
                    profileRepository.reload()
                    aacRepository.reload()
                    parsedProfile
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                sessionDir.deleteRecursively()
            }
        }
    }

    private suspend fun importRawJsonProfileForReviewLocked(
        candidateFile: File,
        fileNameHint: String?,
    ): UserProfile {
        val rawText = candidateFile.readText(Charsets.UTF_8).removePrefix("\uFEFF")
        val parsed = json.decodeFromString<UserProfile>(rawText)
        if (parsed.profileId.isBlank() || parsed.profileName.isBlank()) {
            throw IOException("Invalid profile JSON (${fileNameHint ?: "profile.json"})")
        }
        val normalizedLang = LocaleHelper.normalize(parsed.activeLanguageCode.ifBlank { "he" })
        val normalizedProfile = parsed.copy(activeLanguageCode = normalizedLang)
        ensureStarterAssetsIfMissing(normalizedLang)
        writeProfileFileAtomically(normalizedProfile)
        return normalizedProfile
    }

    private suspend fun importZipProfileForReviewLocked(
        zipCandidate: File,
        stagingRoot: File,
    ): UserProfile {
        val payloadDir = File(stagingRoot, "payload").apply { mkdirs() }
        val rollbackDir = File(stagingRoot, "rollback")
        extractZipSafely(zipCandidate, payloadDir)

        val publishedManifestFile = File(payloadDir, PublishedProfileManifest.MANIFEST_ENTRY_NAME)
        val publishedManifest = if (publishedManifestFile.isFile) {
            runCatching {
                json.decodeFromString<PublishedProfileManifest>(
                    publishedManifestFile.readText().removePrefix("\uFEFF"),
                )
            }.getOrNull()
        } else {
            null
        }

        val fullBackupManifestFile = File(payloadDir, "backup_manifest.json")
        val fullBackupManifest = if (fullBackupManifestFile.isFile) {
            runCatching {
                json.decodeFromString<BackupManifest>(
                    fullBackupManifestFile.readText().removePrefix("\uFEFF"),
                )
            }.getOrNull()
        } else {
            null
        }

        val profilesDir = File(payloadDir, "profiles")
        val profileFiles = profilesDir.listFiles { f ->
            f.isFile && f.extension.equals("json", ignoreCase = true)
        }?.sortedBy { it.name }.orEmpty()
        if (profileFiles.isEmpty()) {
            throw IOException("Archive contains no profile JSON files")
        }

        val parsedProfiles = profileFiles.map { pf ->
            val p = json.decodeFromString<UserProfile>(pf.readText().removePrefix("\uFEFF"))
            if (p.profileId.isBlank() || p.profileName.isBlank()) {
                throw IOException("Invalid profile metadata in ${pf.name}")
            }
            p
        }

        val targetProfile = when {
            publishedManifest != null -> {
                parsedProfiles.firstOrNull { it.profileId == publishedManifest.profileId }
                    ?: throw IOException("Profile '${publishedManifest.profileId}' missing from archive")
            }
            fullBackupManifest?.settings?.activeProfileId != null -> {
                val activeId = fullBackupManifest.settings.activeProfileId
                parsedProfiles.firstOrNull { it.profileId == activeId && it.profileId != "default" }
                    ?: parsedProfiles.firstOrNull { it.profileId != "default" }
                    ?: parsedProfiles.firstOrNull { it.profileId == activeId }
                    ?: parsedProfiles.first()
            }
            else -> {
                parsedProfiles.firstOrNull { it.profileId != "default" }
                    ?: parsedProfiles.first()
            }
        }

        val normalizedLang = LocaleHelper.normalize(targetProfile.activeLanguageCode.ifBlank { "he" })
        val normalizedProfile = targetProfile.copy(activeLanguageCode = normalizedLang)

        val stagedTilesByLang = readStagedTileDefinitionsByLanguage(payloadDir)
        val referencedTileIds = collectReferencedTileIds(normalizedProfile)
        val safeKey = BoardPublicationRecord.publicationKeyForProfile(normalizedProfile.profileId)
        val mediaNamespace = "imported_$safeKey"

        val preparedPlan = prepareNamespaceMediaAndDefinitions(
            stagingPayloadDir = payloadDir,
            stagedTilesByLang = stagedTilesByLang,
            referencedTileIds = referencedTileIds,
            mediaNamespace = mediaNamespace,
            strictMediaValidation = false,
        )

        commitScopedUpdateAtomicallyLocked(
            targetProfile = normalizedProfile,
            mediaNamespace = mediaNamespace,
            preparedPlan = preparedPlan,
            rollbackDir = rollbackDir,
            onCommitStepForTest = null,
        )
        ensureStarterAssetsIfMissing(normalizedLang)
        return normalizedProfile
    }

    private data class PreparedScopedPlan(
        val rewrittenDefinitionsByLang: Map<String, List<TileDefinition>>,
        val stagedImagesSourceToRelDest: Map<File, String>,
        val stagedAudioSourceToRelDest: Map<File, String>,
    )

    @Serializable
    private data class ScopedRollbackMetadata(
        val profileExistedBefore: Boolean,
        val existingUserTileLangs: List<String>,
        val imagesNamespaceExistedBefore: Boolean,
        val audioNamespaceExistedBefore: Boolean,
        val previousMatchingRoomTiles: List<AACTile>,
        val newlyInsertedRoomKeys: List<Pair<String, String>>,
    )

    private fun prepareNamespaceMediaAndDefinitions(
        stagingPayloadDir: File,
        stagedTilesByLang: Map<String, List<TileDefinition>>,
        referencedTileIds: Set<String>,
        mediaNamespace: String,
        strictMediaValidation: Boolean,
    ): PreparedScopedPlan {
        val stagedImagesMap = LinkedHashMap<File, String>()
        val stagedAudioMap = LinkedHashMap<File, String>()
        val rewrittenByLang = LinkedHashMap<String, List<TileDefinition>>()

        for ((lang, defs) in stagedTilesByLang) {
            val filtered = defs.filter { it.id in referencedTileIds }
            val rewritten = filtered.map { tile ->
                val resolvedImg = resolveStagedOrLiveMedia(
                    rawUri = tile.imageUri,
                    mediaDirName = IMAGES_DIR,
                    mediaNamespace = mediaNamespace,
                    stagingPayloadDir = stagingPayloadDir,
                    stagedCopyPlan = stagedImagesMap,
                    strictValidation = strictMediaValidation,
                    tileId = tile.id,
                )
                val resolvedAud = resolveStagedOrLiveMedia(
                    rawUri = tile.audioUri,
                    mediaDirName = AUDIO_TILES_DIR,
                    mediaNamespace = mediaNamespace,
                    stagingPayloadDir = stagingPayloadDir,
                    stagedCopyPlan = stagedAudioMap,
                    strictValidation = strictMediaValidation,
                    tileId = tile.id,
                )
                tile.copy(
                    languageCode = lang,
                    imageUri = resolvedImg,
                    audioUri = resolvedAud,
                    isCustomAudio = if (resolvedAud == null) false else tile.isCustomAudio,
                )
            }
            rewrittenByLang[lang] = rewritten
        }

        return PreparedScopedPlan(
            rewrittenDefinitionsByLang = rewrittenByLang,
            stagedImagesSourceToRelDest = stagedImagesMap,
            stagedAudioSourceToRelDest = stagedAudioMap,
        )
    }

    private fun resolveStagedOrLiveMedia(
        rawUri: String?,
        mediaDirName: String,
        mediaNamespace: String,
        stagingPayloadDir: File,
        stagedCopyPlan: MutableMap<File, String>,
        strictValidation: Boolean,
        tileId: String,
    ): String? {
        val trimmed = rawUri?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (isRemoteOrResourceUri(trimmed)) {
            return trimmed
        }

        val normalized = normalizeLocalPath(trimmed)
        val candidates = buildArchivedMediaCandidates(normalized, mediaDirName)
        val stagedRoot = File(stagingPayloadDir, mediaDirName)
        val stagedPrefix = stagedRoot.canonicalPath + File.separator

        for (candidateRel in candidates) {
            val stagedFile = File(stagingPayloadDir, candidateRel)
            val stagedCanonical = runCatching { stagedFile.canonicalPath }.getOrNull() ?: continue
            if (stagedCanonical.startsWith(stagedPrefix) && stagedFile.isFile && stagedFile.length() > 0L) {
                val innerSubpath = candidateRel.removePrefix("$mediaDirName/")
                    .let { sub ->
                        // Strip any nested published_/imported_ prefix to prevent path growth across re-publishes
                        val parts = sub.split('/')
                        if (parts.size >= 2 &&
                            (parts.first().startsWith("published_") || parts.first().startsWith("imported_"))
                        ) {
                            parts.drop(1).joinToString("/")
                        } else {
                            sub
                        }
                    }
                val namespacedRel = "$mediaDirName/$mediaNamespace/$innerSubpath"
                stagedCopyPlan[stagedFile] = namespacedRel
                return File(context.filesDir, namespacedRel).absolutePath
            }
        }

        // Check if it matches an already-installed factory media file under files/<mediaDirName>/
        val liveRoot = File(context.filesDir, mediaDirName)
        val livePrefix = liveRoot.canonicalPath + File.separator
        for (candidateRel in candidates) {
            val liveFile = File(context.filesDir, candidateRel)
            val liveCanonical = runCatching { liveFile.canonicalPath }.getOrNull() ?: continue
            if (liveCanonical.startsWith(livePrefix) && liveFile.isFile && liveFile.length() > 0L) {
                return liveFile.absolutePath
            }
        }

        if (strictValidation) {
            throw IOException("Missing media '$rawUri' for tile '$tileId' in published archive")
        }
        return null
    }

    private suspend fun commitScopedUpdateAtomicallyLocked(
        targetProfile: UserProfile,
        mediaNamespace: String,
        preparedPlan: PreparedScopedPlan,
        rollbackDir: File,
        onCommitStepForTest: (suspend () -> Unit)?,
    ) = withContext(NonCancellable + ioDispatcher) {
        rollbackDir.deleteRecursively()
        if (!rollbackDir.mkdirs()) {
            throw IOException("Failed to create scoped rollback directory")
        }

        val liveProfileFile = File(context.filesDir, "profiles/profile_${targetProfile.profileId}.json")
        val profileExistedBefore = liveProfileFile.isFile
        if (profileExistedBefore) {
            liveProfileFile.copyTo(File(rollbackDir, "prev_profile.json"), overwrite = true)
        }

        val affectedLangs = preparedPlan.rewrittenDefinitionsByLang.keys.toList()
        val existingUserTileLangs = mutableListOf<String>()
        val prevTileBackupDir = File(rollbackDir, "prev_tiles").apply { mkdirs() }
        for (lang in affectedLangs) {
            val liveUserTiles = File(context.filesDir, "tiles/$lang/$USER_DEFINED_TILES_FILE")
            if (liveUserTiles.isFile) {
                existingUserTileLangs += lang
                liveUserTiles.copyTo(File(prevTileBackupDir, "$lang.json"), overwrite = true)
            }
        }

        val liveImagesNamespaceDir = File(context.filesDir, "$IMAGES_DIR/$mediaNamespace")
        val imagesExistedBefore = liveImagesNamespaceDir.exists()
        if (imagesExistedBefore) {
            liveImagesNamespaceDir.copyRecursively(
                File(rollbackDir, "prev_images_ns"),
                overwrite = true,
            )
        }

        val liveAudioNamespaceDir = File(context.filesDir, "$AUDIO_TILES_DIR/$mediaNamespace")
        val audioExistedBefore = liveAudioNamespaceDir.exists()
        if (audioExistedBefore) {
            liveAudioNamespaceDir.copyRecursively(
                File(rollbackDir, "prev_audio_ns"),
                overwrite = true,
            )
        }

        val updatedDefsByKey = LinkedHashMap<Pair<String, String>, TileDefinition>()
        preparedPlan.rewrittenDefinitionsByLang.forEach { (lang, defs) ->
            defs.forEach { def ->
                updatedDefsByKey[def.id to lang] = def
            }
        }

        val dao = database.aacTileDao()
        val allExistingRoomTiles = dao.getAllTilesSync()
        val previousMatchingRoomTiles = allExistingRoomTiles.filter { tile ->
            (tile.id to tile.languageCode) in updatedDefsByKey
        }

        val rollbackMeta = ScopedRollbackMetadata(
            profileExistedBefore = profileExistedBefore,
            existingUserTileLangs = existingUserTileLangs,
            imagesNamespaceExistedBefore = imagesExistedBefore,
            audioNamespaceExistedBefore = audioExistedBefore,
            previousMatchingRoomTiles = previousMatchingRoomTiles,
            newlyInsertedRoomKeys = emptyList(),
        )

        try {
            // 1. Stage namespaced media directories cleanly
            val nextImagesNsTemp = File(context.filesDir, "$IMAGES_DIR/${mediaNamespace}_tmp")
            nextImagesNsTemp.deleteRecursively()
            for ((src, relDest) in preparedPlan.stagedImagesSourceToRelDest) {
                val sub = relDest.removePrefix("$IMAGES_DIR/$mediaNamespace/")
                val dest = File(nextImagesNsTemp, sub)
                dest.parentFile?.mkdirs()
                src.copyTo(dest, overwrite = true)
            }

            val nextAudioNsTemp = File(context.filesDir, "$AUDIO_TILES_DIR/${mediaNamespace}_tmp")
            nextAudioNsTemp.deleteRecursively()
            for ((src, relDest) in preparedPlan.stagedAudioSourceToRelDest) {
                val sub = relDest.removePrefix("$AUDIO_TILES_DIR/$mediaNamespace/")
                val dest = File(nextAudioNsTemp, sub)
                dest.parentFile?.mkdirs()
                src.copyTo(dest, overwrite = true)
            }

            liveImagesNamespaceDir.deleteRecursively()
            if (nextImagesNsTemp.exists()) {
                moveOrCopyDir(nextImagesNsTemp, liveImagesNamespaceDir)
            }

            liveAudioNamespaceDir.deleteRecursively()
            if (nextAudioNsTemp.exists()) {
                moveOrCopyDir(nextAudioNsTemp, liveAudioNamespaceDir)
            }

            // 2. Merge tile definitions per language into export_user_defined.json without dropping other tiles
            for ((lang, updatedDefs) in preparedPlan.rewrittenDefinitionsByLang) {
                val liveUserTilesFile = File(context.filesDir, "tiles/$lang/$USER_DEFINED_TILES_FILE")
                val existingUserDefs = if (liveUserTilesFile.isFile) {
                    runCatching {
                        json.decodeFromString<List<TileDefinition>>(
                            liveUserTilesFile.readText().removePrefix("\uFEFF"),
                        )
                    }.getOrDefault(emptyList())
                } else {
                    emptyList()
                }

                val mergedMap = LinkedHashMap<String, TileDefinition>()
                existingUserDefs.forEach { mergedMap[it.id] = it }
                updatedDefs.forEach { mergedMap[it.id] = it }

                writeTextAtomically(
                    targetFile = liveUserTilesFile,
                    content = json.encodeToString(mergedMap.values.toList()),
                )
            }

            onCommitStepForTest?.invoke()

            // 3. Sync ONLY matching Room rows if any exist so stale Room rows never shadow updated definitions
            if (previousMatchingRoomTiles.isNotEmpty()) {
                val syncedRoomRows = previousMatchingRoomTiles.map { existingRow ->
                    val updatedDef = updatedDefsByKey[existingRow.id to existingRow.languageCode]
                    if (updatedDef != null) {
                        existingRow.copy(
                            label = updatedDef.label,
                            ttsText = updatedDef.ttsText,
                            labelFeminine = updatedDef.labelFeminine,
                            ttsTextFeminine = updatedDef.ttsTextFeminine,
                            emoji = updatedDef.emoji,
                            audioUri = updatedDef.audioUri,
                            imageUri = updatedDef.imageUri,
                            backgroundColorHex = updatedDef.backgroundColorHex,
                            partOfSpeech = updatedDef.partOfSpeech,
                            grammaticalGender = updatedDef.grammaticalGender,
                            isCategory = updatedDef.isCategory || updatedDef.resolvedType == TileType.FOLDER,
                            linkedCategoryId = updatedDef.defaultLinkedCategoryId ?: existingRow.linkedCategoryId,
                        )
                    } else {
                        existingRow
                    }
                }
                database.withTransaction {
                    dao.insertTiles(syncedRoomRows)
                }
            }

            // 4. Write ONLY the target profile JSON atomically
            writeProfileFileAtomically(targetProfile)
        } catch (t: Throwable) {
            Log.e(TAG, "Scoped profile commit failed; rolling back profile ${targetProfile.profileId}", t)
            rollbackScopedCommit(
                targetProfileId = targetProfile.profileId,
                mediaNamespace = mediaNamespace,
                affectedLangs = affectedLangs,
                rollbackDir = rollbackDir,
                meta = rollbackMeta,
            )
            runCatching {
                profileRepository.reload()
                aacRepository.reload()
            }
            throw t
        }
    }

    private suspend fun rollbackScopedCommit(
        targetProfileId: String,
        mediaNamespace: String,
        affectedLangs: List<String>,
        rollbackDir: File,
        meta: ScopedRollbackMetadata,
    ) {
        runCatching {
            val liveProfileFile = File(context.filesDir, "profiles/profile_$targetProfileId.json")
            if (meta.profileExistedBefore) {
                val prev = File(rollbackDir, "prev_profile.json")
                if (prev.isFile) {
                    prev.copyTo(liveProfileFile, overwrite = true)
                }
            } else if (liveProfileFile.exists()) {
                liveProfileFile.delete()
            }

            val prevTileBackupDir = File(rollbackDir, "prev_tiles")
            for (lang in affectedLangs) {
                val liveUserTiles = File(context.filesDir, "tiles/$lang/$USER_DEFINED_TILES_FILE")
                if (lang in meta.existingUserTileLangs) {
                    val backup = File(prevTileBackupDir, "$lang.json")
                    if (backup.isFile) {
                        backup.copyTo(liveUserTiles, overwrite = true)
                    }
                } else if (liveUserTiles.exists()) {
                    liveUserTiles.delete()
                }
            }

            val liveImagesNs = File(context.filesDir, "$IMAGES_DIR/$mediaNamespace")
            File(context.filesDir, "$IMAGES_DIR/${mediaNamespace}_tmp").deleteRecursively()
            liveImagesNs.deleteRecursively()
            if (meta.imagesNamespaceExistedBefore) {
                val prevImg = File(rollbackDir, "prev_images_ns")
                if (prevImg.exists()) {
                    prevImg.copyRecursively(liveImagesNs, overwrite = true)
                }
            }

            val liveAudioNs = File(context.filesDir, "$AUDIO_TILES_DIR/$mediaNamespace")
            File(context.filesDir, "$AUDIO_TILES_DIR/${mediaNamespace}_tmp").deleteRecursively()
            liveAudioNs.deleteRecursively()
            if (meta.audioNamespaceExistedBefore) {
                val prevAud = File(rollbackDir, "prev_audio_ns")
                if (prevAud.exists()) {
                    prevAud.copyRecursively(liveAudioNs, overwrite = true)
                }
            }

            if (meta.previousMatchingRoomTiles.isNotEmpty()) {
                database.withTransaction {
                    database.aacTileDao().insertTiles(meta.previousMatchingRoomTiles)
                }
            }
        }.onFailure { rollbackErr ->
            Log.e(TAG, "Error during scoped rollback for $targetProfileId", rollbackErr)
        }
    }

    private fun validateArchiveChecksumAndSize(
        archiveFile: File,
        expectedRecord: BoardPublicationRecord,
    ) {
        if (!archiveFile.isFile || archiveFile.length() <= 0L) {
            throw IOException("Downloaded published archive is missing or empty")
        }
        if (expectedRecord.archiveSizeBytes > 0L &&
            archiveFile.length() != expectedRecord.archiveSizeBytes
        ) {
            throw IOException(
                "Published archive size mismatch: expected ${expectedRecord.archiveSizeBytes}, got ${archiveFile.length()}",
            )
        }
        val actualSha256 = computeFileSha256(archiveFile)
        if (expectedRecord.archiveSha256.isNotBlank() &&
            !actualSha256.equals(expectedRecord.archiveSha256, ignoreCase = true)
        ) {
            throw IOException("Published archive SHA-256 checksum mismatch")
        }
        val actualContentFp = BackupFingerprintCalculator.computeZipFingerprint(archiveFile)
        if (expectedRecord.contentFingerprintSha256.isNotBlank() &&
            !actualContentFp.equals(expectedRecord.contentFingerprintSha256, ignoreCase = true)
        ) {
            throw IOException("Published archive content fingerprint mismatch")
        }
    }

    private fun readStagedTileDefinitionsByLanguage(
        stagingPayloadDir: File,
    ): Map<String, List<TileDefinition>> {
        val tilesRoot = File(stagingPayloadDir, "tiles")
        if (!tilesRoot.isDirectory) return emptyMap()

        val result = LinkedHashMap<String, List<TileDefinition>>()
        val langDirs = tilesRoot.listFiles { it.isDirectory }?.sortedBy { it.name }.orEmpty()
        for (langDir in langDirs) {
            val lang = LocaleHelper.normalize(langDir.name)
            val defaultFile = File(langDir, "default_dictionary.json")
            val userFile = File(langDir, USER_DEFINED_TILES_FILE)
            if (!defaultFile.isFile && !userFile.isFile) continue

            val defaultDefs = if (defaultFile.isFile) {
                json.decodeFromString<List<TileDefinition>>(
                    defaultFile.readText().removePrefix("\uFEFF"),
                )
            } else {
                emptyList()
            }
            val userDefs = if (userFile.isFile) {
                json.decodeFromString<List<TileDefinition>>(
                    userFile.readText().removePrefix("\uFEFF"),
                )
            } else {
                emptyList()
            }

            val merged = LinkedHashMap<String, TileDefinition>()
            defaultDefs.forEach { merged[it.id] = it }
            userDefs.forEach { merged[it.id] = it }
            result[lang] = merged.values.toList()
        }
        return result
    }

    private fun prepareMediaForExport(
        rawUri: String?,
        mediaDirName: String,
        mediaFilesToWrite: MutableMap<String, File>,
    ): String? {
        val trimmed = rawUri?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (isRemoteOrResourceUri(trimmed)) {
            return trimmed
        }

        val resolvedFile = resolveLocalMediaFile(trimmed, mediaDirName) ?: return null
        val mediaRoot = File(context.filesDir, mediaDirName)
        val mediaPrefix = mediaRoot.canonicalPath + File.separator
        val canonicalFile = runCatching { resolvedFile.canonicalPath }.getOrNull()

        val entryRel = if (canonicalFile != null && canonicalFile.startsWith(mediaPrefix)) {
            val sub = canonicalFile.removePrefix(mediaPrefix).replace('\\', '/')
            if (sub.isNotBlank() && !hasTraversalSegment(sub)) {
                "$mediaDirName/$sub"
            } else {
                "$mediaDirName/${resolvedFile.name}"
            }
        } else {
            val hash = Integer.toHexString(trimmed.hashCode())
            "$mediaDirName/ext_${hash}_${resolvedFile.name}"
        }

        mediaFilesToWrite.putIfAbsent(entryRel, resolvedFile)
        return entryRel
    }

    private fun resolveLocalMediaFile(
        rawUri: String,
        mediaDirName: String,
    ): File? {
        val normalized = normalizeLocalPath(rawUri)
        val direct = if (File(normalized).isAbsolute) {
            File(normalized)
        } else {
            File(context.filesDir, normalized)
        }
        if (direct.isFile && direct.length() > 0L) {
            return direct
        }

        for (candidate in buildArchivedMediaCandidates(normalized, mediaDirName)) {
            val f = File(context.filesDir, candidate)
            if (f.isFile && f.length() > 0L) {
                return f
            }
        }
        return null
    }

    private fun collectReferencedTileIds(profile: UserProfile): Set<String> {
        return buildSet {
            profile.layout.values.forEach { state ->
                if (state.tileId.isNotBlank()) {
                    add(state.tileId)
                }
                state.linkedCategoryId?.takeIf { it.isNotBlank() }?.let(::add)
            }
        }
    }

    private fun readProfileFileFromDisk(profileId: String): UserProfile? {
        val file = File(context.filesDir, "profiles/profile_$profileId.json")
        if (!file.isFile) return null
        return runCatching {
            json.decodeFromString<UserProfile>(file.readText().removePrefix("\uFEFF"))
        }.getOrNull()
    }

    private fun writeProfileFileAtomically(profile: UserProfile) {
        val target = File(context.filesDir, "profiles/profile_${profile.profileId}.json")
        writeTextAtomically(target, json.encodeToString(profile))
    }

    private fun writeTextAtomically(targetFile: File, content: String) {
        targetFile.parentFile?.mkdirs()
        val tempFile = File(targetFile.parentFile, "${targetFile.name}.${UUID.randomUUID()}.tmp")
        try {
            tempFile.writeText(content, Charsets.UTF_8)
            replaceFileAtomically(tempFile, targetFile)
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
        }
    }

    private fun replaceFileAtomically(sourceTemp: File, targetFile: File) {
        if (targetFile.exists() && !targetFile.delete()) {
            throw IOException("Unable to replace ${targetFile.absolutePath}")
        }
        if (!sourceTemp.renameTo(targetFile)) {
            sourceTemp.copyTo(targetFile, overwrite = true)
            sourceTemp.delete()
        }
    }

    private fun moveOrCopyDir(source: File, target: File) {
        target.parentFile?.mkdirs()
        if (source.renameTo(target)) return
        if (!source.copyRecursively(target, overwrite = true)) {
            throw IOException("Failed to move directory ${source.absolutePath} to ${target.absolutePath}")
        }
        source.deleteRecursively()
    }

    private fun writeTextZipEntry(
        zos: ZipOutputStream,
        entryName: String,
        content: String,
        writtenEntries: MutableSet<String>,
    ) {
        if (!writtenEntries.add(entryName)) return
        zos.putNextEntry(ZipEntry(entryName))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
    }

    private fun extractZipSafely(zipFile: File, targetDir: File) {
        val targetPrefix = targetDir.canonicalPath + File.separator
        var extractedCount = 0
        ZipFile(zipFile).use { zf ->
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val cleanName = entry.name.replace('\\', '/').removePrefix("/")
                if (cleanName.isEmpty()) continue

                val dest = File(targetDir, cleanName)
                val destCanonical = dest.canonicalPath
                if (destCanonical != targetDir.canonicalPath && !destCanonical.startsWith(targetPrefix)) {
                    throw SecurityException("Blocked zip-slip entry: ${entry.name}")
                }
                if (entry.isDirectory || cleanName.endsWith("/")) {
                    dest.mkdirs()
                } else {
                    dest.parentFile?.mkdirs()
                    zf.getInputStream(entry).buffered(BUFFER_SIZE).use { input ->
                        FileOutputStream(dest).buffered(BUFFER_SIZE).use { output ->
                            input.copyTo(output, BUFFER_SIZE)
                        }
                    }
                    extractedCount++
                }
            }
        }
        if (extractedCount == 0) {
            throw IOException("Archive contained no files")
        }
    }

    private fun isZipFile(file: File): Boolean {
        if (!file.isFile || file.length() < 4L) return false
        val header = ByteArray(4)
        val read = FileInputStream(file).use { it.read(header) }
        return read == 4 &&
            header[0] == 'P'.code.toByte() &&
            header[1] == 'K'.code.toByte() &&
            header[2] == 3.toByte() &&
            header[3] == 4.toByte()
    }

    private fun ensureStarterAssetsIfMissing(languageCode: String) {
        val targetDict = File(context.filesDir, "tiles/$languageCode/default_dictionary.json")
        if (targetDict.isFile) return

        val filesPrefix = runCatching { context.filesDir.canonicalPath + File.separator }.getOrNull() ?: return
        val targetDictEntry = "tiles/$languageCode/default_dictionary.json"
        val audioPrefix = "$AUDIO_TILES_DIR/$languageCode/"

        runCatching {
            context.assets.open("initial_data.zip").use { assetStream ->
                ZipInputStream(assetStream.buffered(BUFFER_SIZE)).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val cleanName = entry.name.replace('\\', '/').removePrefix("/")
                        if (!entry.isDirectory &&
                            (cleanName == targetDictEntry || cleanName.startsWith(audioPrefix))
                        ) {
                            val dest = File(context.filesDir, cleanName)
                            val destCanonical = runCatching { dest.canonicalPath }.getOrNull()
                            if (destCanonical != null &&
                                destCanonical.startsWith(filesPrefix) &&
                                !dest.exists()
                            ) {
                                dest.parentFile?.mkdirs()
                                FileOutputStream(dest).use { out ->
                                    zis.copyTo(out)
                                }
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            }
        }
    }

    private fun buildArchivedMediaCandidates(
        normalizedPath: String,
        mediaDirName: String,
    ): List<String> {
        val candidates = mutableListOf<String>()
        fun addIfSafe(relPath: String) {
            val clean = relPath.removePrefix("/")
            if (clean.startsWith("$mediaDirName/") &&
                clean.length > mediaDirName.length + 1 &&
                !hasTraversalSegment(clean) &&
                clean !in candidates
            ) {
                candidates += clean
            }
        }

        if (normalizedPath.startsWith("$mediaDirName/")) {
            addIfSafe(normalizedPath)
        } else if (normalizedPath.startsWith("files/$mediaDirName/")) {
            addIfSafe(normalizedPath.removePrefix("files/"))
        }

        val marker = "/$mediaDirName/"
        val markerIdx = normalizedPath.lastIndexOf(marker)
        if (markerIdx >= 0) {
            addIfSafe(normalizedPath.substring(markerIdx + 1))
        }

        if (!normalizedPath.startsWith("/") && !normalizedPath.startsWith("$mediaDirName/")) {
            addIfSafe("$mediaDirName/$normalizedPath")
        }
        return candidates
    }

    private fun isRemoteOrResourceUri(uri: String): Boolean {
        return uri.startsWith("http://", ignoreCase = true) ||
            uri.startsWith("https://", ignoreCase = true) ||
            uri.startsWith("android.resource://", ignoreCase = true)
    }

    private fun normalizeLocalPath(raw: String): String {
        val withoutScheme = if (raw.startsWith("file://", ignoreCase = true)) {
            UriPathDecoder.decodeFileUri(raw)
        } else {
            raw
        }
        return withoutScheme.replace('\\', '/')
    }

    private fun hasTraversalSegment(path: String): Boolean {
        return path.split('/').any { it == ".." || it == "." }
    }

    private object UriPathDecoder {
        fun decodeFileUri(raw: String): String {
            return runCatching {
                java.net.URI(raw).path ?: raw.removePrefix("file://")
            }.getOrElse {
                raw.removePrefix("file://")
            }
        }
    }

    companion object {
        private const val TAG = "ScopedProfilePkgSvc"
        private const val WORK_ROOT_DIR = "board_sharing_work"
        private const val USER_DEFINED_TILES_FILE = "export_user_defined.json"
        private const val IMAGES_DIR = "images"
        private const val AUDIO_TILES_DIR = "audio_tiles"
        private const val BUFFER_SIZE = 32_768

        fun computeFileSha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).buffered(BUFFER_SIZE).use { input ->
                val buf = ByteArray(BUFFER_SIZE)
                var read = input.read(buf)
                while (read > 0) {
                    digest.update(buf, 0, read)
                    read = input.read(buf)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
