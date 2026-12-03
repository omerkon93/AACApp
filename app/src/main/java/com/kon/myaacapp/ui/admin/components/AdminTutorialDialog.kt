package com.kon.myaacapp.ui.admin.components

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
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
    @DrawableRes val images: List<Int>,
    @StringRes val steps: List<Int>,
    @StringRes val title: Int? = null,
) {
    FolderSetup(
        images = listOf(
            R.drawable.drive_folder_setup_1,
            R.drawable.drive_folder_setup_2,
            R.drawable.drive_folder_setup_3,
            R.drawable.drive_folder_setup_4,
            R.drawable.drive_folder_setup_5,
            R.drawable.drive_folder_setup_6,
            R.drawable.drive_folder_setup_7,
            R.drawable.drive_folder_setup_8,
            R.drawable.drive_folder_setup_9,
        ),
        steps = FolderSetupSteps,
        title = R.string.profile_folder_guide_title,
    ),
    Sharing(
        images = listOf(
            R.drawable.drive_backup_tutorial_1,
            R.drawable.drive_backup_tutorial_2,
            R.drawable.drive_backup_tutorial_3,
            R.drawable.drive_backup_tutorial_4,
            R.drawable.drive_backup_tutorial_5,
        ),
        steps = DriveTutorialSteps,
    ),
    HebrewSharing(
        images = listOf(
            R.drawable.drive_sharing_hebrew_1,
            R.drawable.drive_sharing_hebrew_2,
            R.drawable.drive_sharing_hebrew_3,
            R.drawable.drive_sharing_hebrew_4,
            R.drawable.drive_sharing_hebrew_5,
            R.drawable.drive_sharing_hebrew_6,
            R.drawable.drive_sharing_hebrew_7,
            R.drawable.drive_sharing_hebrew_8,
            R.drawable.drive_sharing_hebrew_9,
            R.drawable.drive_sharing_hebrew_10,
        ),
        steps = HebrewSharingSteps,
        title = R.string.shared_folder_watch_tutorial,
    ),
    SharedFolderConnection(
        images = listOf(
            R.drawable.drive_folder_connection_1,
            R.drawable.drive_folder_connection_2,
            R.drawable.drive_folder_connection_3,
            R.drawable.drive_folder_connection_4,
            R.drawable.drive_folder_connection_5,
            R.drawable.drive_folder_connection_6,
        ),
        steps = SharedFolderConnectionSteps,
        title = R.string.profile_connection_guide_title,
    ),
    SaveAndLoad(
        images = listOf(
            R.drawable.drive_profile_transfer_1,
            R.drawable.drive_profile_transfer_2,
            R.drawable.drive_profile_transfer_3,
            R.drawable.drive_profile_transfer_4,
        ),
        steps = listOf(
            R.string.profile_transfer_guide_save,
            R.string.profile_transfer_guide_check_save,
            R.string.profile_transfer_guide_load,
            R.string.profile_transfer_guide_confirm,
        ),
        title = R.string.profile_transfer_guide_title,
    ),
    AddHomeTile(
        images = listOf(
            R.drawable.home_add_tile_1,
            R.drawable.home_add_tile_2,
            R.drawable.home_add_tile_3,
            R.drawable.home_add_tile_4,
        ),
        steps = listOf(
            R.string.home_add_tile_guide_pick_slot,
            R.string.home_add_tile_guide_existing,
            R.string.home_add_tile_guide_new,
            R.string.home_add_tile_guide_save,
        ),
        title = R.string.home_add_tile_guide_title,
    ),
    EditHomeTile(
        images = listOf(
            R.drawable.home_edit_tile_1,
            R.drawable.home_edit_tile_2,
            R.drawable.home_edit_tile_3,
        ),
        steps = listOf(
            R.string.home_edit_tile_guide_pencil,
            R.string.home_edit_tile_guide_action,
            R.string.home_edit_tile_guide_save,
        ),
        title = R.string.home_edit_tile_guide_title,
    ),
    HomeTileTypes(
        images = listOf(
            R.drawable.home_tile_types_1,
            R.drawable.home_tile_types_2,
            R.drawable.home_tile_types_3,
            R.drawable.home_tile_types_4,
            R.drawable.home_tile_types_5,
            R.drawable.home_tile_types_6,
        ),
        steps = listOf(
            R.string.home_tile_types_guide_menu,
            R.string.home_tile_types_guide_basic,
            R.string.home_tile_types_guide_folder,
            R.string.home_tile_types_guide_connector,
            R.string.home_tile_types_guide_quick,
            R.string.home_tile_types_guide_destination,
        ),
        title = R.string.home_tile_types_guide_title,
    ),
    ArrangeHomeTiles(
        images = listOf(
            R.drawable.home_arrange_tiles_1,
            R.drawable.home_arrange_tiles_2,
            R.drawable.home_arrange_tiles_3,
        ),
        steps = listOf(
            R.string.home_arrange_guide_hold,
            R.string.home_arrange_guide_drag,
            R.string.home_arrange_guide_release,
        ),
        title = R.string.home_arrange_guide_title,
    ),
    FindTiles(
        images = listOf(
            R.drawable.tile_find_1,
            R.drawable.tile_find_2,
            R.drawable.tile_find_3,
            R.drawable.tile_find_4,
        ),
        steps = listOf(
            R.string.tile_find_guide_search,
            R.string.tile_find_guide_open_filters,
            R.string.tile_find_guide_apply_filters,
            R.string.tile_find_guide_disable_filters,
        ),
        title = R.string.tile_find_guide_title,
    ),
    SystemPreferences(
        images = listOf(
            R.drawable.system_preferences_1,
            R.drawable.system_preferences_2,
            R.drawable.system_preferences_3,
        ),
        steps = listOf(
            R.string.system_preferences_guide_speech,
            R.string.system_preferences_guide_gender,
            R.string.system_preferences_guide_language,
        ),
        title = R.string.system_preferences_guide_title,
    ),
    SystemProfileFile(
        images = listOf(
            R.drawable.system_profile_file_1,
            R.drawable.system_profile_file_2,
            R.drawable.system_profile_file_3,
            R.drawable.system_profile_file_4,
        ),
        steps = listOf(
            R.string.system_profile_file_guide_save,
            R.string.system_profile_file_guide_destination,
            R.string.system_profile_file_guide_load,
            R.string.system_profile_file_guide_select,
        ),
        title = R.string.system_profile_file_guide_title,
    ),
    ManageProfiles(
        images = listOf(
            R.drawable.system_manage_profiles_1,
            R.drawable.system_manage_profiles_2,
            R.drawable.system_manage_profiles_3,
            R.drawable.system_manage_profiles_4,
            R.drawable.system_manage_profiles_5,
            R.drawable.system_manage_profiles_6,
            R.drawable.system_manage_profiles_7,
        ),
        steps = listOf(
            R.string.profile_management_guide_open,
            R.string.profile_management_guide_new,
            R.string.profile_management_guide_layout,
            R.string.profile_management_guide_language,
            R.string.profile_management_guide_switch,
            R.string.profile_management_guide_delete,
            R.string.profile_management_guide_confirm_delete,
        ),
        title = R.string.profile_management_guide_title,
    ),
    SharedFolderTroubleshooting(
        images = listOf(
            R.drawable.drive_folder_setup_4,
            R.drawable.drive_folder_connection_3,
            R.drawable.drive_sharing_hebrew_10,
            R.drawable.drive_folder_connection_4,
            R.drawable.drive_folder_connection_5,
            R.drawable.drive_folder_connection_6,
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
    ),
}

@Composable
internal fun AdminTutorialDialog(
    tutorial: AdminTutorial,
    onDismiss: () -> Unit,
    onTroubleshoot: (() -> Unit)? = null,
) {
    val steps = tutorial.steps
    val title = tutorial.title
    val images = tutorial.images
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
                        Text(
                            stringResource(
                                if (lastPage) R.string.shared_folder_tutorial_done else R.string.shared_folder_tutorial_next,
                            ),
                        )
                    }
                }
            }
        }
    }
}
