package com.kon.myaacapp.ui.admin.system

import android.text.BidiFormatter
import android.text.TextDirectionHeuristics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Save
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kon.myaacapp.R
import com.kon.myaacapp.core.locale.DownloadStatus
import com.kon.myaacapp.domain.service.Gender
import com.kon.myaacapp.ui.admin.components.AdminTutorial
import com.kon.myaacapp.ui.admin.components.AdminTutorialDialog

@Composable
fun AdminSystemSettings(
    state: SystemSettingsState,
    onAction: (SystemSettingsAction) -> Unit,
) {
    var showBackupStorageSetup by rememberSaveable { mutableStateOf(false) }
    var driveTutorial by rememberSaveable { mutableStateOf<AdminTutorial?>(null) }
    var showDriveShare by rememberSaveable { mutableStateOf(false) }
    var driveShareEmail by rememberSaveable { mutableStateOf("") }
    val activeTutorial = driveTutorial
    if (com.kon.myaacapp.BuildConfig.DEBUG && activeTutorial != null) {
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
    } else if (showBackupStorageSetup) {
        AlertDialog(
            onDismissRequest = { showBackupStorageSetup = false },
            title = { Text(stringResource(R.string.shared_folder_setup_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (state.languageCode == "he" && com.kon.myaacapp.BuildConfig.DEBUG) {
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
                    if (state.isSharedFolderConfigured) {
                        if (com.kon.myaacapp.BuildConfig.DEBUG) {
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
                    Text(stringResource(R.string.shared_folder_setup_instructions))
                    Button(
                        onClick = {
                            showBackupStorageSetup = false
                            onAction(SystemSettingsAction.ChooseSharedFolderClicked)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.shared_folder_choose))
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
                TextButton(onClick = { showBackupStorageSetup = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    if (showDriveShare) {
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

    val restoreSnapshot = state.pendingRestoreSnapshot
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
            }
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    stringResource(R.string.backup_and_restore),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(12.dp))

                Button(
                    onClick = onSaveBackupClick,
                    enabled = state.canRunBackupOperation,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Save,
                        contentDescription = null,
                    )

                    Spacer(
                        modifier = Modifier.width(8.dp)
                    )

                    Text(
                        text = stringResource(
                            R.string.save_backup_locally
                        )
                    )
                }

                Spacer(
                    modifier = Modifier.height(8.dp)
                )

                OutlinedButton(
                    onClick = onExportClick,
                    enabled = state.canRunBackupOperation,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Share,
                        contentDescription = null,
                    )

                    Spacer(
                        modifier = Modifier.width(8.dp)
                    )

                    Text(
                        text = stringResource(
                            R.string.share_backup
                        )
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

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

                    Spacer(
                        modifier = Modifier.width(8.dp)
                    )

                    Text(
                        text = stringResource(
                            R.string.import_backup
                        )
                    )
                }

                Text(
                    text = stringResource(
                        R.string.backup_file_hint
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = 8.dp,
                            vertical = 4.dp,
                        ),
                )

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
            }
        }

        if (com.kon.myaacapp.BuildConfig.DEBUG) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.auto_backup_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )

                    Text(
                        text = stringResource(R.string.auto_backup_disclaimer),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Spacer(modifier = Modifier.height(4.dp))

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

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )

                    val isFamilyEligible = !state.isProfileCapEnforced ||
                        state.hasFamilyEntitlement ||
                        state.debugFamilyOverrideActive

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.auto_backup_toggle_label),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (!isFamilyEligible) {
                                Text(
                                    text = stringResource(R.string.auto_backup_family_required),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                        Switch(
                            checked = state.autoBackupEnabled,
                            onCheckedChange = { checked ->
                                onAction(SystemSettingsAction.ToggleAutoBackups(checked))
                            },
                            enabled = !state.isBusy && isFamilyEligible,
                        )
                    }

                    if (state.autoBackupEnabled) {
                        Spacer(modifier = Modifier.height(4.dp))

                        Button(
                            onClick = {
                                onAction(SystemSettingsAction.RunAutoBackupNow)
                            },
                            enabled = !state.isBusy,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.Default.Save, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.auto_backup_run_now))
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    onAction(SystemSettingsAction.SimulateFailedAutoBackup)
                                },
                                enabled = !state.isBusy,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.auto_backup_simulate_failure),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }

                            OutlinedButton(
                                onClick = {
                                    onAction(SystemSettingsAction.TriggerWorkManagerBackup)
                                },
                                enabled = !state.isBusy,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.auto_backup_trigger_workmanager),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }

                        if (state.isAutoBackingUp) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.auto_backup_backing_up), style = MaterialTheme.typography.bodySmall)
                            }
                        }

                        if (state.isAutoRestoring) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.auto_backup_restoring), style = MaterialTheme.typography.bodySmall)
                            }
                        }

                        state.autoBackupLastCheckedFormatted?.let { lastChecked ->
                            Text(
                                text = stringResource(R.string.auto_backup_last_checked, lastChecked),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        val statusText = when (state.autoBackupLastOutcome) {
                            com.kon.myaacapp.service.backup.AutomaticBackupOutcome.CREATED ->
                                stringResource(R.string.auto_backup_completed)
                            com.kon.myaacapp.service.backup.AutomaticBackupOutcome.NO_CHANGES ->
                                stringResource(R.string.auto_backup_no_changes)
                            com.kon.myaacapp.service.backup.AutomaticBackupOutcome.RESTORED ->
                                stringResource(R.string.auto_backup_restore_completed)
                            com.kon.myaacapp.service.backup.AutomaticBackupOutcome.RESTORE_FAILED ->
                                state.autoBackupLastMessage ?: stringResource(R.string.auto_backup_restore_failed)
                            com.kon.myaacapp.service.backup.AutomaticBackupOutcome.BUSY ->
                                stringResource(R.string.auto_backup_in_progress)
                            com.kon.myaacapp.service.backup.AutomaticBackupOutcome.FAILED ->
                                state.autoBackupLastMessage ?: stringResource(R.string.auto_backup_failed)
                            null -> state.autoBackupLastMessage
                        }

                        if (!statusText.isNullOrBlank()) {
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = if (state.isAutoBackupLastSuccess == false) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                            )
                        }

                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.auto_backup_recent_backups),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )

                        if (state.autoBackupSnapshots.isEmpty()) {
                            Text(
                                text = stringResource(R.string.auto_backup_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            state.autoBackupSnapshots.take(3).forEach { snapshot ->
                                Card(
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = androidx.compose.material3.CardDefaults.cardColors(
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
                                                text = snapshot.formattedTimestamp,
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
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 8.dp),
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )

                    Text(
                        text = stringResource(R.string.shared_folder_section_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (state.isSharedFolderAccessRevoked && state.sharedFolderErrorMessage == null) {
                            Text(
                                text = stringResource(R.string.shared_folder_error_revoked),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                fontWeight = FontWeight.SemiBold,
                            )
                        } else if (state.isSharedFolderConfigured) {
                            Text(
                                text = stringResource(
                                    R.string.shared_folder_selected,
                                    state.sharedFolderDisplayName ?: state.sharedFolderUri.orEmpty(),
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.shared_folder_not_selected),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        Button(
                            onClick = { showBackupStorageSetup = true },
                            enabled = !state.isBusy,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(
                                stringResource(
                                    if (!state.sharedFolderUri.isNullOrBlank()) R.string.shared_folder_setup_manage
                                    else R.string.shared_folder_setup_title,
                                ),
                            )
                        }
                    }

                    if (state.isSharedFolderConfigured) {
                        OutlinedButton(
                            onClick = { showDriveShare = true },
                            enabled = !state.isBusy,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.Default.Share, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.shared_folder_share_title))
                        }

                        if (state.languageCode == "he" && com.kon.myaacapp.BuildConfig.DEBUG) {
                            TextButton(
                                onClick = { driveTutorial = AdminTutorial.SaveAndLoad },
                                enabled = !state.isBusy,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(R.string.profile_transfer_guide_title))
                            }
                        }

                        if (state.sharedFolderLastCopyFormatted != null) {
                            Text(
                                text = stringResource(R.string.shared_folder_last_copy, state.sharedFolderLastCopyFormatted),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.shared_folder_no_copies),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        OutlinedButton(
                            onClick = { onAction(SystemSettingsAction.BackUpToSharedFolder) },
                            enabled = !state.isBusy,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.Default.CloudUpload, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.shared_folder_back_up_now))
                        }

                        if (state.isSharedFolderCopying) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.shared_folder_copying), style = MaterialTheme.typography.bodySmall)
                            }
                        }

                        OutlinedButton(
                            onClick = { onAction(SystemSettingsAction.RestoreFromSharedFolder) },
                            enabled = !state.isBusy,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.Default.Restore, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.shared_folder_restore_now))
                        }

                        if (state.isSharedFolderChecking) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.shared_folder_checking), style = MaterialTheme.typography.bodySmall)
                            }
                        }

                        if (state.isSharedFolderDownloading) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.shared_folder_downloading), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }

                    if (state.sharedFolderErrorMessage != null) {
                        Text(
                            text = state.sharedFolderErrorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else if (state.sharedFolderStatusMessage != null &&
                        (state.isSharedFolderConfigured || state.isSharedFolderChecking)
                    ) {
                        Text(
                            text = state.sharedFolderStatusMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(16.dp))
    }
}
