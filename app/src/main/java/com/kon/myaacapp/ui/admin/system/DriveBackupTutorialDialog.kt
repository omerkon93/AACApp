package com.kon.myaacapp.ui.admin.system

import android.annotation.SuppressLint
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kon.myaacapp.R
import kotlinx.coroutines.launch

private val DriveTutorialSteps = listOf(
    R.string.shared_folder_tutorial_menu,
    R.string.shared_folder_tutorial_share,
    R.string.shared_folder_tutorial_email,
    R.string.shared_folder_tutorial_editor,
    R.string.shared_folder_tutorial_send,
)

private val FolderSetupSteps = listOf(
    R.string.profile_folder_guide_open_settings,
    R.string.profile_folder_guide_open_picker,
    R.string.profile_folder_guide_open_locations,
    R.string.profile_folder_guide_select_drive,
    R.string.profile_folder_guide_create_folder,
    R.string.profile_folder_guide_name_folder,
    R.string.profile_folder_guide_use_folder,
    R.string.profile_folder_guide_allow,
    R.string.profile_folder_guide_connected,
)

private val HebrewSharingSteps = listOf(
    R.string.profile_sharing_guide_open,
    R.string.profile_sharing_guide_enter_email,
    R.string.profile_sharing_guide_find_folder,
    R.string.profile_sharing_guide_open_menu,
    R.string.profile_sharing_guide_choose_share,
    R.string.profile_sharing_guide_set_editor,
    R.string.profile_sharing_guide_send,
    R.string.profile_sharing_guide_access_updated,
    R.string.profile_sharing_guide_manage_access,
    R.string.profile_sharing_guide_verify_access,
)

private val SharedFolderConnectionSteps = listOf(
    R.string.profile_connection_guide_open_settings,
    R.string.profile_connection_guide_open_picker,
    R.string.profile_connection_guide_shared_with_me,
    R.string.profile_connection_guide_open_folder,
    R.string.profile_connection_guide_use_folder,
    R.string.profile_connection_guide_allow,
)

internal enum class DriveTutorial(
    val imagePrefix: String,
    val steps: List<Int>,
    val title: Int? = null,
) {
    FolderSetup("drive_folder_setup", FolderSetupSteps, R.string.profile_folder_guide_title),
    Sharing("drive_backup_tutorial", DriveTutorialSteps),
    HebrewSharing("drive_sharing_hebrew", HebrewSharingSteps, R.string.shared_folder_watch_tutorial),
    SharedFolderConnection(
        "drive_folder_connection",
        SharedFolderConnectionSteps,
        R.string.profile_connection_guide_title,
    ),
}

@SuppressLint("DiscouragedApi") // The images are packaged only in the debug build.
@Composable
internal fun DriveBackupTutorialDialog(tutorial: DriveTutorial, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val steps = tutorial.steps
    val title = tutorial.title
    val images = remember(context, tutorial) {
        steps.indices.map { index ->
            context.resources.getIdentifier(
                "${tutorial.imagePrefix}_${index + 1}",
                "drawable",
                context.packageName,
            )
        }
    }
    val pager = rememberPagerState { steps.size }
    val scope = rememberCoroutineScope()
    val page = pager.settledPage
    val lastPage = page == steps.lastIndex

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
                if (title != null) {
                    Text(
                        text = stringResource(title),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.titleLarge,
                    )
                }
                HorizontalPager(
                    state = pager,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) { index ->
                    val image = images[index]
                    if (image == 0) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(stringResource(R.string.shared_folder_tutorial_failed))
                        }
                    } else {
                        val step = stringResource(
                            R.string.shared_folder_tutorial_page,
                            index + 1,
                            steps.size,
                            stringResource(steps[index]),
                        )
                        if (title != null) {
                            Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                                Text(
                                    text = step,
                                    modifier = Modifier.padding(bottom = 8.dp),
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                                Image(
                                    painter = painterResource(image),
                                    contentDescription = null,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxWidth().weight(1f),
                                )
                            }
                        } else {
                            Image(
                                painter = painterResource(image),
                                contentDescription = step,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = { scope.launch { pager.animateScrollToPage(page - 1) } },
                        enabled = page > 0 && !pager.isScrollInProgress,
                    ) {
                        Text(stringResource(R.string.back))
                    }
                    Spacer(Modifier.weight(1f))
                    if (!lastPage) {
                        TextButton(onClick = onDismiss) {
                            Text(stringResource(R.string.close))
                        }
                    }
                    Button(
                        onClick = {
                            if (lastPage) onDismiss()
                            else scope.launch { pager.animateScrollToPage(page + 1) }
                        },
                        enabled = !pager.isScrollInProgress,
                    ) {
                        Text(stringResource(
                            if (lastPage) R.string.shared_folder_tutorial_done else R.string.shared_folder_tutorial_next,
                        ))
                    }
                }
            }
        }
    }
}
