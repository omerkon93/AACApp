package com.kon.myaacapp.ui.admin.system

import android.text.BidiFormatter
import android.text.TextDirectionHeuristics
import androidx.core.net.toUri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kon.myaacapp.R
import com.kon.myaacapp.core.locale.DownloadStatus
import com.kon.myaacapp.domain.entitlement.CaregiverInviteStatus
import com.kon.myaacapp.domain.entitlement.CaregiverSeatRole
import com.kon.myaacapp.domain.service.Gender
import com.kon.myaacapp.service.backup.onedrive.OneDrivePickerTarget
import androidx.compose.runtime.remember
import com.kon.myaacapp.ui.admin.components.AdminTutorial
import com.kon.myaacapp.ui.admin.components.AdminTutorialDialog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun AdminSystemSettings(
    state: SystemSettingsState,
    onAction: (SystemSettingsAction) -> Unit,
) {
    var showBackupStorageSetup by rememberSaveable { mutableStateOf(false) }
    var showShareAllProfiles by rememberSaveable { mutableStateOf(false) }
    var exportProfileId by rememberSaveable { mutableStateOf<String?>(null) }
    var showRestoreBackupPicker by rememberSaveable { mutableStateOf(false) }
    var driveTutorial by rememberSaveable { mutableStateOf<AdminTutorial?>(null) }
    var showDriveShare by rememberSaveable { mutableStateOf(false) }
    var driveShareEmail by rememberSaveable { mutableStateOf("") }
    val isGoogleDriveFolder = state.sharedFolderUri?.let {
        it.toUri().authority == "com.google.android.apps.docs.storage"
    } == true
    val activeTutorial = driveTutorial
    if (state.canUseSharedFolder && activeTutorial != null) {
        key(activeTutorial) {
            AdminTutorialDialog(
                tutorial = activeTutorial,
                onDismiss = { driveTutorial = null },
                onTroubleshoot = if (activeTutorial == AdminTutorial.SharedFolderConnection) {
                    { driveTutorial = AdminTutorial.SharedFolderTroubleshooting }
                } else {
                    null
                },
            )
        }
    } else if (state.canUseSharedFolder && showBackupStorageSetup) {
        AlertDialog(
            onDismissRequest = { showBackupStorageSetup = false },
            title = { Text(stringResource(R.string.shared_folder_setup_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(stringResource(R.string.shared_folder_setup_instructions))

                    if (state.languageCode == "he") {
                        TextButton(
                            onClick = { driveTutorial = AdminTutorial.FolderSetup },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.profile_folder_guide_title))
                        }
                        TextButton(
                            onClick = { driveTutorial = AdminTutorial.SharedFolderConnection },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.profile_connection_guide_title))
                        }
                    }
                    if (state.isSharedFolderConfigured && isGoogleDriveFolder) {
                        TextButton(
                            onClick = {
                                driveTutorial = if (state.languageCode == "he") {
                                    AdminTutorial.HebrewSharing
                                } else {
                                    AdminTutorial.Sharing
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.shared_folder_watch_tutorial))
                        }
                        OutlinedButton(
                            onClick = {
                                showBackupStorageSetup = false
                                showDriveShare = true
                            },
                            enabled = !state.isBusy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.shared_folder_share_title))
                        }
                    }
                    TextButton(
                        onClick = {
                            showBackupStorageSetup = false
                            onAction(
                                SystemSettingsAction.OpenOneDrivePickerClicked(
                                    OneDrivePickerTarget.CAREGIVER_READ_WRITE,
                                ),
                            )
                        },
                        enabled = !state.isBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.onedrive_folder_setup_options))
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.google_drive_board_mobile_data), modifier = Modifier.weight(1f))
                        Switch(
                            checked = state.allowGoogleDriveBoardMobileData,
                            enabled = !state.isBusy,
                            onCheckedChange = { enabled ->
                                if (enabled && state.googleDriveBoardFolderName == null) showBackupStorageSetup = false
                                onAction(SystemSettingsAction.SetGoogleDriveBoardMobileData(enabled))
                            },
                        )
                    }
                    Text(
                        text = stringResource(R.string.google_drive_board_mobile_data_help),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    state.googleDriveBoardFolderName?.let { folder ->
                        Text(stringResource(R.string.google_drive_board_selected_folder, folder))
                        TextButton(
                            onClick = {
                                showBackupStorageSetup = false
                                onAction(SystemSettingsAction.ChooseGoogleDriveBoardFolder)
                            },
                            enabled = !state.isBusy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.google_drive_board_change_folder))
                        }
                    }
                    if (!state.sharedFolderUri.isNullOrBlank()) {
                        TextButton(
                            onClick = {
                                showBackupStorageSetup = false
                                onAction(SystemSettingsAction.ClearSharedFolderClicked)
                            },
                            enabled = !state.isBusy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.shared_folder_clear_button))
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showBackupStorageSetup = false
                        onAction(SystemSettingsAction.ChooseSharedFolderClicked)
                    },
                    enabled = !state.isBusy,
                ) {
                    Text(stringResource(R.string.shared_folder_choose))
                }
            },
            dismissButton = {
                TextButton(onClick = { showBackupStorageSetup = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    if (state.oneDrivePicker.isVisible) {
        OneDriveFolderPickerDialog(
            pickerState = state.oneDrivePicker,
            isSystemBusy = state.isBusy,
            onAction = onAction,
        )
    }

    if (state.canUseSharedFolder && isGoogleDriveFolder && showDriveShare) {
        AlertDialog(
            onDismissRequest = {
                driveShareEmail = ""
                showDriveShare = false
            },
            title = { Text(stringResource(R.string.shared_folder_share_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val folder = state.sharedFolderDisplayName ?: stringResource(R.string.shared_folder_share_folder)
                    Text(stringResource(R.string.shared_folder_share_explanation, folder))
                    OutlinedTextField(
                        value = driveShareEmail,
                        onValueChange = { driveShareEmail = it },
                        label = { Text(stringResource(R.string.shared_folder_share_email)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                val recipient = driveShareEmail.trim()
                Button(
                    onClick = {
                        onAction(SystemSettingsAction.ShareFolderInDrive(recipient))
                        driveShareEmail = ""
                        showDriveShare = false
                    },
                    enabled = !state.isBusy && android.util.Patterns.EMAIL_ADDRESS.matcher(recipient).matches(),
                ) {
                    Text(stringResource(R.string.shared_folder_share_continue))
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    driveShareEmail = ""
                    showDriveShare = false
                }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    val speakOnTilePress =
        state.speakOnTilePress

    val tilesUseTts =
        state.tilesUseTts

    val langCode =
        state.languageCode

    val userGender =
        state.userGender

    val downloadStatus =
        state.languageDownloadStatus

    val onProfilesClick: () -> Unit = {
        onAction(
            SystemSettingsAction.OpenProfilesClicked
        )
    }

    val onToggleSpeak: (Boolean) -> Unit = { value ->
        onAction(
            SystemSettingsAction
                .SpeakOnTilePressChanged(
                    value = value,
                )
        )
    }

    val onToggleTilesUseTts: (Boolean) -> Unit = { value ->
        onAction(
            SystemSettingsAction.TilesUseTtsChanged(
                value = value,
            )
        )
    }

    val onMaleClick: () -> Unit = {
        onAction(
            SystemSettingsAction.GenderChanged(
                value = Gender.MALE,
            )
        )
    }

    val onFemaleClick: () -> Unit = {
        onAction(
            SystemSettingsAction.GenderChanged(
                value = Gender.FEMALE,
            )
        )
    }

    val onHebrewClick: () -> Unit = {
        onAction(
            SystemSettingsAction.LanguageChanged(
                languageCode = "he",
            )
        )
    }

    val onEnglishClick: () -> Unit = {
        onAction(
            SystemSettingsAction.LanguageChanged(
                languageCode = "en",
            )
        )
    }

    val onRetryLanguageClick: () -> Unit = {
        onAction(
            SystemSettingsAction.RetryLanguageChange
        )
    }

    val onSaveBackupClick: () -> Unit = {
        onAction(
            SystemSettingsAction.SaveBackupClicked
        )
    }

    val onExportClick: () -> Unit = {
        onAction(
            SystemSettingsAction.ShareBackupClicked
        )
    }

    val onImportClick: () -> Unit = {
        onAction(
            SystemSettingsAction.ImportBackupClicked
        )
    }

    val onShowReset: () -> Unit = {
        onAction(
            SystemSettingsAction
                .ShowResetConfirmation
        )
    }

    val onDismissReset: () -> Unit = {
        onAction(
            SystemSettingsAction
                .HideResetConfirmation
        )
    }

    val onConfirmReset: () -> Unit = {
        onAction(
            SystemSettingsAction.ConfirmReset
        )
    }

    if (state.showResetConfirmation) {
        AlertDialog(
            onDismissRequest = onDismissReset,
            title = { Text(stringResource(R.string.reset_confirm_title)) },
            text = { Text(stringResource(R.string.reset_confirm_msg)) },
            confirmButton = {
                Button(
                    onClick = onConfirmReset,
                    enabled = !state.isResetting,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(stringResource(R.string.ok))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onDismissReset,
                    enabled = !state.isResetting,
                ) {
                    Text(
                        text = stringResource(R.string.cancel)
                    )
                }
            },
        )
    }

    if (showShareAllProfiles) {
        ProfileFileExportDialog(
            title = stringResource(R.string.share_backup),
            canExport = state.canRunBackupOperation,
            onDismiss = { showShareAllProfiles = false },
            onShare = {
                showShareAllProfiles = false
                onExportClick()
            },
            onSave = {
                showShareAllProfiles = false
                onSaveBackupClick()
            },
        )
    }

    exportProfileId?.let { selectedId ->
        ProfileFileExportDialog(
            title = stringResource(R.string.board_sharing_export_profile_button),
            canExport = !state.isBusy && state.availableProfiles.any { it.profileId == selectedId },
            onDismiss = { exportProfileId = null },
            onShare = {
                exportProfileId = null
                onAction(SystemSettingsAction.ExportSelectedProfileClicked(selectedId, share = true))
            },
            onSave = {
                exportProfileId = null
                onAction(SystemSettingsAction.ExportSelectedProfileClicked(selectedId, share = false))
            },
            content = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    state.availableProfiles.forEach { profile ->
                        FilterChip(
                            selected = selectedId == profile.profileId,
                            onClick = { exportProfileId = profile.profileId },
                            label = { Text(profile.profileName) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            },
        )
    }

    if (state.hasFamilyEntitlement && showRestoreBackupPicker) {
        val bidi = BidiFormatter.getInstance(LocalLayoutDirection.current == LayoutDirection.Rtl)
        AlertDialog(
            onDismissRequest = { showRestoreBackupPicker = false },
            title = { Text(stringResource(R.string.backups_select_to_restore_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.auto_backup_disclaimer),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    state.autoBackupSnapshots.take(3).forEach { snapshot ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            ),
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = bidi.unicodeWrap(
                                            snapshot.formattedTimestamp,
                                            TextDirectionHeuristics.LTR,
                                        ),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = "${snapshot.sizeBytes / 1024} KB",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }

                                OutlinedButton(
                                    onClick = {
                                        showRestoreBackupPicker = false
                                        onAction(SystemSettingsAction.PromptRestoreSnapshot(snapshot))
                                    },
                                    enabled = !state.isBusy,
                                    shape = RoundedCornerShape(8.dp),
                                ) {
                                    Text(stringResource(R.string.auto_backup_restore))
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showRestoreBackupPicker = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    val restoreSnapshot = state.pendingRestoreSnapshot.takeIf { state.hasFamilyEntitlement }
    if (restoreSnapshot != null) {
        val bidi = BidiFormatter.getInstance(LocalLayoutDirection.current == LayoutDirection.Rtl)
        AlertDialog(
            onDismissRequest = {
                onAction(SystemSettingsAction.DismissRestoreSnapshot)
            },
            title = { Text(stringResource(R.string.auto_backup_restore_confirm_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = stringResource(
                                R.string.auto_backup_restore_file_name,
                                bidi.unicodeWrap(restoreSnapshot.fileName),
                            ),
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = stringResource(
                                R.string.auto_backup_restore_created_at,
                                bidi.unicodeWrap(restoreSnapshot.formattedTimestamp, TextDirectionHeuristics.LTR),
                            ),
                        )
                    }
                    Text(stringResource(R.string.auto_backup_restore_confirm_message))
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onAction(SystemSettingsAction.ConfirmRestoreSnapshot)
                    },
                    enabled = !state.isBusy,
                ) {
                    Text(stringResource(R.string.auto_backup_restore))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        onAction(SystemSettingsAction.DismissRestoreSnapshot)
                    },
                    enabled = !state.isBusy,
                ) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    stringResource(R.string.general_settings),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(12.dp))

                Button(
                    onClick = onProfilesClick,
                    modifier = Modifier.fillMaxWidth(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.Person, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.profile_manager))
                }

                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(stringResource(R.string.speak_on_press))
                    Switch(
                        checked = speakOnTilePress,
                        onCheckedChange = onToggleSpeak,
                        enabled = !state.isBusy,
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    stringResource(R.string.grammatical_gender),
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = userGender == Gender.MALE,
                        onClick = onMaleClick,
                        label = { Text(stringResource(R.string.male)) },
                        enabled = !state.isBusy,
                    )
                    FilterChip(
                        selected = userGender == Gender.FEMALE,
                        onClick = onFemaleClick,
                        label = { Text(stringResource(R.string.female)) },
                        enabled = !state.isBusy,
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))
                Text(stringResource(R.string.language), style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(R.string.interface_language_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = langCode == "he",
                        onClick = onHebrewClick,
                        label = { Text(stringResource(R.string.hebrew)) },
                        enabled = state.canChangeLanguage
                    )
                    FilterChip(
                        selected = langCode == "en",
                        onClick = onEnglishClick,
                        label = { Text(stringResource(R.string.english)) },
                        enabled = state.canChangeLanguage
                    )

                    if (
                        downloadStatus is DownloadStatus.Downloading ||
                        downloadStatus is DownloadStatus.Installing
                    ) {
                        Spacer(modifier = Modifier.width(8.dp))
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp
                        )
                    }
                }

                when (downloadStatus) {
                    is DownloadStatus.Downloading -> Text(
                        stringResource(
                            R.string.downloading_lang,
                            downloadStatus.progress
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )

                    is DownloadStatus.Installing -> Text(
                        stringResource(R.string.installing_lang),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )

                    is DownloadStatus.Error -> Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(
                                R.string.lang_download_failed,
                                downloadStatus.message
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = onRetryLanguageClick,
                            enabled = state.canChangeLanguage,
                        ) {
                            Text(stringResource(R.string.retry))
                        }
                    }

                    else -> {}
                }

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(stringResource(R.string.tiles_use_tts))
                    Checkbox(
                        checked = tilesUseTts,
                        onCheckedChange = onToggleTilesUseTts,
                        enabled = !state.isBusy,
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 4.dp),
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                Spacer(modifier = Modifier.height(8.dp))

                TextButton(
                    onClick = onShowReset,
                    enabled = !state.isBusy,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.reset_to_default))
                }

                if (state.isDebugBuild) {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.debug_family_override_label),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        Switch(
                            checked = state.debugFamilyOverrideActive,
                            onCheckedChange = { checked ->
                                onAction(SystemSettingsAction.ToggleDebugFamilyOverride(checked))
                            },
                            enabled = !state.isBusy,
                        )
                    }
                }
            }
        }

        if (state.hasFamilyEntitlement) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
            ) {
                val bidi = BidiFormatter.getInstance(LocalLayoutDirection.current == LayoutDirection.Rtl)
                val latestSnapshot = state.autoBackupSnapshots.firstOrNull()
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.profile_backups_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )

                    Text(
                        text = when {
                            latestSnapshot != null -> stringResource(
                                R.string.backups_last_saved,
                                bidi.unicodeWrap(latestSnapshot.formattedTimestamp, TextDirectionHeuristics.LTR),
                            )
                            else -> stringResource(R.string.backups_none_yet)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    if (state.isAutoBackingUp) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.auto_backup_backing_up),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }

                    if (state.isAutoRestoring) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.auto_backup_restoring),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }

                    if (state.isAutoBackupLastSuccess == false && !state.autoBackupLastMessage.isNullOrBlank()) {
                        Text(
                            text = state.autoBackupLastMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }

                    Button(
                        onClick = { showRestoreBackupPicker = true },
                        enabled = !state.isBusy && state.autoBackupSnapshots.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(Icons.Default.Restore, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.backups_restore_button))
                    }
                }
            }
        }

        if (state.hasFamilyEntitlement || (state.isSeatBackendConfigured && state.isCaregiverIdentityConfigured)) {
            FamilyPlusBoardSharingCard(
                state = state,
                onAction = onAction,
                onOpenFolderSetup = { showBackupStorageSetup = true },
            )
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                SettingsDisclosure(
                    title = stringResource(R.string.backups_more_options_title),
                    summary = stringResource(R.string.backups_more_options_summary),
                ) {
                    Text(
                        text = stringResource(R.string.system_file_all_profiles),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    OutlinedButton(
                        onClick = { showShareAllProfiles = true },
                        enabled = state.canRunBackupOperation,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = null,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = stringResource(R.string.share_backup))
                    }

                    OutlinedButton(
                        onClick = onImportClick,
                        enabled = state.canRunBackupOperation,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = null,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = stringResource(R.string.import_backup))
                    }

                    Text(
                        text = stringResource(R.string.backup_file_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )

                    Text(
                        text = stringResource(R.string.system_file_one_profile),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    OutlinedButton(
                        onClick = { onAction(SystemSettingsAction.ImportTherapistProfileClicked) },
                        enabled = !state.isBusy,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.board_sharing_import_therapist_button))
                    }

                    OutlinedButton(
                        onClick = {
                            exportProfileId = state.availableProfiles
                                .firstOrNull { it.profileId == state.activeProfileId }?.profileId
                                ?: state.availableProfiles.firstOrNull()?.profileId
                        },
                        enabled = !state.isBusy && state.availableProfiles.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(Icons.Default.Share, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.board_sharing_export_profile_button))
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun ProfileFileExportDialog(
    title: String,
    canExport: Boolean,
    onDismiss: () -> Unit,
    onShare: () -> Unit,
    onSave: () -> Unit,
    content: (@Composable () -> Unit)? = null,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = content,
        confirmButton = {
            Row {
                TextButton(onClick = onShare, enabled = canExport) {
                    Text(stringResource(R.string.system_share_profile_file))
                }
                TextButton(onClick = onSave, enabled = canExport) {
                    Text(stringResource(R.string.system_save_profile_file))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun SettingsDisclosure(
    title: String,
    summary: String?,
    content: @Composable () -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val expansionState = stringResource(
        if (expanded) R.string.system_section_expanded else R.string.system_section_collapsed,
    )

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button) { expanded = !expanded }
                .semantics { stateDescription = expansionState }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                if (!summary.isNullOrBlank()) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(
                imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null,
            )
        }
        if (expanded) content()
    }
}

@Composable
private fun FamilyPlusBoardSharingCard(
    state: SystemSettingsState,
    onAction: (SystemSettingsAction) -> Unit,
    onOpenFolderSetup: () -> Unit,
) {
    var secondCaregiverEmail by rememberSaveable { mutableStateOf("") }
    val bidi = BidiFormatter.getInstance(LocalLayoutDirection.current == LayoutDirection.Rtl)
    val invitationsAvailable = state.isSeatBackendConfigured && state.isCaregiverIdentityConfigured

    val publishedChildProfiles = remember(state.availablePublishedBoardsInChildFolder) {
        val seenIds = HashSet<String>()
        buildList {
            state.availablePublishedBoardsInChildFolder.forEach { published ->
                if (seenIds.add(published.profileId)) {
                    add(ProfileSummaryItem(published.profileId, published.profileName))
                }
            }
        }
    }

    val selectedPublishProfileName = state.availableProfiles.firstOrNull {
        it.profileId == state.selectedPublishProfileId
    }?.profileName

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(
                    if (state.hasFamilyEntitlement) R.string.board_sharing_section_title
                    else R.string.system_family_plus_access_title,
                ),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            if (!state.boardSharingErrorMessage.isNullOrBlank()) {
                Text(
                    text = state.boardSharingErrorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (state.hasFamilyEntitlement) {
                SettingsDisclosure(
                    title = stringResource(R.string.board_sharing_caregiver_heading),
                    summary = when {
                        state.allowGoogleDriveBoardMobileData -> state.googleDriveBoardFolderName
                        !state.isSharedFolderConfigured && state.isSharedFolderAccessRevoked ->
                            stringResource(R.string.system_reconnect_folder)
                        !state.isSharedFolderConfigured ->
                            stringResource(R.string.board_sharing_connect_folder)
                        else -> selectedPublishProfileName ?: state.sharedFolderDisplayName
                    },
                ) {
                    if (!state.isSharedFolderConfigured && !state.allowGoogleDriveBoardMobileData) {
                        if (state.isSharedFolderAccessRevoked) {
                            Text(
                                text = state.sharedFolderErrorMessage
                                    ?: stringResource(R.string.shared_folder_error_revoked),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.board_sharing_publish_folder_required),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        Button(
                            onClick = { onAction(SystemSettingsAction.ChooseSharedFolderClicked) },
                            enabled = !state.isBusy,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.board_sharing_connect_folder))
                        }

                        if (state.canUseSharedFolder) {
                            TextButton(
                                onClick = onOpenFolderSetup,
                                enabled = !state.isBusy,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(R.string.shared_folder_setup_title))
                            }
                        }

                        if (!state.isSharedFolderAccessRevoked && state.sharedFolderErrorMessage != null) {
                            Text(
                                text = state.sharedFolderErrorMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    } else {
                        if (state.allowGoogleDriveBoardMobileData) {
                            state.googleDriveBoardFolderName?.let { folder ->
                                Text(stringResource(R.string.google_drive_board_selected_folder, folder))
                            }
                        }
                        if (state.availableProfiles.isNotEmpty()) {
                            Text(
                                text = stringResource(R.string.board_sharing_select_profile_to_publish),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                state.availableProfiles.forEach { profile ->
                                    FilterChip(
                                        selected = state.selectedPublishProfileId == profile.profileId,
                                        onClick = {
                                            onAction(SystemSettingsAction.SelectProfileToPublish(profile.profileId))
                                        },
                                        label = { Text(profile.profileName) },
                                        enabled = !state.isBusy,
                                    )
                                }
                            }
                        }

                        Button(
                            onClick = { onAction(SystemSettingsAction.PublishSelectedBoardClicked) },
                            enabled = !state.isBusy &&
                                state.selectedPublishProfileId != null,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            if (state.isPublishingBoard) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.board_sharing_publishing))
                            } else {
                                Icon(Icons.Default.CloudUpload, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.board_sharing_publish_button))
                            }
                        }

                        val selectedPublication = state.selectedPublishProfileId?.let {
                            state.publishedBoardsByProfile[it]
                        }
                        val selectedRev = selectedPublication?.revision
                            ?: state.selectedPublishProfileId?.let {
                                state.publishedRevisionsByProfile[it]
                            }

                        if (selectedPublication != null) {
                            val formattedPubTime = remember(selectedPublication.publishedAtEpochMs) {
                                SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                                    .format(Date(selectedPublication.publishedAtEpochMs))
                            }
                            Text(
                                text = stringResource(
                                    R.string.board_sharing_last_published_at_revision,
                                    bidi.unicodeWrap(formattedPubTime, TextDirectionHeuristics.LTR),
                                    selectedPublication.revision,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else if (selectedRev != null) {
                            Text(
                                text = stringResource(R.string.board_sharing_last_published_revision, selectedRev),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        TextButton(
                            onClick = onOpenFolderSetup,
                            enabled = !state.isBusy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.shared_folder_setup_manage))
                        }
                    }
                }

                HorizontalDivider()

                val isChildFolderReady = !state.childSharedFolderUri.isNullOrBlank() &&
                    !state.isChildSharedFolderAccessRevoked
                val isChildConfigured = isChildFolderReady && !state.childAssignedProfileId.isNullOrBlank()

                SettingsDisclosure(
                    title = stringResource(R.string.board_sharing_child_setup_heading),
                    summary = when {
                        state.isChildSharedFolderAccessRevoked -> stringResource(R.string.system_reconnect_folder)
                        state.childSharedFolderUri.isNullOrBlank() ->
                            stringResource(R.string.board_sharing_child_connect_folder)
                        state.childAssignedProfileId.isNullOrBlank() ->
                            stringResource(R.string.board_sharing_child_no_profile_assigned)
                        else -> stringResource(
                            R.string.board_sharing_child_assigned_profile_value,
                            state.childAssignedProfileName ?: state.childAssignedProfileId,
                        )
                    },
                ) {
                    if (!isChildFolderReady) {
                        Text(
                            text = if (state.isChildSharedFolderAccessRevoked) {
                                state.childSharedFolderErrorMessage
                                    ?: stringResource(
                                        if (state.isChildSharedFolderSignInRequired) {
                                            R.string.child_board_onedrive_sign_in_required
                                        } else {
                                            R.string.child_board_access_revoked
                                        },
                                    )
                            } else {
                                stringResource(R.string.board_sharing_child_connect_prompt)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.isChildSharedFolderAccessRevoked) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )

                        if (!state.childAssignedProfileId.isNullOrBlank()) {
                            Text(
                                text = stringResource(
                                    R.string.board_sharing_child_assigned_profile_value,
                                    state.childAssignedProfileName ?: state.childAssignedProfileId,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }

                        Button(
                            onClick = { onAction(SystemSettingsAction.ConnectChildSharedFolderClicked) },
                            enabled = !state.isBusy,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.board_sharing_child_connect_folder))
                        }

                        if (!state.childSharedFolderUri.isNullOrBlank() || !state.childAssignedProfileId.isNullOrBlank()) {
                            TextButton(
                                onClick = { onAction(SystemSettingsAction.ClearChildSetupClicked) },
                                enabled = !state.isBusy,
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            ) {
                                Text(stringResource(R.string.board_sharing_child_disconnect_setup))
                            }
                        }
                    } else if (!isChildConfigured) {
                        Text(
                            text = stringResource(
                                R.string.board_sharing_child_folder_connected,
                                state.childSharedFolderDisplayName ?: state.childSharedFolderUri,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )

                        if (publishedChildProfiles.isNotEmpty()) {
                            Text(
                                text = stringResource(R.string.board_sharing_child_assign_profile_label),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                publishedChildProfiles.forEach { candidate ->
                                    FilterChip(
                                        selected = false,
                                        onClick = {
                                            onAction(
                                                SystemSettingsAction.AssignChildProfileSelected(
                                                    profileId = candidate.profileId,
                                                    profileName = candidate.profileName,
                                                ),
                                            )
                                        },
                                        label = { Text(candidate.profileName) },
                                        enabled = !state.isBusy,
                                    )
                                }
                            }
                        } else {
                            Text(
                                text = stringResource(R.string.board_sharing_child_no_published_boards),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        TextButton(
                            onClick = { onAction(SystemSettingsAction.RefreshChildFolderBoardsClicked) },
                            enabled = !state.isBusy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.board_sharing_child_refresh_folder_profiles))
                        }

                        OutlinedButton(
                            onClick = { onAction(SystemSettingsAction.ConnectChildSharedFolderClicked) },
                            enabled = !state.isBusy,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.system_change_folder))
                        }

                        TextButton(
                            onClick = { onAction(SystemSettingsAction.ClearChildSetupClicked) },
                            enabled = !state.isBusy,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        ) {
                            Text(stringResource(R.string.board_sharing_child_disconnect_setup))
                        }
                    } else {
                        Text(
                            text = stringResource(
                                R.string.board_sharing_child_assigned_profile_value,
                                state.childAssignedProfileName ?: state.childAssignedProfileId,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )

                        Text(
                            text = stringResource(R.string.board_sharing_child_setup_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        SettingsDisclosure(
                            title = stringResource(R.string.board_sharing_child_manage_setup),
                            summary = state.childSharedFolderDisplayName,
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.board_sharing_child_folder_connected,
                                    state.childSharedFolderDisplayName ?: state.childSharedFolderUri.orEmpty(),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )

                            if (publishedChildProfiles.isNotEmpty()) {
                                Text(
                                    text = stringResource(R.string.board_sharing_child_assign_profile_label),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    publishedChildProfiles.forEach { candidate ->
                                        FilterChip(
                                            selected = state.childAssignedProfileId == candidate.profileId,
                                            onClick = {
                                                onAction(
                                                    SystemSettingsAction.AssignChildProfileSelected(
                                                        profileId = candidate.profileId,
                                                        profileName = candidate.profileName,
                                                    ),
                                                )
                                            },
                                            label = { Text(candidate.profileName) },
                                            enabled = !state.isBusy,
                                        )
                                    }
                                }
                            } else {
                                Text(
                                    text = stringResource(R.string.board_sharing_child_no_published_boards),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            TextButton(
                                onClick = { onAction(SystemSettingsAction.RefreshChildFolderBoardsClicked) },
                                enabled = !state.isBusy,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.board_sharing_child_refresh_folder_profiles))
                            }

                            OutlinedButton(
                                onClick = { onAction(SystemSettingsAction.ConnectChildSharedFolderClicked) },
                                enabled = !state.isBusy,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Icon(Icons.Default.FolderOpen, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.system_change_folder))
                            }

                            TextButton(
                                onClick = { onAction(SystemSettingsAction.ClearChildSetupClicked) },
                                enabled = !state.isBusy,
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                            ) {
                                Text(stringResource(R.string.board_sharing_child_disconnect_setup))
                            }
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            onAction(
                                SystemSettingsAction.OpenOneDrivePickerClicked(
                                    OneDrivePickerTarget.CHILD_READ_ONLY,
                                ),
                            )
                        },
                        enabled = !state.isBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.onedrive_child_setup_options))
                    }
                }
            }

            if (invitationsAvailable) {
                if (state.hasFamilyEntitlement) HorizontalDivider()

                SettingsDisclosure(
                    title = stringResource(R.string.caregiver_seat_section_heading),
                    summary = state.caregiverAccountEmail ?: stringResource(R.string.caregiver_seat_not_signed_in),
                ) {
                    Text(
                        text = stringResource(R.string.caregiver_seat_drive_permission_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    if (!state.caregiverAccountEmail.isNullOrBlank()) {
                        Text(
                            text = stringResource(
                                R.string.caregiver_seat_signed_in_as,
                                state.caregiverAccountEmail,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        OutlinedButton(
                            onClick = { onAction(SystemSettingsAction.SignOutCaregiverAccountClicked) },
                            enabled = !state.isBusy,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(stringResource(R.string.caregiver_seat_sign_out_button))
                        }
                    } else {
                        Text(
                            text = stringResource(R.string.caregiver_seat_not_signed_in),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(
                            onClick = { onAction(SystemSettingsAction.SignInCaregiverAccountClicked) },
                            enabled = !state.isBusy,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.Default.Person, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.caregiver_seat_sign_in_button))
                        }
                    }

                    Button(
                        onClick = { onAction(SystemSettingsAction.RestoreAndLinkCaregiverPurchaseClicked) },
                        enabled = !state.isBusy,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(Icons.Default.Restore, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.caregiver_seat_restore_and_link_button))
                    }

                    if (!state.caregiverAccountEmail.isNullOrBlank()) {
                        TextButton(
                            onClick = { onAction(SystemSettingsAction.RefreshCaregiverSeatsClicked) },
                            enabled = !state.isBusy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.caregiver_seat_refresh_button))
                        }

                        Text(
                            text = stringResource(
                                R.string.caregiver_seat_usage_summary,
                                state.usedCaregiverSeats,
                                state.maxCaregiverSeats,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                        )

                        when (state.caregiverSeatRole) {
                            CaregiverSeatRole.OWNER -> {
                                Text(
                                    text = stringResource(R.string.caregiver_seat_owner_active_status),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            CaregiverSeatRole.INVITED_CAREGIVER -> {
                                Text(
                                    text = stringResource(R.string.caregiver_seat_invited_active_status),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            CaregiverSeatRole.NONE -> Unit
                        }

                        if (!state.invitedCaregiverEmail.isNullOrBlank() &&
                            state.invitedCaregiverStatus != null &&
                            state.invitedCaregiverStatus != CaregiverInviteStatus.REMOVED
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.caregiver_seat_invited_summary,
                                    state.invitedCaregiverEmail,
                                    state.invitedCaregiverStatus.name,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }

                        if (state.caregiverSeatRole == CaregiverSeatRole.OWNER) {
                            OutlinedTextField(
                                value = secondCaregiverEmail,
                                onValueChange = { secondCaregiverEmail = it },
                                label = { Text(stringResource(R.string.caregiver_seat_invite_email_label)) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                                enabled = !state.isBusy,
                                modifier = Modifier.fillMaxWidth(),
                            )

                            val hasActiveOrPendingInvite = !state.invitedCaregiverEmail.isNullOrBlank() &&
                                state.invitedCaregiverStatus != null &&
                                state.invitedCaregiverStatus != CaregiverInviteStatus.REMOVED

                            val trimmedEmail = secondCaregiverEmail.trim()
                            if (!hasActiveOrPendingInvite) {
                                Button(
                                    onClick = {
                                        onAction(SystemSettingsAction.InviteSecondCaregiverClicked(trimmedEmail))
                                        secondCaregiverEmail = ""
                                    },
                                    enabled = !state.isBusy && trimmedEmail.isNotEmpty(),
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Text(stringResource(R.string.caregiver_seat_invite_button))
                                }
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            onAction(SystemSettingsAction.ReplaceSecondCaregiverClicked(trimmedEmail))
                                            secondCaregiverEmail = ""
                                        },
                                        enabled = !state.isBusy && trimmedEmail.isNotEmpty(),
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(12.dp),
                                    ) {
                                        Text(stringResource(R.string.caregiver_seat_replace_button))
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            onAction(SystemSettingsAction.RemoveSecondCaregiverClicked)
                                        },
                                        enabled = !state.isBusy,
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(12.dp),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            contentColor = MaterialTheme.colorScheme.error,
                                        ),
                                    ) {
                                        Text(stringResource(R.string.caregiver_seat_remove_button))
                                    }
                                }
                            }
                        }
                    }

                    if (!state.caregiverSeatErrorMessage.isNullOrBlank()) {
                        Text(
                            text = state.caregiverSeatErrorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else if (!state.caregiverSeatStatusMessage.isNullOrBlank()) {
                        Text(
                            text = state.caregiverSeatStatusMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }
}
