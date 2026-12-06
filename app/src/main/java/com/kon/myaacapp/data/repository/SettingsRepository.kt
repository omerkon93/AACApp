package com.kon.myaacapp.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.kon.myaacapp.core.locale.LocaleHelper
import com.kon.myaacapp.domain.service.Gender
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import java.io.IOException

internal const val DEFAULT_KEEP_PORTRAIT_LAYOUT_IN_LANDSCAPE = true

enum class DriveBackupRole {
    NONE,
    SENDER,
    RECEIVER,
}

@Serializable
data class ExportedBoardSettings(
    val activeProfileId: String? = null,
    val selectedCustomProfileId: String? = null,
    val gridColumns: Int = 3,
    val gridRows: Int = 5,
    val gridTileScale: Float = 1.0f,
    val gridTileContainerScale: Float = 1.0f,
    val barTileImageScale: Float = 1.0f,
    val barTileTitleScale: Float = 1.0f,
    val actionButtonScale: Float = 1.0f,
    val showSentenceBar: Boolean = false,
    val showBackButton: Boolean = true,
    val showBackspaceButton: Boolean = true,
    val showSpeakButton: Boolean = true,
    val homeInActionBar: Boolean = true,
    val speakOnTilePress: Boolean = true,
    val tilesUseTts: Boolean = true,
    val userGender: String = Gender.MALE.name,
    val languageCode: String = "he",
    val boardLanguageCode: String? = null,
    val keepPortraitLayoutInLandscape: Boolean = DEFAULT_KEEP_PORTRAIT_LAYOUT_IN_LANDSCAPE,
) {
    fun resolvedBoardLanguageCode(): String =
        LocaleHelper.normalize(boardLanguageCode ?: languageCode)
}

@Serializable
data class BoardSettingsSnapshot(
    val activeProfileId: String? = null,
    val selectedCustomProfileId: String? = null,
    val gridColumns: Int? = null,
    val gridRows: Int? = null,
    val gridTileScale: Float? = null,
    val gridTileContainerScale: Float? = null,
    val barTileImageScale: Float? = null,
    val barTileTitleScale: Float? = null,
    val actionButtonScale: Float? = null,
    val showSentenceBar: Boolean? = null,
    val showBackButton: Boolean? = null,
    val showBackspaceButton: Boolean? = null,
    val showSpeakButton: Boolean? = null,
    val homeInActionBar: Boolean? = null,
    val speakOnTilePress: Boolean? = null,
    val tilesUseTts: Boolean? = null,
    val userGender: String? = null,
    val languageCode: String? = null,
    val interfaceLanguageCode: String? = null,
    val languageSeparationMigrated: Boolean? = null,
    val freeCustomProfileLocked: Boolean? = null,
    val keepPortraitLayoutInLandscape: Boolean? = null,
)

// Kept at the top level as per DataStore best practices to guarantee a single instance
val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

data class GoogleDriveBoardUploadSettings(
    val folderUri: String? = null,
    val allowMobileData: Boolean = false,
)

