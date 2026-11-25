package com.kon.myaacapp.ui.admin.components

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

internal enum class AdminTutorial(
    val imageNames: List<String>,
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
    SaveAndLoad(
        "drive_profile_transfer",
        listOf(
            R.string.profile_transfer_guide_save,
            R.string.profile_transfer_guide_check_save,
            R.string.profile_transfer_guide_load,
            R.string.profile_transfer_guide_confirm,
        ),
        R.string.profile_transfer_guide_title,
    ),
    AddHomeTile(
        "home_add_tile",
        listOf(
            R.string.home_add_tile_guide_pick_slot,
            R.string.home_add_tile_guide_existing,
            R.string.home_add_tile_guide_new,
            R.string.home_add_tile_guide_save,
        ),
        R.string.home_add_tile_guide_title,
    ),
    EditHomeTile(
        "home_edit_tile",
        listOf(
            R.string.home_edit_tile_guide_pencil,
            R.string.home_edit_tile_guide_action,
            R.string.home_edit_tile_guide_save,
        ),
        R.string.home_edit_tile_guide_title,
    ),
    HomeTileTypes(
        "home_tile_types",
        listOf(
            R.string.home_tile_types_guide_menu,
            R.string.home_tile_types_guide_basic,
            R.string.home_tile_types_guide_folder,
            R.string.home_tile_types_guide_connector,
            R.string.home_tile_types_guide_quick,
            R.string.home_tile_types_guide_destination,
        ),
        R.string.home_tile_types_guide_title,
    ),
    ArrangeHomeTiles(
        "home_arrange_tiles",
        listOf(
            R.string.home_arrange_guide_hold,
            R.string.home_arrange_guide_drag,
            R.string.home_arrange_guide_release,
        ),
        R.string.home_arrange_guide_title,
    ),
    FindTiles(
        "tile_find",
        listOf(
            R.string.tile_find_guide_search,
            R.string.tile_find_guide_open_filters,
            R.string.tile_find_guide_apply_filters,
            R.string.tile_find_guide_disable_filters,
        ),
        R.string.tile_find_guide_title,
    ),
    SystemPreferences(
        "system_preferences",
        listOf(
            R.string.system_preferences_guide_speech,
            R.string.system_preferences_guide_gender,
            R.string.system_preferences_guide_language,
        ),
        R.string.system_preferences_guide_title,
    ),
    SystemProfileFile(
        "system_profile_file",
        listOf(
            R.string.system_profile_file_guide_save,
            R.string.system_profile_file_guide_destination,
            R.string.system_profile_file_guide_load,
            R.string.system_profile_file_guide_select,
        ),
        R.string.system_profile_file_guide_title,
    ),
    ManageProfiles(
        "system_manage_profiles",
        listOf(
            R.string.profile_management_guide_open,
            R.string.profile_management_guide_new,
            R.string.profile_management_guide_layout,
            R.string.profile_management_guide_language,
            R.string.profile_management_guide_switch,
            R.string.profile_management_guide_delete,
            R.string.profile_management_guide_confirm_delete,
        ),
        R.string.profile_management_guide_title,
    ),
    SharedFolderTroubleshooting(
        imageNames = listOf(
            "drive_folder_setup_4",
            "drive_folder_connection_3",
            "drive_sharing_hebrew_10",
            "drive_folder_connection_4",
            "drive_folder_connection_5",
            "drive_folder_connection_6",
        ),
        steps = listOf(
            R.string.profile_troubleshooting_guide_account,
            R.string.profile_troubleshooting_guide_shared_with_me,
            R.string.profile_troubleshooting_guide_permissions,
            R.string.profile_troubleshooting_guide_open_folder,
            R.string.profile_connection_guide_use_folder,
            R.string.profile_connection_guide_allow,
        ),
        title = R.string.profile_troubleshooting_guide_title,
    );

    constructor(imagePrefix: String, steps: List<Int>, title: Int? = null) : this(
        steps.indices.map { index -> "${imagePrefix}_${index + 1}" },
        steps,
        title,
    )
}

@SuppressLint("DiscouragedApi") // Slideshow assets are looked up by their numbered resource names.
@Composable
internal fun AdminTutorialDialog(
    tutorial: AdminTutorial,
    onDismiss: () -> Unit,
    onTroubleshoot: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val steps = tutorial.steps
    val title = tutorial.title
    val images = remember(context, tutorial) {
        tutorial.imageNames.map { imageName ->
            context.resources.getIdentifier(
                imageName,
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

                if (lastPage && onTroubleshoot != null) {
                    TextButton(
                        onClick = onTroubleshoot,
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    ) {
                        Text(stringResource(R.string.profile_troubleshooting_guide_title))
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
