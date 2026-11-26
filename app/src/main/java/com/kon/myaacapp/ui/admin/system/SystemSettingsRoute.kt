package com.kon.myaacapp.ui.admin.system

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.kon.myaacapp.R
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

    val systemSettingsViewModel:
            SystemSettingsViewModel =
        viewModel(
            key = "system-settings",
            factory = viewModelFactory,
        )

    val state by systemSettingsViewModel.state
        .collectAsStateWithLifecycle()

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
        ) { uri ->
            if (uri != null) {
                systemSettingsViewModel.onAction(
                    SystemSettingsAction
                        .ImportBackupFileSelected(
                            uri = uri,
                        )
                )
            }
        }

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
    val sharedFolderPickerLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocumentTree(),
        ) { treeUri ->
            if (treeUri != null) {
                systemSettingsViewModel.onAction(
                    SystemSettingsAction.SharedFolderSelected(treeUri),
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
            if (uri != null) {
                systemSettingsViewModel.onAction(
                    SystemSettingsAction.ExportSelectedProfileDestinationPicked(uri),
                )
            }
        }

    val childReadOnlyFolderPickerLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult(),
        ) { result ->
            val treeUri = result.data?.data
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

    val shareBackupTitle =
        stringResource(R.string.share_backup)

    LaunchedEffect(
        systemSettingsViewModel,
        context,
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
                            shareBackupTitle,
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
                    sharedFolderPickerLauncher.launch(null)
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
                            val clip = ClipData.newPlainText(context.getString(R.string.shared_folder_share_email), effect.recipient)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                clip.description.extras = PersistableBundle().apply {
                                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                                }
                            }
                            clipboard.setPrimaryClip(clip)
                        }.isSuccess
                        val opened = drive != null && runCatching { context.startActivity(drive) }.isSuccess
                        val folderName = effect.folderName ?: context.getString(R.string.shared_folder_share_folder)
                        val message = when {
                            opened && copied -> context.getString(R.string.shared_folder_share_manual, folderName)
                            opened -> context.getString(R.string.shared_folder_share_manual_no_clip, folderName)
                            else -> context.getString(R.string.shared_folder_share_drive_unavailable)
                        }
                        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                    }
                }

                SystemSettingsEffect.OpenTherapistProfileImportPicker -> {
                    therapistProfileImportLauncher.launch(therapistProfileMimeTypes)
                }

                is SystemSettingsEffect.OpenSingleProfileExportPicker -> {
                    singleProfileExportLauncher.launch(effect.suggestedFileName)
                }

                is SystemSettingsEffect.LaunchChildReadOnlyFolderPicker -> {
                    childReadOnlyFolderPickerLauncher.launch(effect.intent)
                }

                is SystemSettingsEffect.LaunchCaregiverAccountSignIn -> {
                    caregiverAccountSignInLauncher.launch(effect.intent)
                }
            }
        }
    }

    content(
        state,
        systemSettingsViewModel::onAction,
    )
}
