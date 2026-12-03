package com.kon.myaacapp.ui.communication

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay

private const val BOARD_UPDATE_CHECK_INTERVAL_MS = 60_000L

@Composable
fun CommunicationRoute(
    viewModelFactory: CommunicationViewModelFactory,
    onNavigateBackFromRoot: () -> Unit,
    onNavigateToAdmin: () -> Unit,
    content: @Composable (
        state: CommunicationState,
        onAction: (CommunicationAction) -> Unit,
    ) -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val requestCaregiverSettings by rememberUpdatedState(onNavigateToAdmin)

    val communicationViewModel:
            CommunicationViewModel =
        viewModel(
            key = "communication",
            factory = viewModelFactory,
        )

    val state by communicationViewModel.state
        .collectAsStateWithLifecycle()

    LaunchedEffect(communicationViewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                communicationViewModel.checkForBoardUpdate()
                delay(BOARD_UPDATE_CHECK_INTERVAL_MS)
            }
        }
    }

    LaunchedEffect(
        communicationViewModel,
        onNavigateBackFromRoot,
    ) {
        communicationViewModel.effects.collect { effect ->
            when (effect) {
                CommunicationEffect
                    .NavigateBackFromRoot -> {
                    onNavigateBackFromRoot()
                }

                CommunicationEffect
                    .OpenAdminSettings -> {
                    requestCaregiverSettings()
                }

                is CommunicationEffect.ShowError -> {
                    Toast.makeText(
                        context,
                        effect.message,
                        Toast.LENGTH_LONG,
                    ).show()

                    communicationViewModel.onAction(
                        CommunicationAction.ErrorConsumed
                    )
                }
            }
        }
    }

    content(
        state,
        communicationViewModel::onAction,
    )
}