class SettingsRepository(
    private val context: Context,
    private val customDataStore: DataStore<Preferences>? = null,
) {
    @Volatile
    private var onBoardContentChanged: (suspend () -> Unit)? = null

    fun setBoardContentChangedListener(listener: (suspend () -> Unit)?) {
        onBoardContentChanged = listener
    }

    private val store: DataStore<Preferences>
        get() = customDataStore ?: context.dataStore
    private companion object {
        const val FACTORY_GRID_COLUMNS = 3
        const val FACTORY_GRID_ROWS = 5

        const val FACTORY_GRID_TILE_SCALE = 1.0f
        const val FACTORY_GRID_TILE_CONTAINER_SCALE = 1.0f

        const val FACTORY_BAR_TILE_IMAGE_SCALE = 1.0f
        const val FACTORY_BAR_TILE_TITLE_SCALE = 1.0f

        const val FACTORY_ACTION_BUTTON_SCALE = 1.0f

        const val FACTORY_SHOW_SENTENCE_BAR = false
        const val FACTORY_SHOW_BACK_BUTTON = true
        const val FACTORY_SHOW_BACKSPACE_BUTTON = true
        const val FACTORY_SHOW_SPEAK_BUTTON = true
        const val FACTORY_HOME_IN_ACTION_BAR = true
    }

    private object PreferencesKeys {
        val SPEAK_ON_TILE_PRESS = booleanPreferencesKey("speak_on_tile_press")
        val TILES_USE_TTS = booleanPreferencesKey("tiles_use_tts")
        val USER_GENDER = stringPreferencesKey("user_gender")
        val LANGUAGE_CODE = stringPreferencesKey("language_code")
        val INTERFACE_LANGUAGE_CODE = stringPreferencesKey("interface_language_code")
        val LANGUAGE_SEPARATION_MIGRATED = booleanPreferencesKey("language_separation_migrated")
        val ACTIVE_PROFILE_ID = stringPreferencesKey("active_profile_id")
        val SELECTED_CUSTOM_PROFILE_ID = stringPreferencesKey("selected_custom_profile_id")
        val FREE_CUSTOM_PROFILE_LOCKED = booleanPreferencesKey("free_custom_profile_locked")
        val AUTOMATIC_BACKUPS_ENABLED = booleanPreferencesKey("automatic_backups_enabled")
        val AUTOMATIC_BACKUP_PENDING = booleanPreferencesKey("automatic_backup_pending")
        val AUTOMATIC_BACKUP_LAST_CHECKED_EPOCH_MS = longPreferencesKey("automatic_backup_last_checked_epoch_ms")
        val DEBUG_FAMILY_OVERRIDE = booleanPreferencesKey("debug_family_override")
        val DRIVE_BACKUP_ROLE = stringPreferencesKey("drive_backup_role")
        val DRIVE_ACCOUNT_EMAIL = stringPreferencesKey("drive_account_email")
        val DRIVE_PENDING_UPLOAD_PATH = stringPreferencesKey("drive_pending_upload_path")
        val DRIVE_LAST_UPLOADED_FINGERPRINT = stringPreferencesKey("drive_last_uploaded_fingerprint")
        val DRIVE_LAST_UPLOADED_EPOCH_MS = longPreferencesKey("drive_last_uploaded_epoch_ms")
        val DRIVE_LAST_DOWNLOADED_FILE_ID = stringPreferencesKey("drive_last_downloaded_file_id")
        val DRIVE_DOWNLOADED_SNAPSHOT_PATH = stringPreferencesKey("drive_downloaded_snapshot_path")
        val DRIVE_DOWNLOADED_SNAPSHOT_TIMESTAMP = longPreferencesKey("drive_downloaded_snapshot_timestamp")
        val DRIVE_DOWNLOADED_SNAPSHOT_FINGERPRINT = stringPreferencesKey("drive_downloaded_snapshot_fingerprint")
        val DRIVE_LAST_STATUS_MESSAGE = stringPreferencesKey("drive_last_status_message")
        val DRIVE_LAST_ERROR_MESSAGE = stringPreferencesKey("drive_last_error_message")

        val SHARED_FOLDER_URI = stringPreferencesKey("shared_folder_uri")
        val GOOGLE_DRIVE_BOARD_FOLDER = stringPreferencesKey("google_drive_board_folder")
        val GOOGLE_DRIVE_BOARD_MOBILE_DATA = booleanPreferencesKey("google_drive_board_mobile_data")
        val SHARED_FOLDER_DISPLAY_NAME = stringPreferencesKey("shared_folder_display_name")
        val SHARED_FOLDER_PENDING_COPY_PATH = stringPreferencesKey("shared_folder_pending_copy_path")
        val SHARED_FOLDER_LAST_COPIED_FINGERPRINT = stringPreferencesKey("shared_folder_last_copied_fingerprint")
        val SHARED_FOLDER_LAST_COPIED_EPOCH_MS = longPreferencesKey("shared_folder_last_copied_epoch_ms")
        val SHARED_FOLDER_LAST_DOWNLOADED_NAME = stringPreferencesKey("shared_folder_last_downloaded_name")
        val SHARED_FOLDER_DOWNLOADED_SNAPSHOT_PATH = stringPreferencesKey("shared_folder_downloaded_snapshot_path")
        val SHARED_FOLDER_DOWNLOADED_SNAPSHOT_TIMESTAMP = longPreferencesKey("shared_folder_downloaded_snapshot_timestamp")
        val SHARED_FOLDER_DOWNLOADED_SNAPSHOT_FINGERPRINT = stringPreferencesKey("shared_folder_downloaded_snapshot_fingerprint")
        val SHARED_FOLDER_LAST_STATUS_MESSAGE = stringPreferencesKey("shared_folder_last_status_message")
        val SHARED_FOLDER_LAST_ERROR_MESSAGE = stringPreferencesKey("shared_folder_last_error_message")
        val SHARED_FOLDER_ACCESS_REVOKED = booleanPreferencesKey("shared_folder_access_revoked")

        val CHILD_SHARED_FOLDER_URI = stringPreferencesKey("child_shared_folder_uri")
        val CHILD_SHARED_FOLDER_DISPLAY_NAME = stringPreferencesKey("child_shared_folder_display_name")
        val CHILD_SHARED_FOLDER_ACCESS_REVOKED = booleanPreferencesKey("child_shared_folder_access_revoked")
        val CHILD_ASSIGNED_PROFILE_ID = stringPreferencesKey("child_assigned_profile_id")
        val CHILD_ASSIGNED_PROFILE_NAME = stringPreferencesKey("child_assigned_profile_name")
        val CHILD_APPLIED_PUBLICATIONS_JSON = stringPreferencesKey("child_applied_publications_json")
        val LOCAL_PUBLISHED_REVISIONS_JSON = stringPreferencesKey("local_published_revisions_json")
        val LOCAL_PUBLISHED_BOARDS_JSON = stringPreferencesKey("local_published_boards_json")

        // 👉 NEW LAYOUT SETTINGS KEYS
        val GRID_TILE_SCALE = floatPreferencesKey("grid_tile_scale")
        val GRID_TILE_CONTAINER_SCALE = floatPreferencesKey("grid_tile_container_scale")
        val BAR_TILE_IMAGE_SCALE = floatPreferencesKey("bar_tile_image_scale")
        val BAR_TILE_TITLE_SCALE = floatPreferencesKey("bar_tile_title_scale")
        val ACTION_BUTTON_SCALE = floatPreferencesKey("action_button_scale")
        val SHOW_SENTENCE_BAR = booleanPreferencesKey("show_sentence_bar")
        val SHOW_BACK_BUTTON = booleanPreferencesKey("show_back_button")
        val SHOW_BACKSPACE_BUTTON = booleanPreferencesKey("show_backspace_button")
        val SHOW_SPEAK_BUTTON = booleanPreferencesKey("show_speak_button")
        val HOME_IN_ACTION_BAR = booleanPreferencesKey("home_in_action_bar")
        val GRID_COLUMNS = intPreferencesKey("grid_columns")
        val GRID_ROWS = intPreferencesKey("grid_rows")
        val KEEP_PORTRAIT_LAYOUT = booleanPreferencesKey("keep_portrait_layout_in_landscape")
        val DEFAULT_KEEP_PORTRAIT_LAYOUT = booleanPreferencesKey("default_keep_portrait_layout_in_landscape")

        // Saved user-default layout settings
        val DEFAULT_GRID_COLUMNS =
            intPreferencesKey("default_grid_columns")

        val DEFAULT_GRID_ROWS =
            intPreferencesKey("default_grid_rows")

        val DEFAULT_GRID_TILE_SCALE =
            floatPreferencesKey("default_grid_tile_scale")

        val DEFAULT_GRID_TILE_CONTAINER_SCALE =
            floatPreferencesKey("default_grid_tile_container_scale")

        val DEFAULT_BAR_TILE_IMAGE_SCALE =
            floatPreferencesKey("default_bar_tile_image_scale")

        val DEFAULT_BAR_TILE_TITLE_SCALE =
            floatPreferencesKey("default_bar_tile_title_scale")

        val DEFAULT_ACTION_BUTTON_SCALE =
            floatPreferencesKey("default_action_button_scale")

        val DEFAULT_SHOW_SENTENCE_BAR =
            booleanPreferencesKey("default_show_sentence_bar")

        val DEFAULT_SHOW_BACK_BUTTON =
            booleanPreferencesKey("default_show_back_button")

        val DEFAULT_SHOW_BACKSPACE_BUTTON =
            booleanPreferencesKey("default_show_backspace_button")

        val DEFAULT_SHOW_SPEAK_BUTTON =
            booleanPreferencesKey("default_show_speak_button")

        val DEFAULT_HOME_IN_ACTION_BAR =
            booleanPreferencesKey("default_home_in_action_bar")
    }

    // OPTIMIZATION: Unified upstream flow.
    // We attach the disk-read error handling exactly once, rather than re-allocating
    // it for every single setting property.
    private val basePreferencesFlow: Flow<Preferences> = store.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }

    val activeProfileIdFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.ACTIVE_PROFILE_ID]
        }
        // OPTIMIZATION: Firewalls the flow. If the user changes 'Speak on Press',
        // this flow will ignore the DataStore file update and NOT emit a duplicate profile ID.
        .distinctUntilChanged()

    val selectedCustomProfileIdFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.SELECTED_CUSTOM_PROFILE_ID]
        }
        .distinctUntilChanged()

    val freeCustomProfileLockedFlow: Flow<Boolean> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.FREE_CUSTOM_PROFILE_LOCKED] ?: false
        }
        .distinctUntilChanged()

    val speakOnTilePressFlow: Flow<Boolean> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.SPEAK_ON_TILE_PRESS] ?: true
        }
        .distinctUntilChanged()

    val tilesUseTtsFlow: Flow<Boolean> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.TILES_USE_TTS] ?: true
        }
        .distinctUntilChanged()

    val userGenderFlow: Flow<Gender> = basePreferencesFlow
        .map { preferences ->
            val genderStr = preferences[PreferencesKeys.USER_GENDER]
            if (genderStr != null) {
                try {
                    Gender.valueOf(genderStr)
                } catch (_: Exception) {
                    Gender.MALE
                }
            } else {
                Gender.MALE
            }
        }
        .distinctUntilChanged()

    val languageCodeFlow: Flow<String> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.LANGUAGE_CODE] ?: "he"
        }
        .distinctUntilChanged()

    val interfaceLanguageCodeFlow: Flow<String> = basePreferencesFlow
        .map { preferences ->
            LocaleHelper.normalize(
                preferences[PreferencesKeys.INTERFACE_LANGUAGE_CODE]
                    ?: preferences[PreferencesKeys.LANGUAGE_CODE]
                    ?: "he",
            )
        }
        .distinctUntilChanged()

    val isLanguageSeparationMigratedFlow: Flow<Boolean> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.LANGUAGE_SEPARATION_MIGRATED] ?: false
        }
        .distinctUntilChanged()

    val automaticBackupsEnabledFlow: Flow<Boolean> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.AUTOMATIC_BACKUPS_ENABLED] ?: false
        }
        .distinctUntilChanged()

    val automaticBackupPendingFlow: Flow<Boolean> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.AUTOMATIC_BACKUP_PENDING] ?: false
        }
        .distinctUntilChanged()

    val automaticBackupLastCheckedEpochMsFlow: Flow<Long?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.AUTOMATIC_BACKUP_LAST_CHECKED_EPOCH_MS]
        }
        .distinctUntilChanged()

    val debugFamilyOverrideFlow: Flow<Boolean> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.DEBUG_FAMILY_OVERRIDE] ?: false
        }
        .distinctUntilChanged()

    val driveBackupRoleFlow: Flow<DriveBackupRole> = basePreferencesFlow
        .map { preferences ->
            val raw = preferences[PreferencesKeys.DRIVE_BACKUP_ROLE]
            DriveBackupRole.entries.firstOrNull { it.name == raw } ?: DriveBackupRole.NONE
        }
        .distinctUntilChanged()

    val driveAccountEmailFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.DRIVE_ACCOUNT_EMAIL]
        }
        .distinctUntilChanged()

    val drivePendingUploadPathFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.DRIVE_PENDING_UPLOAD_PATH]
        }
        .distinctUntilChanged()

    val driveLastUploadedFingerprintFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.DRIVE_LAST_UPLOADED_FINGERPRINT]
        }
        .distinctUntilChanged()

    val driveLastUploadedEpochMsFlow: Flow<Long?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.DRIVE_LAST_UPLOADED_EPOCH_MS]
        }
        .distinctUntilChanged()

    val driveLastDownloadedFileIdFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.DRIVE_LAST_DOWNLOADED_FILE_ID]
        }
        .distinctUntilChanged()

    val driveDownloadedSnapshotPathFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.DRIVE_DOWNLOADED_SNAPSHOT_PATH]
        }
        .distinctUntilChanged()

    val driveDownloadedSnapshotTimestampFlow: Flow<Long?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.DRIVE_DOWNLOADED_SNAPSHOT_TIMESTAMP]
        }
        .distinctUntilChanged()

    val driveDownloadedSnapshotFingerprintFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.DRIVE_DOWNLOADED_SNAPSHOT_FINGERPRINT]
        }
        .distinctUntilChanged()

    val driveLastStatusMessageFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.DRIVE_LAST_STATUS_MESSAGE]
        }
        .distinctUntilChanged()

    val driveLastErrorMessageFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.DRIVE_LAST_ERROR_MESSAGE]
        }
        .distinctUntilChanged()

    val sharedFolderUriFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.SHARED_FOLDER_URI]
        }
        .distinctUntilChanged()

    val googleDriveBoardUploadFlow: Flow<GoogleDriveBoardUploadSettings> = basePreferencesFlow
        .map { preferences ->
            val folder = preferences[PreferencesKeys.GOOGLE_DRIVE_BOARD_FOLDER]
            GoogleDriveBoardUploadSettings(
                folderUri = folder,
                allowMobileData = folder != null && preferences[PreferencesKeys.GOOGLE_DRIVE_BOARD_MOBILE_DATA] == true,
            )
        }.distinctUntilChanged()

    suspend fun updateGoogleDriveBoardUpload(allowMobileData: Boolean, selectedFolderUri: String? = null) {
        store.edit { preferences ->
            if (selectedFolderUri != null) preferences[PreferencesKeys.GOOGLE_DRIVE_BOARD_FOLDER] = selectedFolderUri
            preferences[PreferencesKeys.GOOGLE_DRIVE_BOARD_MOBILE_DATA] =
                allowMobileData && preferences[PreferencesKeys.GOOGLE_DRIVE_BOARD_FOLDER] != null
        }
    }

    val sharedFolderDisplayNameFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.SHARED_FOLDER_DISPLAY_NAME]
        }
        .distinctUntilChanged()

    val sharedFolderPendingCopyPathFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.SHARED_FOLDER_PENDING_COPY_PATH]
        }
        .distinctUntilChanged()

    val sharedFolderLastCopiedFingerprintFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.SHARED_FOLDER_LAST_COPIED_FINGERPRINT]
        }
        .distinctUntilChanged()

    val sharedFolderLastCopiedEpochMsFlow: Flow<Long?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.SHARED_FOLDER_LAST_COPIED_EPOCH_MS]
        }
        .distinctUntilChanged()

    val sharedFolderLastDownloadedNameFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.SHARED_FOLDER_LAST_DOWNLOADED_NAME]
        }
        .distinctUntilChanged()

    val sharedFolderDownloadedSnapshotPathFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.SHARED_FOLDER_DOWNLOADED_SNAPSHOT_PATH]
        }
        .distinctUntilChanged()

    val sharedFolderDownloadedSnapshotTimestampFlow: Flow<Long?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.SHARED_FOLDER_DOWNLOADED_SNAPSHOT_TIMESTAMP]
        }
        .distinctUntilChanged()

    val sharedFolderDownloadedSnapshotFingerprintFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.SHARED_FOLDER_DOWNLOADED_SNAPSHOT_FINGERPRINT]
        }
        .distinctUntilChanged()

    val sharedFolderLastStatusMessageFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.SHARED_FOLDER_LAST_STATUS_MESSAGE]
        }
        .distinctUntilChanged()

    val sharedFolderLastErrorMessageFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.SHARED_FOLDER_LAST_ERROR_MESSAGE]
        }
        .distinctUntilChanged()

    val sharedFolderAccessRevokedFlow: Flow<Boolean> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.SHARED_FOLDER_ACCESS_REVOKED] ?: false
        }
        .distinctUntilChanged()

    val childSharedFolderUriFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.CHILD_SHARED_FOLDER_URI]
        }
        .distinctUntilChanged()

    val childSharedFolderDisplayNameFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.CHILD_SHARED_FOLDER_DISPLAY_NAME]
        }
        .distinctUntilChanged()

    val childSharedFolderAccessRevokedFlow: Flow<Boolean> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.CHILD_SHARED_FOLDER_ACCESS_REVOKED] ?: false
        }
        .distinctUntilChanged()

    val childAssignedProfileIdFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.CHILD_ASSIGNED_PROFILE_ID]
        }
        .distinctUntilChanged()

    val childAssignedProfileNameFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.CHILD_ASSIGNED_PROFILE_NAME]
        }
        .distinctUntilChanged()

    val childAppliedPublicationsJsonFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.CHILD_APPLIED_PUBLICATIONS_JSON]
        }
        .distinctUntilChanged()

    val localPublishedRevisionsJsonFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.LOCAL_PUBLISHED_REVISIONS_JSON]
        }
        .distinctUntilChanged()

    val localPublishedBoardsJsonFlow: Flow<String?> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.LOCAL_PUBLISHED_BOARDS_JSON]
        }
        .distinctUntilChanged()

    // 👉 NEW LAYOUT SETTINGS FLOWS

    val gridTileContainerScaleFlow: Flow<Float> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.GRID_TILE_CONTAINER_SCALE]
                ?: FACTORY_GRID_TILE_CONTAINER_SCALE
        }
        .distinctUntilChanged()

    val gridTileScaleFlow: Flow<Float> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.GRID_TILE_SCALE]
                ?: FACTORY_GRID_TILE_SCALE
        }
        .distinctUntilChanged()

    val actionButtonScaleFlow: Flow<Float> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.ACTION_BUTTON_SCALE]
                ?: FACTORY_ACTION_BUTTON_SCALE
        }
        .distinctUntilChanged()

    val showSentenceBarFlow: Flow<Boolean> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.SHOW_SENTENCE_BAR]
                ?: FACTORY_SHOW_SENTENCE_BAR
        }
        .distinctUntilChanged()

    val barTileImageScaleFlow: Flow<Float> =
        basePreferencesFlow
            .map { preferences ->
                preferences[
                    PreferencesKeys.BAR_TILE_IMAGE_SCALE
                ] ?: FACTORY_BAR_TILE_IMAGE_SCALE
            }
            .distinctUntilChanged()

    val barTileTitleScaleFlow: Flow<Float> =
        basePreferencesFlow
            .map { preferences ->
                preferences[
                    PreferencesKeys.BAR_TILE_TITLE_SCALE
                ] ?: FACTORY_BAR_TILE_TITLE_SCALE
            }
            .distinctUntilChanged()

    val showBackButtonFlow: Flow<Boolean> =
        basePreferencesFlow
            .map { preferences ->
                preferences[
                    PreferencesKeys.SHOW_BACK_BUTTON
                ] ?: FACTORY_SHOW_BACK_BUTTON
            }
            .distinctUntilChanged()

    val showBackspaceButtonFlow: Flow<Boolean> =
        basePreferencesFlow
            .map { preferences ->
                preferences[
                    PreferencesKeys.SHOW_BACKSPACE_BUTTON
                ] ?: FACTORY_SHOW_BACKSPACE_BUTTON
            }
            .distinctUntilChanged()

    val showSpeakButtonFlow: Flow<Boolean> =
        basePreferencesFlow
            .map { preferences ->
                preferences[
                    PreferencesKeys.SHOW_SPEAK_BUTTON
                ] ?: FACTORY_SHOW_SPEAK_BUTTON
            }
            .distinctUntilChanged()

    val homeInActionBarFlow: Flow<Boolean> =
        basePreferencesFlow
            .map { preferences ->
                preferences[
                    PreferencesKeys.HOME_IN_ACTION_BAR
                ] ?: FACTORY_HOME_IN_ACTION_BAR
            }
            .distinctUntilChanged()

    val gridColumnsFlow: Flow<Int> =
        basePreferencesFlow
            .map { preferences ->
                preferences[PreferencesKeys.GRID_COLUMNS]
                    ?: FACTORY_GRID_COLUMNS
            }
            .distinctUntilChanged()

    val gridRowsFlow: Flow<Int> =
        basePreferencesFlow
            .map { preferences ->
                preferences[PreferencesKeys.GRID_ROWS]
                    ?: FACTORY_GRID_ROWS
            }
            .distinctUntilChanged()

    val keepPortraitLayoutInLandscapeFlow: Flow<Boolean> = basePreferencesFlow
        .map { preferences ->
            preferences[PreferencesKeys.KEEP_PORTRAIT_LAYOUT] ?: DEFAULT_KEEP_PORTRAIT_LAYOUT_IN_LANDSCAPE
        }
        .distinctUntilChanged()

    suspend fun updateActiveProfileId(profileId: String) {
        store.edit { preferences ->
            preferences[PreferencesKeys.ACTIVE_PROFILE_ID] = profileId
        }
    }

    suspend fun updateSelectedCustomProfileId(profileId: String?) {
        store.edit { preferences ->
            if (!profileId.isNullOrBlank()) {
                preferences[PreferencesKeys.SELECTED_CUSTOM_PROFILE_ID] = profileId
            } else {
                preferences.remove(PreferencesKeys.SELECTED_CUSTOM_PROFILE_ID)
            }
        }
    }

    suspend fun updateActiveAndSelectedCustomProfile(
        activeProfileId: String,
        selectedCustomProfileId: String?,
    ) {
        store.edit { preferences ->
            preferences[PreferencesKeys.ACTIVE_PROFILE_ID] = activeProfileId
            if (!selectedCustomProfileId.isNullOrBlank()) {
                preferences[PreferencesKeys.SELECTED_CUSTOM_PROFILE_ID] = selectedCustomProfileId
            } else {
                preferences.remove(PreferencesKeys.SELECTED_CUSTOM_PROFILE_ID)
            }
        }
    }

    suspend fun readFreeCustomProfileLocked(): Boolean {
        val preferences = basePreferencesFlow.first()
        return preferences[PreferencesKeys.FREE_CUSTOM_PROFILE_LOCKED] ?: false
    }

    suspend fun updateFreeCustomProfileLocked(locked: Boolean) {
        store.edit { preferences ->
            preferences[PreferencesKeys.FREE_CUSTOM_PROFILE_LOCKED] = locked
        }
    }

    suspend fun updateFreeProfileSlot(
        activeProfileId: String,
        selectedCustomProfileId: String?,
        isFreeSlotLocked: Boolean,
    ) {
        store.edit { preferences ->
            preferences[PreferencesKeys.ACTIVE_PROFILE_ID] = activeProfileId
            if (!selectedCustomProfileId.isNullOrBlank()) {
                preferences[PreferencesKeys.SELECTED_CUSTOM_PROFILE_ID] = selectedCustomProfileId
            } else {
                preferences.remove(PreferencesKeys.SELECTED_CUSTOM_PROFILE_ID)
            }
            preferences[PreferencesKeys.FREE_CUSTOM_PROFILE_LOCKED] = isFreeSlotLocked
        }
    }

    suspend fun readDebugFamilyOverride(): Boolean {
        val preferences = basePreferencesFlow.first()
        return preferences[PreferencesKeys.DEBUG_FAMILY_OVERRIDE] ?: false
    }

    suspend fun updateAutomaticBackupsEnabled(enabled: Boolean) {
        store.edit { preferences ->
            preferences[PreferencesKeys.AUTOMATIC_BACKUPS_ENABLED] = enabled
        }
    }

    suspend fun updateAutomaticBackupPending(pending: Boolean) {
        store.edit { preferences ->
            preferences[PreferencesKeys.AUTOMATIC_BACKUP_PENDING] = pending
        }
    }

    suspend fun updateAutomaticBackupLastCheckedEpochMs(epochMs: Long) {
        store.edit { preferences ->
            preferences[PreferencesKeys.AUTOMATIC_BACKUP_LAST_CHECKED_EPOCH_MS] = epochMs
        }
    }

    suspend fun updateDebugFamilyOverride(enabled: Boolean) {
        store.edit { preferences ->
            preferences[PreferencesKeys.DEBUG_FAMILY_OVERRIDE] = enabled
        }
    }

    suspend fun updateDriveBackupRole(role: DriveBackupRole) {
        store.edit { preferences ->
            preferences[PreferencesKeys.DRIVE_BACKUP_ROLE] = role.name
        }
    }

    suspend fun updateDriveAccountEmail(email: String?) {
        store.edit { preferences ->
            if (email == null) {
                preferences.remove(PreferencesKeys.DRIVE_ACCOUNT_EMAIL)
            } else {
                preferences[PreferencesKeys.DRIVE_ACCOUNT_EMAIL] = email
            }
        }
    }

    suspend fun updateDrivePendingUploadPath(path: String?) {
        store.edit { preferences ->
            if (path == null) {
                preferences.remove(PreferencesKeys.DRIVE_PENDING_UPLOAD_PATH)
            } else {
                preferences[PreferencesKeys.DRIVE_PENDING_UPLOAD_PATH] = path
            }
        }
    }

    suspend fun clearDrivePendingUploadPathIfMatches(path: String) {
        store.edit { preferences ->
            if (preferences[PreferencesKeys.DRIVE_PENDING_UPLOAD_PATH] == path) {
                preferences.remove(PreferencesKeys.DRIVE_PENDING_UPLOAD_PATH)
            }
        }
    }

    suspend fun updateDriveLastUploadedSnapshot(fingerprint: String?, epochMs: Long?) {
        store.edit { preferences ->
            if (fingerprint == null) {
                preferences.remove(PreferencesKeys.DRIVE_LAST_UPLOADED_FINGERPRINT)
            } else {
                preferences[PreferencesKeys.DRIVE_LAST_UPLOADED_FINGERPRINT] = fingerprint
            }
            if (epochMs == null) {
                preferences.remove(PreferencesKeys.DRIVE_LAST_UPLOADED_EPOCH_MS)
            } else {
                preferences[PreferencesKeys.DRIVE_LAST_UPLOADED_EPOCH_MS] = epochMs
            }
        }
    }

    suspend fun updateDriveDownloadedSnapshot(
        path: String?,
        timestampMs: Long?,
        fingerprint: String?,
        fileId: String?,
    ) {
        store.edit { preferences ->
            if (path == null) {
                preferences.remove(PreferencesKeys.DRIVE_DOWNLOADED_SNAPSHOT_PATH)
                preferences.remove(PreferencesKeys.DRIVE_DOWNLOADED_SNAPSHOT_TIMESTAMP)
                preferences.remove(PreferencesKeys.DRIVE_DOWNLOADED_SNAPSHOT_FINGERPRINT)
            } else {
                preferences[PreferencesKeys.DRIVE_DOWNLOADED_SNAPSHOT_PATH] = path
                if (timestampMs != null) {
                    preferences[PreferencesKeys.DRIVE_DOWNLOADED_SNAPSHOT_TIMESTAMP] = timestampMs
                }
                if (fingerprint != null) {
                    preferences[PreferencesKeys.DRIVE_DOWNLOADED_SNAPSHOT_FINGERPRINT] = fingerprint
                }
            }
            if (fileId != null) {
                preferences[PreferencesKeys.DRIVE_LAST_DOWNLOADED_FILE_ID] = fileId
            }
        }
    }

    suspend fun updateDriveSyncStatus(statusMessage: String?, errorMessage: String?) {
        store.edit { preferences ->
            if (statusMessage == null) {
                preferences.remove(PreferencesKeys.DRIVE_LAST_STATUS_MESSAGE)
            } else {
                preferences[PreferencesKeys.DRIVE_LAST_STATUS_MESSAGE] = statusMessage
            }
            if (errorMessage == null) {
                preferences.remove(PreferencesKeys.DRIVE_LAST_ERROR_MESSAGE)
            } else {
                preferences[PreferencesKeys.DRIVE_LAST_ERROR_MESSAGE] = errorMessage
            }
        }
    }

    suspend fun updateSharedFolderConfig(uri: String?, displayName: String?, accessRevoked: Boolean = false) {
        store.edit { preferences ->
            if (uri == null) {
                preferences.remove(PreferencesKeys.SHARED_FOLDER_URI)
                preferences.remove(PreferencesKeys.SHARED_FOLDER_DISPLAY_NAME)
            } else {
                preferences[PreferencesKeys.SHARED_FOLDER_URI] = uri
                if (displayName != null) {
                    preferences[PreferencesKeys.SHARED_FOLDER_DISPLAY_NAME] = displayName
                } else {
                    preferences.remove(PreferencesKeys.SHARED_FOLDER_DISPLAY_NAME)
                }
            }
            preferences[PreferencesKeys.SHARED_FOLDER_ACCESS_REVOKED] = accessRevoked
        }
    }

    suspend fun updateSharedFolderAccessRevoked(revoked: Boolean) {
        store.edit { preferences ->
            preferences[PreferencesKeys.SHARED_FOLDER_ACCESS_REVOKED] = revoked
        }
    }

    suspend fun updateSharedFolderPendingCopyPath(path: String?) {
        store.edit { preferences ->
            if (path == null) {
                preferences.remove(PreferencesKeys.SHARED_FOLDER_PENDING_COPY_PATH)
            } else {
                preferences[PreferencesKeys.SHARED_FOLDER_PENDING_COPY_PATH] = path
            }
        }
    }

    suspend fun updateSharedFolderLastCopiedSnapshot(fingerprint: String?, epochMs: Long?) {
        store.edit { preferences ->
            if (fingerprint == null) {
                preferences.remove(PreferencesKeys.SHARED_FOLDER_LAST_COPIED_FINGERPRINT)
            } else {
                preferences[PreferencesKeys.SHARED_FOLDER_LAST_COPIED_FINGERPRINT] = fingerprint
            }
            if (epochMs == null) {
                preferences.remove(PreferencesKeys.SHARED_FOLDER_LAST_COPIED_EPOCH_MS)
            } else {
                preferences[PreferencesKeys.SHARED_FOLDER_LAST_COPIED_EPOCH_MS] = epochMs
            }
        }
    }

    suspend fun updateSharedFolderDownloadedSnapshot(
        path: String?,
        timestampMs: Long?,
        fingerprint: String?,
        fileName: String?,
    ) {
        store.edit { preferences ->
            if (path == null) {
                preferences.remove(PreferencesKeys.SHARED_FOLDER_DOWNLOADED_SNAPSHOT_PATH)
                preferences.remove(PreferencesKeys.SHARED_FOLDER_DOWNLOADED_SNAPSHOT_TIMESTAMP)
                preferences.remove(PreferencesKeys.SHARED_FOLDER_DOWNLOADED_SNAPSHOT_FINGERPRINT)
            } else {
                preferences[PreferencesKeys.SHARED_FOLDER_DOWNLOADED_SNAPSHOT_PATH] = path
                if (timestampMs != null) {
                    preferences[PreferencesKeys.SHARED_FOLDER_DOWNLOADED_SNAPSHOT_TIMESTAMP] = timestampMs
                }
                if (fingerprint != null) {
                    preferences[PreferencesKeys.SHARED_FOLDER_DOWNLOADED_SNAPSHOT_FINGERPRINT] = fingerprint
                }
            }
            if (fileName != null) {
                preferences[PreferencesKeys.SHARED_FOLDER_LAST_DOWNLOADED_NAME] = fileName
            }
        }
    }

    suspend fun updateSharedFolderSyncStatus(statusMessage: String?, errorMessage: String?) {
        store.edit { preferences ->
            if (statusMessage == null) {
                preferences.remove(PreferencesKeys.SHARED_FOLDER_LAST_STATUS_MESSAGE)
            } else {
                preferences[PreferencesKeys.SHARED_FOLDER_LAST_STATUS_MESSAGE] = statusMessage
            }
            if (errorMessage == null) {
                preferences.remove(PreferencesKeys.SHARED_FOLDER_LAST_ERROR_MESSAGE)
            } else {
                preferences[PreferencesKeys.SHARED_FOLDER_LAST_ERROR_MESSAGE] = errorMessage
            }
        }
    }

    suspend fun updateChildSharedFolderConfig(
        uri: String?,
        displayName: String?,
        accessRevoked: Boolean = false,
    ) {
        store.edit { preferences ->
            if (uri.isNullOrBlank()) {
                preferences.remove(PreferencesKeys.CHILD_SHARED_FOLDER_URI)
                preferences.remove(PreferencesKeys.CHILD_SHARED_FOLDER_DISPLAY_NAME)
            } else {
                preferences[PreferencesKeys.CHILD_SHARED_FOLDER_URI] = uri
                if (!displayName.isNullOrBlank()) {
                    preferences[PreferencesKeys.CHILD_SHARED_FOLDER_DISPLAY_NAME] = displayName
                } else {
                    preferences.remove(PreferencesKeys.CHILD_SHARED_FOLDER_DISPLAY_NAME)
                }
            }
            preferences[PreferencesKeys.CHILD_SHARED_FOLDER_ACCESS_REVOKED] = accessRevoked
        }
    }

    suspend fun updateChildSharedFolderAccessRevoked(revoked: Boolean) {
        store.edit { preferences ->
            preferences[PreferencesKeys.CHILD_SHARED_FOLDER_ACCESS_REVOKED] = revoked
        }
    }

    suspend fun updateChildAssignedProfile(
        profileId: String?,
        profileName: String?,
    ) {
        store.edit { preferences ->
            if (profileId.isNullOrBlank()) {
                preferences.remove(PreferencesKeys.CHILD_ASSIGNED_PROFILE_ID)
                preferences.remove(PreferencesKeys.CHILD_ASSIGNED_PROFILE_NAME)
            } else {
                preferences[PreferencesKeys.CHILD_ASSIGNED_PROFILE_ID] = profileId
                if (!profileName.isNullOrBlank()) {
                    preferences[PreferencesKeys.CHILD_ASSIGNED_PROFILE_NAME] = profileName
                } else {
                    preferences.remove(PreferencesKeys.CHILD_ASSIGNED_PROFILE_NAME)
                }
            }
        }
    }

    suspend fun updateChildAppliedPublicationsJson(jsonPayload: String?) {
        store.edit { preferences ->
            if (jsonPayload.isNullOrBlank()) {
                preferences.remove(PreferencesKeys.CHILD_APPLIED_PUBLICATIONS_JSON)
            } else {
                preferences[PreferencesKeys.CHILD_APPLIED_PUBLICATIONS_JSON] = jsonPayload
            }
        }
    }

    suspend fun updateLocalPublishedRevisionsJson(jsonPayload: String?) {
        store.edit { preferences ->
            if (jsonPayload.isNullOrBlank()) {
                preferences.remove(PreferencesKeys.LOCAL_PUBLISHED_REVISIONS_JSON)
            } else {
                preferences[PreferencesKeys.LOCAL_PUBLISHED_REVISIONS_JSON] = jsonPayload
            }
        }
    }

    suspend fun updateLocalPublishedBoardsJson(jsonPayload: String?) {
        store.edit { preferences ->
            if (jsonPayload.isNullOrBlank()) {
                preferences.remove(PreferencesKeys.LOCAL_PUBLISHED_BOARDS_JSON)
            } else {
                preferences[PreferencesKeys.LOCAL_PUBLISHED_BOARDS_JSON] = jsonPayload
            }
        }
    }

    suspend fun updateSpeakOnTilePress(speak: Boolean) {
        store.edit { preferences ->
            preferences[PreferencesKeys.SPEAK_ON_TILE_PRESS] = speak
        }
        onBoardContentChanged?.invoke()
    }

    suspend fun updateTilesUseTts(value: Boolean) {
        store.edit { preferences ->
            preferences[PreferencesKeys.TILES_USE_TTS] = value
        }
        onBoardContentChanged?.invoke()
    }

    suspend fun updateUserGender(gender: Gender) {
        store.edit { preferences ->
            preferences[PreferencesKeys.USER_GENDER] = gender.name
        }
        onBoardContentChanged?.invoke()
    }

    suspend fun updateLanguageCode(languageCode: String) {
        store.edit { preferences ->
            preferences[PreferencesKeys.LANGUAGE_CODE] = languageCode
        }
    }

    suspend fun updateInterfaceLanguageCode(languageCode: String) {
        val normalized = LocaleHelper.normalize(languageCode)
        store.edit { preferences ->
            preferences[PreferencesKeys.INTERFACE_LANGUAGE_CODE] = normalized
            preferences[PreferencesKeys.LANGUAGE_SEPARATION_MIGRATED] = true
        }
    }

    suspend fun hasExplicitInterfaceLanguagePreference(): Boolean {
        val preferences = basePreferencesFlow.first()
        return preferences[PreferencesKeys.INTERFACE_LANGUAGE_CODE] != null
    }

    suspend fun hasExplicitLegacyLanguagePreference(): Boolean {
        val preferences = basePreferencesFlow.first()
        return preferences[PreferencesKeys.LANGUAGE_CODE] != null
    }

    suspend fun readLegacyLanguageCodeForMigration(): String {
        val preferences = basePreferencesFlow.first()
        return LocaleHelper.normalize(preferences[PreferencesKeys.LANGUAGE_CODE] ?: "he")
    }

    suspend fun markLanguageSeparationMigrated(interfaceLanguageCode: String) {
        val normalized = LocaleHelper.normalize(interfaceLanguageCode)
        store.edit { preferences ->
            if (preferences[PreferencesKeys.INTERFACE_LANGUAGE_CODE] == null) {
                preferences[PreferencesKeys.INTERFACE_LANGUAGE_CODE] = normalized
            }
            preferences[PreferencesKeys.LANGUAGE_SEPARATION_MIGRATED] = true
        }
    }

    // 👉 NEW LAYOUT SETTINGS UPDATE FUNCTIONS
    suspend fun updateGridTileScale(scale: Float) {
        store.edit { preferences ->
            preferences[PreferencesKeys.GRID_TILE_SCALE] = scale
        }
        onBoardContentChanged?.invoke()
    }

    suspend fun updateGridTileContainerScale(scale: Float) {
        store.edit { preferences ->
            preferences[PreferencesKeys.GRID_TILE_CONTAINER_SCALE] = scale
        }
        onBoardContentChanged?.invoke()
    }

    suspend fun updateBarTileImageScale(scale: Float) {
        store.edit { preferences ->
            preferences[PreferencesKeys.BAR_TILE_IMAGE_SCALE] = scale
        }
        onBoardContentChanged?.invoke()
    }

    suspend fun updateBarTileTitleScale(scale: Float) {
        store.edit { preferences ->
            preferences[PreferencesKeys.BAR_TILE_TITLE_SCALE] = scale
        }
        onBoardContentChanged?.invoke()
    }

    suspend fun updateActionButtonScale(scale: Float) {
        store.edit { preferences ->
            preferences[PreferencesKeys.ACTION_BUTTON_SCALE] = scale
        }
        onBoardContentChanged?.invoke()
    }

    suspend fun updateShowSentenceBar(show: Boolean) {
        store.edit { preferences ->
            preferences[PreferencesKeys.SHOW_SENTENCE_BAR] = show
        }
        onBoardContentChanged?.invoke()
    }

    suspend fun updateShowBackButton(show: Boolean) {
        store.edit { it[PreferencesKeys.SHOW_BACK_BUTTON] = show }
        onBoardContentChanged?.invoke()
    }
    suspend fun updateShowBackspaceButton(show: Boolean) {
        store.edit { it[PreferencesKeys.SHOW_BACKSPACE_BUTTON] = show }
        onBoardContentChanged?.invoke()
    }
    suspend fun updateShowSpeakButton(show: Boolean) {
        store.edit { it[PreferencesKeys.SHOW_SPEAK_BUTTON] = show }
        onBoardContentChanged?.invoke()
    }
    suspend fun updateHomeInActionBar(inActionBar: Boolean) {
        store.edit { it[PreferencesKeys.HOME_IN_ACTION_BAR] = inActionBar }
        onBoardContentChanged?.invoke()
    }

    suspend fun updateGridColumns(columns: Int) {
        store.edit { preferences ->
            preferences[PreferencesKeys.GRID_COLUMNS] = columns
        }
        onBoardContentChanged?.invoke()
    }

    suspend fun updateGridRows(rows: Int) {
        store.edit { preferences ->
            preferences[PreferencesKeys.GRID_ROWS] = rows
        }
        onBoardContentChanged?.invoke()
    }

    suspend fun updateKeepPortraitLayoutInLandscape(enabled: Boolean) {
        store.edit { it[PreferencesKeys.KEEP_PORTRAIT_LAYOUT] = enabled }
        onBoardContentChanged?.invoke()
    }

    suspend fun saveCurrentLayoutAsDefault() {
        store.edit { preferences ->
            preferences[PreferencesKeys.DEFAULT_KEEP_PORTRAIT_LAYOUT] =
                preferences[PreferencesKeys.KEEP_PORTRAIT_LAYOUT] ?: DEFAULT_KEEP_PORTRAIT_LAYOUT_IN_LANDSCAPE

            preferences[PreferencesKeys.DEFAULT_GRID_COLUMNS] =
                preferences[PreferencesKeys.GRID_COLUMNS]
                    ?: FACTORY_GRID_COLUMNS

            preferences[PreferencesKeys.DEFAULT_GRID_ROWS] =
                preferences[PreferencesKeys.GRID_ROWS]
                    ?: FACTORY_GRID_ROWS

            preferences[PreferencesKeys.DEFAULT_GRID_TILE_SCALE] =
                preferences[PreferencesKeys.GRID_TILE_SCALE]
                    ?: FACTORY_GRID_TILE_SCALE

            preferences[PreferencesKeys.DEFAULT_GRID_TILE_CONTAINER_SCALE] =
                preferences[PreferencesKeys.GRID_TILE_CONTAINER_SCALE]
                    ?: FACTORY_GRID_TILE_CONTAINER_SCALE

            preferences[PreferencesKeys.DEFAULT_BAR_TILE_IMAGE_SCALE] =
                preferences[PreferencesKeys.BAR_TILE_IMAGE_SCALE]
                    ?: FACTORY_BAR_TILE_IMAGE_SCALE

            preferences[PreferencesKeys.DEFAULT_BAR_TILE_TITLE_SCALE] =
                preferences[PreferencesKeys.BAR_TILE_TITLE_SCALE]
                    ?: FACTORY_BAR_TILE_TITLE_SCALE

            preferences[PreferencesKeys.DEFAULT_ACTION_BUTTON_SCALE] =
                preferences[PreferencesKeys.ACTION_BUTTON_SCALE]
                    ?: FACTORY_ACTION_BUTTON_SCALE

            preferences[PreferencesKeys.DEFAULT_SHOW_SENTENCE_BAR] =
                preferences[PreferencesKeys.SHOW_SENTENCE_BAR]
                    ?: FACTORY_SHOW_SENTENCE_BAR

            preferences[PreferencesKeys.DEFAULT_SHOW_BACK_BUTTON] =
                preferences[PreferencesKeys.SHOW_BACK_BUTTON]
                    ?: FACTORY_SHOW_BACK_BUTTON

            preferences[PreferencesKeys.DEFAULT_SHOW_BACKSPACE_BUTTON] =
                preferences[PreferencesKeys.SHOW_BACKSPACE_BUTTON]
                    ?: FACTORY_SHOW_BACKSPACE_BUTTON

            preferences[PreferencesKeys.DEFAULT_SHOW_SPEAK_BUTTON] =
                preferences[PreferencesKeys.SHOW_SPEAK_BUTTON]
                    ?: FACTORY_SHOW_SPEAK_BUTTON

            preferences[PreferencesKeys.DEFAULT_HOME_IN_ACTION_BAR] =
                preferences[PreferencesKeys.HOME_IN_ACTION_BAR]
                    ?: FACTORY_HOME_IN_ACTION_BAR
        }
        onBoardContentChanged?.invoke()
    }

    suspend fun restoreDefaultLayoutSettings() {
        store.edit { preferences ->
            preferences[PreferencesKeys.KEEP_PORTRAIT_LAYOUT] =
                preferences[PreferencesKeys.DEFAULT_KEEP_PORTRAIT_LAYOUT] ?: DEFAULT_KEEP_PORTRAIT_LAYOUT_IN_LANDSCAPE

            preferences[PreferencesKeys.GRID_COLUMNS] =
                preferences[PreferencesKeys.DEFAULT_GRID_COLUMNS]
                    ?: FACTORY_GRID_COLUMNS

            preferences[PreferencesKeys.GRID_ROWS] =
                preferences[PreferencesKeys.DEFAULT_GRID_ROWS]
                    ?: FACTORY_GRID_ROWS

            preferences[PreferencesKeys.GRID_TILE_SCALE] =
                preferences[PreferencesKeys.DEFAULT_GRID_TILE_SCALE]
                    ?: FACTORY_GRID_TILE_SCALE

            preferences[PreferencesKeys.GRID_TILE_CONTAINER_SCALE] =
                preferences[
                    PreferencesKeys.DEFAULT_GRID_TILE_CONTAINER_SCALE
                ] ?: FACTORY_GRID_TILE_CONTAINER_SCALE

            preferences[PreferencesKeys.BAR_TILE_IMAGE_SCALE] =
                preferences[PreferencesKeys.DEFAULT_BAR_TILE_IMAGE_SCALE]
                    ?: FACTORY_BAR_TILE_IMAGE_SCALE

            preferences[PreferencesKeys.BAR_TILE_TITLE_SCALE] =
                preferences[PreferencesKeys.DEFAULT_BAR_TILE_TITLE_SCALE]
                    ?: FACTORY_BAR_TILE_TITLE_SCALE

            preferences[PreferencesKeys.ACTION_BUTTON_SCALE] =
                preferences[PreferencesKeys.DEFAULT_ACTION_BUTTON_SCALE]
                    ?: FACTORY_ACTION_BUTTON_SCALE

            preferences[PreferencesKeys.SHOW_SENTENCE_BAR] =
                preferences[PreferencesKeys.DEFAULT_SHOW_SENTENCE_BAR]
                    ?: FACTORY_SHOW_SENTENCE_BAR

            preferences[PreferencesKeys.SHOW_BACK_BUTTON] =
                preferences[PreferencesKeys.DEFAULT_SHOW_BACK_BUTTON]
                    ?: FACTORY_SHOW_BACK_BUTTON

            preferences[PreferencesKeys.SHOW_BACKSPACE_BUTTON] =
                preferences[PreferencesKeys.DEFAULT_SHOW_BACKSPACE_BUTTON]
                    ?: FACTORY_SHOW_BACKSPACE_BUTTON

            preferences[PreferencesKeys.SHOW_SPEAK_BUTTON] =
                preferences[PreferencesKeys.DEFAULT_SHOW_SPEAK_BUTTON]
                    ?: FACTORY_SHOW_SPEAK_BUTTON

            preferences[PreferencesKeys.HOME_IN_ACTION_BAR] =
                preferences[PreferencesKeys.DEFAULT_HOME_IN_ACTION_BAR]
                    ?: FACTORY_HOME_IN_ACTION_BAR
        }
        onBoardContentChanged?.invoke()
    }

    suspend fun readExportedBoardSettings(
        boardLanguageCodeOverride: String? = null,
    ): ExportedBoardSettings {
        val preferences = basePreferencesFlow.first()
        val rawGender = preferences[PreferencesKeys.USER_GENDER]
        val normalizedGender = runCatching {
            if (rawGender != null) Gender.valueOf(rawGender).name else Gender.MALE.name
        }.getOrDefault(Gender.MALE.name)
        val normalizedBoardLanguage = LocaleHelper.normalize(
            boardLanguageCodeOverride
                ?: preferences[PreferencesKeys.LANGUAGE_CODE]
                ?: "he",
        )

        return ExportedBoardSettings(
            activeProfileId = preferences[PreferencesKeys.ACTIVE_PROFILE_ID],
            selectedCustomProfileId = preferences[PreferencesKeys.SELECTED_CUSTOM_PROFILE_ID],
            gridColumns = (preferences[PreferencesKeys.GRID_COLUMNS] ?: FACTORY_GRID_COLUMNS)
                .coerceIn(1, 8),
            gridRows = (preferences[PreferencesKeys.GRID_ROWS] ?: FACTORY_GRID_ROWS)
                .coerceIn(1, 10),
            gridTileScale = (preferences[PreferencesKeys.GRID_TILE_SCALE] ?: FACTORY_GRID_TILE_SCALE)
                .coerceIn(0.5f, 2f),
            gridTileContainerScale = (preferences[PreferencesKeys.GRID_TILE_CONTAINER_SCALE]
                ?: FACTORY_GRID_TILE_CONTAINER_SCALE).coerceIn(0.5f, 1f),
            barTileImageScale = (preferences[PreferencesKeys.BAR_TILE_IMAGE_SCALE]
                ?: FACTORY_BAR_TILE_IMAGE_SCALE).coerceIn(0.5f, 2f),
            barTileTitleScale = (preferences[PreferencesKeys.BAR_TILE_TITLE_SCALE]
                ?: FACTORY_BAR_TILE_TITLE_SCALE).coerceIn(0.5f, 2f),
            actionButtonScale = (preferences[PreferencesKeys.ACTION_BUTTON_SCALE]
                ?: FACTORY_ACTION_BUTTON_SCALE).coerceIn(0.5f, 2f),
            showSentenceBar = preferences[PreferencesKeys.SHOW_SENTENCE_BAR]
                ?: FACTORY_SHOW_SENTENCE_BAR,
            showBackButton = preferences[PreferencesKeys.SHOW_BACK_BUTTON]
                ?: FACTORY_SHOW_BACK_BUTTON,
            showBackspaceButton = preferences[PreferencesKeys.SHOW_BACKSPACE_BUTTON]
                ?: FACTORY_SHOW_BACKSPACE_BUTTON,
            showSpeakButton = preferences[PreferencesKeys.SHOW_SPEAK_BUTTON]
                ?: FACTORY_SHOW_SPEAK_BUTTON,
            homeInActionBar = preferences[PreferencesKeys.HOME_IN_ACTION_BAR]
                ?: FACTORY_HOME_IN_ACTION_BAR,
            speakOnTilePress = preferences[PreferencesKeys.SPEAK_ON_TILE_PRESS] ?: true,
            tilesUseTts = preferences[PreferencesKeys.TILES_USE_TTS] ?: true,
            userGender = normalizedGender,
            languageCode = normalizedBoardLanguage,
            boardLanguageCode = normalizedBoardLanguage,
            keepPortraitLayoutInLandscape = preferences[PreferencesKeys.KEEP_PORTRAIT_LAYOUT]
                ?: DEFAULT_KEEP_PORTRAIT_LAYOUT_IN_LANDSCAPE,
        )
    }

    suspend fun applyExportedBoardSettings(
        settings: ExportedBoardSettings,
        resolvedActiveProfileId: String? = settings.activeProfileId,
        resolvedSelectedCustomProfileId: String? = settings.selectedCustomProfileId,
    ) {
        val normalizedGender = runCatching {
            Gender.valueOf(settings.userGender).name
        }.getOrDefault(Gender.MALE.name)
        val normalizedBoardLanguage = settings.resolvedBoardLanguageCode()

        store.edit { preferences ->
            if (preferences[PreferencesKeys.INTERFACE_LANGUAGE_CODE] == null) {
                preferences[PreferencesKeys.INTERFACE_LANGUAGE_CODE] = LocaleHelper.normalize(
                    preferences[PreferencesKeys.LANGUAGE_CODE] ?: "he",
                )
            }
            preferences[PreferencesKeys.LANGUAGE_SEPARATION_MIGRATED] = true

            if (!resolvedActiveProfileId.isNullOrBlank()) {
                preferences[PreferencesKeys.ACTIVE_PROFILE_ID] = resolvedActiveProfileId
            } else {
                preferences.remove(PreferencesKeys.ACTIVE_PROFILE_ID)
            }
            if (!resolvedSelectedCustomProfileId.isNullOrBlank()) {
                preferences[PreferencesKeys.SELECTED_CUSTOM_PROFILE_ID] =
                    resolvedSelectedCustomProfileId
            } else {
                preferences.remove(PreferencesKeys.SELECTED_CUSTOM_PROFILE_ID)
            }
            preferences[PreferencesKeys.GRID_COLUMNS] = settings.gridColumns.coerceIn(1, 8)
            preferences[PreferencesKeys.GRID_ROWS] = settings.gridRows.coerceIn(1, 10)
            preferences[PreferencesKeys.KEEP_PORTRAIT_LAYOUT] = settings.keepPortraitLayoutInLandscape
            preferences[PreferencesKeys.GRID_TILE_SCALE] = settings.gridTileScale.coerceIn(0.5f, 2f)
            preferences[PreferencesKeys.GRID_TILE_CONTAINER_SCALE] =
                settings.gridTileContainerScale.coerceIn(0.5f, 1f)
            preferences[PreferencesKeys.BAR_TILE_IMAGE_SCALE] =
                settings.barTileImageScale.coerceIn(0.5f, 2f)
            preferences[PreferencesKeys.BAR_TILE_TITLE_SCALE] =
                settings.barTileTitleScale.coerceIn(0.5f, 2f)
            preferences[PreferencesKeys.ACTION_BUTTON_SCALE] =
                settings.actionButtonScale.coerceIn(0.5f, 2f)
            preferences[PreferencesKeys.SHOW_SENTENCE_BAR] = settings.showSentenceBar
            preferences[PreferencesKeys.SHOW_BACK_BUTTON] = settings.showBackButton
            preferences[PreferencesKeys.SHOW_BACKSPACE_BUTTON] = settings.showBackspaceButton
            preferences[PreferencesKeys.SHOW_SPEAK_BUTTON] = settings.showSpeakButton
            preferences[PreferencesKeys.HOME_IN_ACTION_BAR] = settings.homeInActionBar
            preferences[PreferencesKeys.SPEAK_ON_TILE_PRESS] = settings.speakOnTilePress
            preferences[PreferencesKeys.TILES_USE_TTS] = settings.tilesUseTts
            preferences[PreferencesKeys.USER_GENDER] = normalizedGender
            preferences[PreferencesKeys.LANGUAGE_CODE] = normalizedBoardLanguage
        }
    }

    suspend fun readRollbackSettingsSnapshot(): BoardSettingsSnapshot {
        val preferences = basePreferencesFlow.first()
        return BoardSettingsSnapshot(
            activeProfileId = preferences[PreferencesKeys.ACTIVE_PROFILE_ID],
            selectedCustomProfileId = preferences[PreferencesKeys.SELECTED_CUSTOM_PROFILE_ID],
            gridColumns = preferences[PreferencesKeys.GRID_COLUMNS],
            gridRows = preferences[PreferencesKeys.GRID_ROWS],
            gridTileScale = preferences[PreferencesKeys.GRID_TILE_SCALE],
            gridTileContainerScale = preferences[PreferencesKeys.GRID_TILE_CONTAINER_SCALE],
            barTileImageScale = preferences[PreferencesKeys.BAR_TILE_IMAGE_SCALE],
            barTileTitleScale = preferences[PreferencesKeys.BAR_TILE_TITLE_SCALE],
            actionButtonScale = preferences[PreferencesKeys.ACTION_BUTTON_SCALE],
            showSentenceBar = preferences[PreferencesKeys.SHOW_SENTENCE_BAR],
            showBackButton = preferences[PreferencesKeys.SHOW_BACK_BUTTON],
            showBackspaceButton = preferences[PreferencesKeys.SHOW_BACKSPACE_BUTTON],
            showSpeakButton = preferences[PreferencesKeys.SHOW_SPEAK_BUTTON],
            homeInActionBar = preferences[PreferencesKeys.HOME_IN_ACTION_BAR],
            speakOnTilePress = preferences[PreferencesKeys.SPEAK_ON_TILE_PRESS],
            tilesUseTts = preferences[PreferencesKeys.TILES_USE_TTS],
            userGender = preferences[PreferencesKeys.USER_GENDER],
            languageCode = preferences[PreferencesKeys.LANGUAGE_CODE],
            interfaceLanguageCode = preferences[PreferencesKeys.INTERFACE_LANGUAGE_CODE],
            languageSeparationMigrated = preferences[PreferencesKeys.LANGUAGE_SEPARATION_MIGRATED],
            freeCustomProfileLocked = preferences[PreferencesKeys.FREE_CUSTOM_PROFILE_LOCKED],
            keepPortraitLayoutInLandscape = preferences[PreferencesKeys.KEEP_PORTRAIT_LAYOUT],
        )
    }

    suspend fun restoreSettingsSnapshot(snapshot: BoardSettingsSnapshot) {
        store.edit { preferences ->
            fun <T> setOrRemove(key: Preferences.Key<T>, value: T?) {
                if (value != null) {
                    preferences[key] = value
                } else {
                    preferences.remove(key)
                }
            }

            setOrRemove(PreferencesKeys.ACTIVE_PROFILE_ID, snapshot.activeProfileId)
            setOrRemove(PreferencesKeys.SELECTED_CUSTOM_PROFILE_ID, snapshot.selectedCustomProfileId)
            setOrRemove(PreferencesKeys.GRID_COLUMNS, snapshot.gridColumns)
            setOrRemove(PreferencesKeys.GRID_ROWS, snapshot.gridRows)
            setOrRemove(PreferencesKeys.KEEP_PORTRAIT_LAYOUT, snapshot.keepPortraitLayoutInLandscape)
            setOrRemove(PreferencesKeys.GRID_TILE_SCALE, snapshot.gridTileScale)
            setOrRemove(PreferencesKeys.GRID_TILE_CONTAINER_SCALE, snapshot.gridTileContainerScale)
            setOrRemove(PreferencesKeys.BAR_TILE_IMAGE_SCALE, snapshot.barTileImageScale)
            setOrRemove(PreferencesKeys.BAR_TILE_TITLE_SCALE, snapshot.barTileTitleScale)
            setOrRemove(PreferencesKeys.ACTION_BUTTON_SCALE, snapshot.actionButtonScale)
            setOrRemove(PreferencesKeys.SHOW_SENTENCE_BAR, snapshot.showSentenceBar)
            setOrRemove(PreferencesKeys.SHOW_BACK_BUTTON, snapshot.showBackButton)
            setOrRemove(PreferencesKeys.SHOW_BACKSPACE_BUTTON, snapshot.showBackspaceButton)
            setOrRemove(PreferencesKeys.SHOW_SPEAK_BUTTON, snapshot.showSpeakButton)
            setOrRemove(PreferencesKeys.HOME_IN_ACTION_BAR, snapshot.homeInActionBar)
            setOrRemove(PreferencesKeys.SPEAK_ON_TILE_PRESS, snapshot.speakOnTilePress)
            setOrRemove(PreferencesKeys.TILES_USE_TTS, snapshot.tilesUseTts)
            setOrRemove(PreferencesKeys.USER_GENDER, snapshot.userGender)
            setOrRemove(PreferencesKeys.LANGUAGE_CODE, snapshot.languageCode)
            setOrRemove(PreferencesKeys.INTERFACE_LANGUAGE_CODE, snapshot.interfaceLanguageCode)
            setOrRemove(
                PreferencesKeys.LANGUAGE_SEPARATION_MIGRATED,
                snapshot.languageSeparationMigrated,
            )
            setOrRemove(
                PreferencesKeys.FREE_CUSTOM_PROFILE_LOCKED,
                snapshot.freeCustomProfileLocked,
            )
        }
    }
}
