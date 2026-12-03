package com.kon.myaacapp.ui.admin.system

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.kon.myaacapp.R
import com.kon.myaacapp.service.backup.onedrive.OneDriveDocumentsProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun SystemSettingsRoute(
    viewModelFactory: SystemSettingsViewModelFactory,
    onNavigateToProfiles: () -> Unit,
    onSystemDataChanged: () -> Unit,
    content: @Composable (
        state: SystemSettingsState,
        onAction: (SystemSettingsAction) -> Unit,
    ) -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current

    val systemSettingsViewModel:
            SystemSettingsViewModel =
        viewModel(
            key = "system-settings",
            factory = viewModelFactory,
        )

    val state by systemSettingsViewModel.state
        .collectAsStateWithLifecycle()
    var pendingBackupRestore by rememberSaveable { mutableStateOf<Uri?>(null) }
    var pendingExportProfileId by rememberSaveable { mutableStateOf<String?>(null) }

    val backupDestinationLauncher =
        rememberLauncherForActivityResult(
            contract =
                ActivityResultContracts.CreateDocument(
                    "application/zip"
                ),
        ) { uri ->
            if (uri != null) {
                systemSettingsViewModel.onAction(
                    SystemSettingsAction
                        .SaveBackupDestinationSelected(
                            uri = uri,
                        )
                )
            }
        }

    val backupImportLauncher =
        rememberLauncherForActivityResult(
            contract =
                ActivityResultContracts.OpenDocument(),
        ) { uri -> pendingBackupRestore = uri }

    val googleSignInLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult(),
        ) { result ->
            systemSettingsViewModel.onAction(
                SystemSettingsAction.GoogleSignInResultReceived(result.data),
            )
        }

    val nativeFolderShareLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { }

    val googleDriveBoardFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        // Play services can return its error status in a non-OK result.
        result.data?.let { systemSettingsViewModel.onAction(SystemSettingsAction.GoogleDriveBoardFolderResult(it)) }
    }

    fun finishNativeFolderSelection(treeUri: Uri?): Uri? {
        val selected = OneDriveDocumentsProvider.finishFolderSelection(context, treeUri)
        if (selected == null && OneDriveDocumentsProvider.isOneDrivePickerUri(context, treeUri)) {
            Toast.makeText(context, R.string.onedrive_native_picker_error, Toast.LENGTH_LONG).show()
        }
        return selected
    }

    val sharedFolderPickerLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocumentTree(),
        ) { treeUri ->
            val selected = finishNativeFolderSelection(treeUri)
            if (selected != null) {
                systemSettingsViewModel.onAction(
                    SystemSettingsAction.SharedFolderSelected(selected),
                )
            }
        }

    val therapistProfileImportLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { uri ->
            if (uri != null) {
                systemSettingsViewModel.onAction(
                    SystemSettingsAction.TherapistProfileFileSelected(uri),
                )
            }
        }

    val singleProfileExportLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("application/zip"),
        ) { uri ->
            val profileId = pendingExportProfileId
            pendingExportProfileId = null
            if (uri != null && profileId != null) {
                systemSettingsViewModel.onAction(
                    SystemSettingsAction.ExportSelectedProfileDestinationPicked(uri, profileId),
                )
            }
        }

    val childReadOnlyFolderPickerLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult(),
        ) { result ->
            val treeUri = finishNativeFolderSelection(result.data?.data)
            if (treeUri != null) {
                systemSettingsViewModel.onAction(
                    SystemSettingsAction.ChildSharedFolderSelected(treeUri),
                )
            }
        }

    val caregiverAccountSignInLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult(),
        ) { result ->
            systemSettingsViewModel.onAction(
                SystemSettingsAction.CaregiverAccountSignInResultReceived(result.data),
            )
        }

    val backupMimeTypes = arrayOf(
        "application/zip",
        "application/x-zip-compressed",
        "application/octet-stream",
    )

    val therapistProfileMimeTypes = arrayOf(
        "application/zip",
        "application/x-zip-compressed",
        "application/json",
        "text/plain",
        "application/octet-stream",
    )

    LaunchedEffect(
        systemSettingsViewModel,
        context,
        resources,
        onNavigateToProfiles,
        onSystemDataChanged,
    ) {
        systemSettingsViewModel.effects.collect { effect ->
            when (effect) {
                SystemSettingsEffect.OpenProfiles -> {
                    onNavigateToProfiles()
                }

                is SystemSettingsEffect
                .OpenBackupDestinationPicker -> {
                    backupDestinationLauncher.launch(
                        effect.suggestedFileName
                    )
                }

                SystemSettingsEffect
                    .OpenBackupImportPicker -> {
                    backupImportLauncher.launch(
                        backupMimeTypes
                    )
                }

                is SystemSettingsEffect.ShareBackup -> {
                    val shareIntent =
                        Intent(Intent.ACTION_SEND).apply {
                            type = "application/zip"

                            putExtra(
                                Intent.EXTRA_STREAM,
                                effect.uri,
                            )

                            addFlags(
                                Intent
                                    .FLAG_GRANT_READ_URI_PERMISSION
                            )
                        }

                    context.startActivity(
                        Intent.createChooser(
                            shareIntent,
                            resources.getString(effect.titleRes),
                        )
                    )
                }

                SystemSettingsEffect
                    .RecreateActivity -> {
                    onSystemDataChanged()

                    (context as? Activity)?.recreate()
                }

                is SystemSettingsEffect.ShowMessage -> {
                    Toast.makeText(
                        context,
                        effect.message,
                        Toast.LENGTH_LONG,
                    ).show()

                    systemSettingsViewModel.onAction(
                        SystemSettingsAction
                            .StatusMessageConsumed
                    )

                    onSystemDataChanged()
                }

                is SystemSettingsEffect.ShowStatusToast -> {
                    Toast.makeText(
                        context,
                        effect.message,
                        Toast.LENGTH_LONG,
                    ).show()
                }

                is SystemSettingsEffect.ShowError -> {
                    Toast.makeText(
                        context,
                        effect.message,
                        Toast.LENGTH_LONG,
                    ).show()

                    systemSettingsViewModel.onAction(
                        SystemSettingsAction
                            .ErrorConsumed
                    )
                }

                is SystemSettingsEffect.LaunchGoogleSignIn -> {
                    googleSignInLauncher.launch(effect.intent)
                }

                SystemSettingsEffect.LaunchSharedFolderPicker -> {
                    withContext(Dispatchers.IO) {
                        OneDriveDocumentsProvider.beginFolderSelection(context, writeRequired = true)
                    }
                    sharedFolderPickerLauncher.launch(null)
                }

                is SystemSettingsEffect.LaunchGoogleDriveBoardFolderPicker -> {
                    googleDriveBoardFolderLauncher.launch(IntentSenderRequest.Builder(effect.intent.intentSender).build())
                }

                is SystemSettingsEffect.OpenDriveFolderSharing -> {
                    val sender = withContext(Dispatchers.IO) {
                        runCatching {
                            val document = DocumentsContract.buildDocumentUriUsingTree(
                                effect.folder, DocumentsContract.getTreeDocumentId(effect.folder),
                            )
                            val options = Bundle().apply {
                                putStringArray(Intent.EXTRA_EMAIL, arrayOf(effect.recipient))
                            }
                            DocumentsContract.createWebLinkIntent(context.contentResolver, document, options)
                        }.getOrNull()
                    }
                    if (sender != null) {
                        nativeFolderShareLauncher.launch(IntentSenderRequest.Builder(sender).build())
                    } else {
                        val drive = context.packageManager.getLaunchIntentForPackage("com.google.android.apps.docs")
                        val clipboard = context.getSystemService(ClipboardManager::class.java)
                        val copied = drive != null && clipboard != null && runCatching {
                            val clip = ClipData.newPlainText(resources.getString(R.string.shared_folder_share_email), effect.recipient)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                clip.description.extras = PersistableBundle().apply {
                                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                                }
                            }
                            clipboard.setPrimaryClip(clip)
                        }.isSuccess
                        val opened = drive != null && runCatching { context.startActivity(drive) }.isSuccess
                        val folderName = effect.folderName ?: resources.getString(R.string.shared_folder_share_folder)
                        val message = when {
                            opened && copied -> resources.getString(R.string.shared_folder_share_manual, folderName)
                            opened -> resources.getString(R.string.shared_folder_share_manual_no_clip, folderName)
                            else -> resources.getString(R.string.shared_folder_share_drive_unavailable)
                        }
                        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                    }
                }

                SystemSettingsEffect.OpenTherapistProfileImportPicker -> {
                    therapistProfileImportLauncher.launch(therapistProfileMimeTypes)
                }

                is SystemSettingsEffect.OpenSingleProfileExportPicker -> {
                    pendingExportProfileId = effect.profileId
                    singleProfileExportLauncher.launch(effect.suggestedFileName)
                }

                is SystemSettingsEffect.LaunchChildReadOnlyFolderPicker -> {
                    withContext(Dispatchers.IO) {
                        OneDriveDocumentsProvider.beginFolderSelection(context, writeRequired = false)
                    }
                    childReadOnlyFolderPickerLauncher.launch(effect.intent)
                }

                is SystemSettingsEffect.LaunchCaregiverAccountSignIn -> {
                    caregiverAccountSignInLauncher.launch(effect.intent)
                }

                is SystemSettingsEffect.LaunchExternalBrowserUrl -> {
                    val browserIntent = Intent(Intent.ACTION_VIEW, effect.url.toUri()).apply {
                        addCategory(Intent.CATEGORY_BROWSABLE)
                    }
                    val opened = runCatching {
                        context.startActivity(browserIntent)
                    }.isSuccess
                    if (!opened) {
                        Toast.makeText(
                            context,
                            resources.getString(R.string.onedrive_browser_unavailable),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
        }
    }

    content(
        state,
        systemSettingsViewModel::onAction,
    )

    pendingBackupRestore?.let { uri ->
        val fileName by produceState(initialValue = uri.lastPathSegment.orEmpty(), uri, context) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.query(
                        uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null,
                    )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                }.getOrNull() ?: uri.lastPathSegment.orEmpty()
            }
        }
        AlertDialog(
            onDismissRequest = { pendingBackupRestore = null },
            title = { Text(stringResource(R.string.system_restore_all_confirm_title)) },
            text = { Text(stringResource(R.string.system_restore_all_confirm_message, fileName)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingBackupRestore = null
                        systemSettingsViewModel.onAction(SystemSettingsAction.ImportBackupFileSelected(uri))
                    },
                    enabled = state.canRunBackupOperation,
                ) {
                    Text(stringResource(R.string.system_restore_all_profiles))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingBackupRestore = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}
