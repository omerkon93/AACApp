package com.kon.myaacapp.ui.admin.system

import android.content.ClipboardManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kon.myaacapp.R
import com.kon.myaacapp.service.backup.onedrive.OneDriveBrowseTab
import com.kon.myaacapp.service.backup.onedrive.OneDrivePickerTarget

@Composable
fun OneDriveFolderPickerDialog(
    pickerState: OneDrivePickerUiState,
    isSystemBusy: Boolean,
    onAction: (SystemSettingsAction) -> Unit,
) {
    val context = LocalContext.current
    var clipboardIsEmpty by remember { mutableStateOf(false) }
    val titleRes = if (pickerState.target == OneDrivePickerTarget.CAREGIVER_READ_WRITE) {
        R.string.onedrive_picker_caregiver_title
    } else {
        R.string.onedrive_picker_child_title
    }
    val subtitleRes = if (pickerState.target == OneDrivePickerTarget.CAREGIVER_READ_WRITE) {
        R.string.onedrive_picker_caregiver_subtitle
    } else {
        R.string.onedrive_picker_child_subtitle
    }

    AlertDialog(
        onDismissRequest = { onAction(SystemSettingsAction.DismissOneDrivePicker) },
        modifier = Modifier.testTag("onedrive_folder_picker_dialog"),
        title = {
            Text(text = stringResource(titleRes))
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(subtitleRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (!pickerState.errorMessage.isNullOrBlank()) {
                    Text(
                        text = pickerState.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                when {
                    !pickerState.isConfigured -> {
                        Text(
                            text = stringResource(R.string.onedrive_picker_not_configured),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    pickerState.needsSignIn -> {
                        Text(
                            text = stringResource(R.string.onedrive_picker_sign_in_prompt),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Button(
                            onClick = { onAction(SystemSettingsAction.StartOneDriveSignInClicked) },
                            enabled = !pickerState.isAuthenticating && !isSystemBusy,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            if (pickerState.isAuthenticating) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                                Spacer(Modifier.width(8.dp))
                            } else {
                                Icon(Icons.Default.Person, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(stringResource(R.string.onedrive_picker_sign_in_button))
                        }
                    }

                    pickerState.needsWriteUpgrade -> {
                        val accountLabel = pickerState.accountEmail
                            ?: pickerState.accountDisplayName
                        if (!accountLabel.isNullOrBlank()) {
                            Text(
                                text = stringResource(R.string.onedrive_picker_signed_in_as, accountLabel),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        Text(
                            text = stringResource(R.string.onedrive_picker_write_scope_prompt),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Button(
                            onClick = { onAction(SystemSettingsAction.StartOneDriveSignInClicked) },
                            enabled = !pickerState.isAuthenticating && !isSystemBusy,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Icon(Icons.Default.Person, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.onedrive_picker_upgrade_write_button))
                        }
                        TextButton(
                            onClick = { onAction(SystemSettingsAction.SignOutOneDriveClicked) },
                            enabled = !pickerState.isAuthenticating,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.onedrive_picker_sign_out_button))
                        }
                    }

                    else -> {
                        val accountLabel = pickerState.accountEmail
                            ?: pickerState.accountDisplayName
                            ?: "Microsoft"
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.onedrive_picker_signed_in_as, accountLabel),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { onAction(SystemSettingsAction.SignOutOneDriveClicked) },
                                enabled = !pickerState.isLoadingFolders && !pickerState.isCreatingFolder,
                            ) {
                                Text(stringResource(R.string.onedrive_picker_sign_out_button))
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(
                                selected = pickerState.activeTab == OneDriveBrowseTab.MY_FILES,
                                onClick = {
                                    onAction(
                                        SystemSettingsAction.SelectOneDrivePickerTab(
                                            OneDriveBrowseTab.MY_FILES,
                                        ),
                                    )
                                },
                                label = { Text(stringResource(R.string.onedrive_picker_tab_my_files)) },
                                enabled = !pickerState.isLoadingFolders && !pickerState.isCreatingFolder,
                            )
                            FilterChip(
                                selected = pickerState.activeTab == OneDriveBrowseTab.SHARED_LINK,
                                onClick = {
                                    onAction(
                                        SystemSettingsAction.SelectOneDrivePickerTab(
                                            OneDriveBrowseTab.SHARED_LINK,
                                        ),
                                    )
                                },
                                label = { Text(stringResource(R.string.onedrive_picker_tab_link)) },
                                enabled = !pickerState.isLoadingFolders && !pickerState.isCreatingFolder,
                            )
                        }

                        if (pickerState.activeTab == OneDriveBrowseTab.SHARED_LINK) {
                            if (pickerState.currentFolder == null) {
                                Text(
                                    text = stringResource(R.string.onedrive_picker_link_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            OutlinedTextField(
                                value = pickerState.shareLinkInput,
                                onValueChange = {
                                    clipboardIsEmpty = false
                                    onAction(SystemSettingsAction.UpdateOneDriveShareLink(it))
                                },
                                label = { Text(stringResource(R.string.onedrive_picker_share_link_label)) },
                                singleLine = true,
                                enabled = !pickerState.isLoadingFolders,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (clipboardIsEmpty) {
                                Text(
                                    text = stringResource(R.string.onedrive_picker_empty_clipboard),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                            TextButton(
                                onClick = {
                                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                                    val link = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }
                                        ?.getItemAt(0)?.text?.toString()?.trim().orEmpty()
                                    clipboardIsEmpty = link.isEmpty()
                                    if (link.isNotEmpty()) {
                                        onAction(SystemSettingsAction.UpdateOneDriveShareLink(link))
                                        onAction(SystemSettingsAction.ResolveOneDriveShareLinkClicked)
                                    }
                                },
                                enabled = !pickerState.isLoadingFolders && !isSystemBusy,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(R.string.onedrive_picker_paste_and_open))
                            }
                            OutlinedButton(
                                onClick = {
                                    onAction(SystemSettingsAction.ResolveOneDriveShareLinkClicked)
                                },
                                enabled = pickerState.shareLinkInput.trim().isNotEmpty() &&
                                    !pickerState.isLoadingFolders,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Icon(Icons.Default.FolderOpen, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.onedrive_picker_open_link_button))
                            }
                        }

                        if (pickerState.breadcrumbs.isNotEmpty() ||
                            pickerState.activeTab != OneDriveBrowseTab.SHARED_LINK
                        ) {
                            if (pickerState.breadcrumbs.isNotEmpty()) {
                                val pathText = pickerState.breadcrumbs.joinToString(" / ") { it.name }
                                Text(
                                    text = stringResource(R.string.onedrive_picker_current_path, pathText),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        onAction(SystemSettingsAction.NavigateUpOneDrivePicker)
                                    },
                                    enabled = pickerState.canNavigateUp && !pickerState.isLoadingFolders,
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.onedrive_picker_up_button))
                                }

                                OutlinedButton(
                                    onClick = {
                                        onAction(SystemSettingsAction.RefreshOneDrivePicker)
                                    },
                                    enabled = !pickerState.isLoadingFolders,
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Icon(
                                        Icons.Default.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.onedrive_picker_refresh_button))
                                }
                            }
                        }

                        if (pickerState.isLoadingFolders) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 8.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(22.dp),
                                    strokeWidth = 2.dp,
                                )
                            }
                        } else if (pickerState.folders.isEmpty() &&
                            (pickerState.activeTab != OneDriveBrowseTab.SHARED_LINK ||
                                pickerState.breadcrumbs.isNotEmpty())
                        ) {
                            Text(
                                text = stringResource(R.string.onedrive_picker_empty_folders),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                pickerState.folders.forEach { folder ->
                                    Card(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .clickable(role = Role.Button) {
                                                onAction(
                                                    SystemSettingsAction.OpenOneDriveSubfolder(folder),
                                                )
                                            },
                                        colors = CardDefaults.cardColors(
                                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(
                                                alpha = 0.5f,
                                            ),
                                        ),
                                        shape = RoundedCornerShape(10.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.FolderOpen,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                            )
                                            Text(
                                                text = folder.name,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (pickerState.activeTab == OneDriveBrowseTab.MY_FILES &&
                            pickerState.breadcrumbs.size == 1
                        ) {
                            Text(
                                text = stringResource(R.string.onedrive_picker_select_subfolder_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        if (pickerState.canCreateSubfolder) {
                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = 2.dp),
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant,
                            )
                            OutlinedTextField(
                                value = pickerState.newFolderNameInput,
                                onValueChange = {
                                    onAction(SystemSettingsAction.UpdateOneDriveNewFolderName(it))
                                },
                                label = { Text(stringResource(R.string.onedrive_picker_new_folder_label)) },
                                singleLine = true,
                                enabled = !pickerState.isCreatingFolder,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedButton(
                                onClick = {
                                    onAction(SystemSettingsAction.CreateOneDriveSubfolderClicked)
                                },
                                enabled = pickerState.newFolderNameInput.trim().isNotEmpty() &&
                                    !pickerState.isCreatingFolder,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                if (pickerState.isCreatingFolder) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                } else {
                                    Icon(
                                        Icons.Default.CreateNewFolder,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                }
                                Text(stringResource(R.string.onedrive_picker_create_folder_button))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (pickerState.canBrowse) {
                Button(
                    onClick = {
                        onAction(SystemSettingsAction.ConfirmCurrentOneDriveFolderClicked)
                    },
                    enabled = pickerState.canSelectCurrentFolder && !isSystemBusy,
                ) {
                    Text(stringResource(R.string.onedrive_picker_use_this_folder))
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = { onAction(SystemSettingsAction.DismissOneDrivePicker) },
            ) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
