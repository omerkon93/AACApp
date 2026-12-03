package com.kon.myaacapp.service.backup

import kotlinx.serialization.Serializable
import java.security.MessageDigest

@Serializable
data class BoardPublicationRecord(
    val schemaVersion: Int = CURRENT_PUBLICATION_SCHEMA_VERSION,
    val publicationId: String,
    val profileId: String,
    val profileName: String,
    val revision: Long,
    val publishedAtEpochMs: Long,
    val archiveFileName: String,
    val archiveSizeBytes: Long,
    val archiveSha256: String,
    val contentFingerprintSha256: String,
    val publisherRole: String? = null,
) {
    companion object {
        const val CURRENT_PUBLICATION_SCHEMA_VERSION = 1
        const val RECORD_PREFIX = "board_publication_"
        const val RECORD_SUFFIX = ".json"
        const val ARCHIVE_PREFIX = "published_profile_"
        const val ARCHIVE_SUFFIX = ".zip"

        fun publicationKeyForProfile(profileId: String): String {
            val sanitized = profileId.trim()
                .replace(Regex("[^A-Za-z0-9_-]"), "_")
                .take(32)
                .ifEmpty { "profile" }
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(profileId.toByteArray(Charsets.UTF_8))
                .take(6)
                .joinToString("") { "%02x".format(it) }
            return "${sanitized}_$digest"
        }

        fun recordFileNameForProfile(profileId: String): String {
            return "$RECORD_PREFIX${publicationKeyForProfile(profileId)}$RECORD_SUFFIX"
        }

        fun archiveFileNameForProfile(
            profileId: String,
            revision: Long,
            publishedAtEpochMs: Long,
        ): String {
            return "$ARCHIVE_PREFIX${publicationKeyForProfile(profileId)}_rev${revision}_$publishedAtEpochMs$ARCHIVE_SUFFIX"
        }
    }
}

@Serializable
data class PublishedProfileManifest(
    val formatVersion: Int = CURRENT_MANIFEST_VERSION,
    val publicationId: String,
    val profileId: String,
    val profileName: String,
    val revision: Long,
    val publishedAtEpochMs: Long,
    val activeLanguageCode: String,
) {
    companion object {
        const val CURRENT_MANIFEST_VERSION = 1
        const val MANIFEST_ENTRY_NAME = "published_profile_manifest.json"
    }
}

@Serializable
data class ChildAppliedPublicationState(
    val profileId: String,
    val appliedRevision: Long,
    val appliedPublicationId: String,
    val appliedArchiveSha256: String,
    val appliedAtEpochMs: Long,
)

@Serializable
data class PublishedBoardSummary(
    val profileId: String,
    val profileName: String,
    val revision: Long,
    val publishedAtEpochMs: Long,
)

enum class ChildBoardSyncStatus {
    SUBSCRIPTION_REQUIRED,
    NOT_CONFIGURED,
    IDLE,
    CHECKING,
    UPDATE_AVAILABLE,
    DOWNLOADING,
    UPDATED,
    ALREADY_UP_TO_DATE,
    ACCESS_REVOKED,
    FAILED,
}

sealed interface ChildBoardUpdateOutcome {
    data class Updated(
        val profileId: String,
        val revision: Long,
        val message: String,
    ) : ChildBoardUpdateOutcome

    data class AlreadyUpToDate(
        val profileId: String,
        val revision: Long?,
        val message: String,
    ) : ChildBoardUpdateOutcome

    data class AccessRevoked(
        val message: String,
    ) : ChildBoardUpdateOutcome

    data class Failed(
        val message: String,
        val cause: Throwable? = null,
    ) : ChildBoardUpdateOutcome
}

data class ChildBoardUiState(
    val folderUri: String? = null,
    val folderDisplayName: String? = null,
    val isAccessRevoked: Boolean = false,
    val isSignInRequired: Boolean = false,
    val assignedProfileId: String? = null,
    val assignedProfileName: String? = null,
    val appliedRevision: Long? = null,
    val availableRemoteRevision: Long? = null,
    val syncStatus: ChildBoardSyncStatus = ChildBoardSyncStatus.NOT_CONFIGURED,
    val isChecking: Boolean = false,
    val isDownloading: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
) {
    val isSetupComplete: Boolean
        get() = !folderUri.isNullOrBlank() && !assignedProfileId.isNullOrBlank()

    val isUpdateAvailable: Boolean
        get() = isSetupComplete && !isAccessRevoked &&
            (syncStatus == ChildBoardSyncStatus.UPDATE_AVAILABLE ||
                (syncStatus == ChildBoardSyncStatus.FAILED && availableRemoteRevision != null &&
                    (appliedRevision == null || availableRemoteRevision > appliedRevision)))
}

data class CaregiverBoardSharingState(
    val googleDriveBoardFolderName: String? = null,
    val allowGoogleDriveBoardMobileData: Boolean = false,
    val isPublishing: Boolean = false,
    val isImportingTherapistProfile: Boolean = false,
    val isConfiguringChildFolder: Boolean = false,
    val publishedRevisionsByProfile: Map<String, Long> = emptyMap(),
    val publishedBoardsByProfile: Map<String, PublishedBoardSummary> = emptyMap(),
    val availablePublishedBoardsInChildFolder: List<PublishedBoardSummary> = emptyList(),
    val statusMessage: String? = null,
    val errorMessage: String? = null,
)
