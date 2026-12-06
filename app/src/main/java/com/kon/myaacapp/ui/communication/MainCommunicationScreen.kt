package com.kon.myaacapp.ui.communication

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.toColorInt
import coil.compose.rememberAsyncImagePainter
import com.kon.myaacapp.R
import com.kon.myaacapp.data.repository.DEFAULT_KEEP_PORTRAIT_LAYOUT_IN_LANDSCAPE
import com.kon.myaacapp.domain.model.CombinedTile
import com.kon.myaacapp.domain.model.TileType
import com.kon.myaacapp.domain.service.Gender
import com.kon.myaacapp.service.image.ImageStorageService
import com.kon.myaacapp.ui.theme.FitzgeraldTileContent
import com.kon.myaacapp.ui.theme.resolveFitzgeraldColor

@Composable
fun MainCommunicationScreen(
    state: CommunicationState,
    onAction: (CommunicationAction) -> Unit,
) {
    BackHandler(
        enabled = state.currentParentId != null,
    ) {
        onAction(
            CommunicationAction.BackClicked
        )
    }

    if (!state.layoutSettingsLoaded) {
        Box(
            modifier = Modifier.fillMaxSize(),
        )

        return
    }

    val interfaceLayoutDir = LocalLayoutDirection.current
    val boardLayoutDir = if (state.languageCode == "he") {
        LayoutDirection.Rtl
    } else {
        LayoutDirection.Ltr
    }

    MainCommunicationScreenContent(
        tiles = state.tiles,
        sentence = state.sentence,
        currentParentId =
            state.currentParentId,
        userGender = state.userGender,

        onSpeak = {
            onAction(
                CommunicationAction
                    .SpeakSentenceClicked
            )
        },

        onClear = {
            onAction(
                CommunicationAction
                    .ClearSentenceClicked
            )
        },

        onBackspace = {
            onAction(
                CommunicationAction
                    .BackspaceSentenceClicked
            )
        },

        onTileClick = { tile ->
            onAction(
                CommunicationAction.TileClicked(
                    tile = tile,
                )
            )
        },

        onBackClick = {
            onAction(
                CommunicationAction.BackClicked
            )
        },

        onNavigateToAdmin = {
            onAction(
                CommunicationAction
                    .AdminSettingsClicked
            )
        },

        onHomeClick = {
            onAction(
                CommunicationAction.HomeClicked
            )
        },

        gridColumns = state.gridColumns,
        gridRows = state.gridRows,
        keepPortraitLayoutInLandscape = state.keepPortraitLayoutInLandscape,

        gridTileScale =
            state.gridTileScale,

        gridTileContainerScale =
            state.gridTileContainerScale,

        barTileImageScale =
            state.barTileImageScale,

        barTileTitleScale =
            state.barTileTitleScale,

        actionButtonScale =
            state.actionButtonScale,

        showSentenceBar =
            state.showSentenceBar,

        showBackButton =
            state.showBackButton,

        showBackspaceButton =
            state.showBackspaceButton,

        showSpeakButton =
            state.showSpeakButton,

        homeInActionBar =
            state.homeInActionBar,

        boardLayoutDirection = boardLayoutDir,
        interfaceLayoutDirection = interfaceLayoutDir,
        isBoardUpdateAvailable = state.isBoardUpdateAvailable,
        isBoardUpdateDownloading = state.isBoardUpdateDownloading,
        boardUpdateStatusMessage = state.boardUpdateStatusMessage,
        boardUpdateErrorMessage = state.boardUpdateErrorMessage,
        onRefreshBoardUpdates = if (state.canRefreshBoardUpdates) {
            { onAction(CommunicationAction.RefreshBoardUpdatesClicked) }
        } else {
            null
        },
        onGetLatestBoardClick = {
            onAction(CommunicationAction.GetLatestBoardClicked)
        },
    )
}

@Composable
fun MainCommunicationScreenContent(
    tiles: List<CombinedTile>,
    sentence: List<CombinedTile>,
    currentParentId: String?,
    userGender: Gender,
    onSpeak: () -> Unit,
    onClear: () -> Unit,
    onBackspace: () -> Unit,
    onTileClick: (CombinedTile) -> Unit,
    onBackClick: () -> Unit,
    onNavigateToAdmin: () -> Unit,
    onHomeClick: () -> Unit,
    gridColumns: Int,
    gridRows: Int,
    gridTileScale: Float,
    gridTileContainerScale: Float,
    barTileImageScale: Float,
    barTileTitleScale: Float,
    actionButtonScale: Float,
    showSentenceBar: Boolean,
    showBackButton: Boolean,
    showBackspaceButton: Boolean,
    showSpeakButton: Boolean,
    homeInActionBar: Boolean,
    boardLayoutDirection: LayoutDirection = LocalLayoutDirection.current,
    interfaceLayoutDirection: LayoutDirection = LocalLayoutDirection.current,
    isBoardUpdateAvailable: Boolean = false,
    isBoardUpdateDownloading: Boolean = false,
    boardUpdateStatusMessage: String? = null,
    boardUpdateErrorMessage: String? = null,
    onGetLatestBoardClick: () -> Unit = {},
    onRefreshBoardUpdates: (() -> Unit)? = null,
    keepPortraitLayoutInLandscape: Boolean = DEFAULT_KEEP_PORTRAIT_LAYOUT_IN_LANDSCAPE,
) {
    val roomyWindow = hasRoomForLargerBoardControls()
    val windowControlScale = if (roomyWindow) LARGE_BOARD_CONTROL_SCALE else 1f
    val controlScale = actionButtonScale * windowControlScale

    CompositionLocalProvider(
        LocalLayoutDirection provides boardLayoutDirection,
    ) {
        Column(
            modifier = Modifier.fillMaxSize()
        ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(8.dp)
        ) {
            if (showSentenceBar) {
                SentenceBar(
                    sentence = sentence,
                    userGender = userGender,
                    onSettingsClick = onNavigateToAdmin,
                    onRefreshBoardUpdates = onRefreshBoardUpdates,
                    imageScale = barTileImageScale * if (roomyWindow) 1.15f else 1f,
                    titleScale = barTileTitleScale * if (roomyWindow) 1.5f else 1f,
                    settingsScale = windowControlScale,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                )
            }

            ActionBar(
                onSpeak = onSpeak,
                onClear = onClear,
                onBackspace = onBackspace,
                onBack = onBackClick,
                onSettingsClick = onNavigateToAdmin,
                onRefreshBoardUpdates = onRefreshBoardUpdates,
                onHomeClick = onHomeClick,
                showSettingsFallback = !showSentenceBar,
                canGoBack = currentParentId != null,
                scale = controlScale,
                showClearButton = showSentenceBar,
                showBackButton = showBackButton,
                showBackspaceButton = showSentenceBar && showBackspaceButton,
                showSpeakButton = showSentenceBar && showSpeakButton,
                homeInActionBar = homeInActionBar,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
            )

            if (isBoardUpdateAvailable || isBoardUpdateDownloading || !boardUpdateErrorMessage.isNullOrBlank()) {
                CompositionLocalProvider(
                    LocalLayoutDirection provides interfaceLayoutDirection,
                ) {
                    ChildBoardSyncBar(
                        isUpdateAvailable = isBoardUpdateAvailable,
                        isDownloading = isBoardUpdateDownloading,
                        statusMessage = boardUpdateStatusMessage,
                        errorMessage = boardUpdateErrorMessage,
                        onGetLatestBoardClick = onGetLatestBoardClick,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                    )
                }
            }

            val orientation = LocalConfiguration.current.orientation

            val tileMap: Map<Int, CombinedTile> = remember(tiles) {
                tiles.associateBy { tile ->
                    tile.layoutState.cellIndex
                }
            }
            val gridLayout = remember(gridColumns, gridRows, orientation, keepPortraitLayoutInLandscape, tileMap) {
                boardGridLayout(
                    portraitColumns = gridColumns,
                    rows = gridRows,
                    landscape = orientation == Configuration.ORIENTATION_LANDSCAPE,
                    keepPortraitLayout = keepPortraitLayoutInLandscape,
                    highestCellIndex = tileMap.keys.maxOrNull() ?: -1,
                )
            }
            val columns = gridLayout.columns

            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxSize()
            ) {
                val spacing = 8.dp

                val totalVerticalSpacing =
                    spacing * (gridRows - 1).coerceAtLeast(0)

                val cellHeight = maxOf(
                    0.dp,
                    (maxHeight - totalVerticalSpacing) / gridRows
                )
                val cellWidth = (maxWidth - spacing * (columns - 1)) / columns
                val tileScale = if (roomyWindow) {
                    boardTileContentScale(
                        width = cellWidth * gridTileContainerScale,
                        height = cellHeight * gridTileContainerScale,
                    )
                } else {
                    1f
                }

                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(0.dp),
                    horizontalArrangement = Arrangement.spacedBy(spacing),
                    verticalArrangement = Arrangement.spacedBy(spacing),
                    userScrollEnabled = false
                ) {
                    items(
                        count = gridLayout.cellIndices.size,
                        key = { index ->
                            gridLayout.cellIndices[index]?.let(tileMap::get)?.definition?.id
                                ?: "empty_cell_$index"
                        }
                    ) { index ->
                        val tile = gridLayout.cellIndices[index]?.let(tileMap::get)

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(cellHeight),
                            contentAlignment = Alignment.Center
                        ) {
                            if (tile != null) {
                                AACTileItem(
                                    tile = tile,
                                    userGender = userGender,
                                    scale = gridTileScale * tileScale,
                                    labelLines = if (tileScale >= 1.25f) 2 else 1,
                                    fitEmoji = roomyWindow,
                                    modifier = Modifier.fillMaxSize(
                                        fraction = gridTileContainerScale
                                    ),
                                    onClick = {
                                        onTileClick(tile)
                                    }
                                )
                            } else {
                                Spacer(
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                    }
                }
            }
        }

        if (!homeInActionBar) {
            BottomHomeBar(
                onHomeClick = onHomeClick,
                scale = controlScale
            )
        }
    }
    }
}

@Composable
private fun ChildBoardSyncBar(
    isUpdateAvailable: Boolean,
    isDownloading: Boolean,
    statusMessage: String?,
    errorMessage: String?,
    onGetLatestBoardClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isUpdateAvailable) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
            ) {
                val feedbackText = when {
                    !errorMessage.isNullOrBlank() -> errorMessage
                    !statusMessage.isNullOrBlank() -> statusMessage
                    isUpdateAvailable -> stringResource(R.string.child_board_update_available)
                    else -> null
                }
                if (feedbackText != null) {
                    Text(
                        text = feedbackText,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = if (isUpdateAvailable) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (!errorMessage.isNullOrBlank()) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (isDownloading) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .size(18.dp)
                        .padding(end = 4.dp),
                    strokeWidth = 2.dp,
                )
            }

            if (isUpdateAvailable && !isDownloading) {
                OutlinedButton(
                    onClick = onGetLatestBoardClick,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.CloudDownload,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.child_board_get_latest_button),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
fun BottomHomeBar(
    onHomeClick: () -> Unit,
    scale: Float,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(
                color = Color(0xFF2D2F33),
                shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
            )
            .padding(vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Button(
            onClick = onHomeClick,
            colors = ButtonDefaults.buttonColors(containerColor = Color.White),
            shape = RoundedCornerShape(12.dp),
            contentPadding = PaddingValues(0.dp),
            modifier = Modifier
                .width((80 * scale).dp)
                .height((48 * scale).dp)
        ) {
            Icon(
                imageVector = Icons.Default.Home,
                contentDescription = "Home",
                tint = Color.Black,
                modifier = Modifier.size((32 * scale).dp)
            )
        }
    }
}

@Composable
fun SentenceBar(
    sentence: List<CombinedTile>,
    userGender: Gender,
    onSettingsClick: () -> Unit,
    onRefreshBoardUpdates: (() -> Unit)?,
    imageScale: Float,
    titleScale: Float,
    modifier: Modifier = Modifier,
    settingsScale: Float = 1f,
) {
    val rowModifier = Modifier
        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp))
        .padding(8.dp)

    val settingsButtonModifier = Modifier
        .size((48 * settingsScale).dp)
        .clip(CircleShape)
        .background(MaterialTheme.colorScheme.surface)

    val tileModifier = remember(imageScale) { Modifier.size((86 * imageScale).dp) }

    Row(
        modifier = modifier.then(rowModifier),
        verticalAlignment = Alignment.CenterVertically
    ) {
        LazyRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            itemsIndexed(
                items = sentence,
                key = { index, tile -> "${tile.definition.id}_$index" }
            ) { _, tile ->
                val displayLabel = if (userGender == Gender.FEMALE) {
                    tile.definition.labelFeminine ?: tile.definition.label
                } else {
                    tile.definition.label
                }

                val backgroundColor =
                    remember(tile.definition.backgroundColorHex, tile.definition.partOfSpeech) {
                        if (tile.definition.backgroundColorHex != null) {
                            try {
                                Color(tile.definition.backgroundColorHex.toColorInt())
                            } catch (_: Exception) {
                                resolveFitzgeraldColor(tile.definition.partOfSpeech)
                            }
                        } else {
                            resolveFitzgeraldColor(tile.definition.partOfSpeech)
                        }
                    }

                val context = LocalContext.current
                val imageModel = remember(tile.definition.imageUri, context) {
                    ImageStorageService.resolveImageModel(context, tile.definition.imageUri)
                }

                val emojiText = tile.definition.emoji

                Card(
                    modifier = tileModifier,
                    shape = RoundedCornerShape(8.dp),
                    colors = CardDefaults.cardColors(containerColor = backgroundColor),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            contentAlignment = Alignment.Center
                        ) {
                            if (imageModel != null) {
                                Image(
                                    painter = rememberAsyncImagePainter(imageModel),
                                    contentDescription = null,
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Fit
                                )
                            } else if (emojiText != null) {
                                Text(text = emojiText, fontSize = (24 * imageScale).sp)
                            }
                        }

                        Text(
                            text = displayLabel,
                            fontSize = (9 * titleScale).sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(),
                            color = FitzgeraldTileContent
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        BoardSettingsButton(
            onSettingsClick = onSettingsClick,
            onRefreshBoardUpdates = onRefreshBoardUpdates,
            iconSize = (24 * settingsScale).dp,
            iconTint = MaterialTheme.colorScheme.onSurface,
            modifier = settingsButtonModifier,
        )
    }
}

@Composable
fun ActionBar(
    onSpeak: () -> Unit,
    onClear: () -> Unit,
    onBackspace: () -> Unit,
    onBack: () -> Unit,
    onSettingsClick: () -> Unit,
    onRefreshBoardUpdates: (() -> Unit)?,
    onHomeClick: () -> Unit,
    showSettingsFallback: Boolean,
    canGoBack: Boolean,
    scale: Float,
    showClearButton: Boolean,
    showBackButton: Boolean,
    showBackspaceButton: Boolean,
    showSpeakButton: Boolean,
    homeInActionBar: Boolean,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (showBackButton) {
            ActionButton(
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                backgroundColor = Color(0xFFE0E0E0),
                iconTint = Color.DarkGray,
                onClick = onBack,
                enabled = canGoBack,
                scale = scale,
                modifier = Modifier.weight(1f)
            )
        }

        if (showClearButton) {
            ActionButton(
                icon = Icons.Default.Delete,
                backgroundColor = Color(0xFFFFCDD2),
                iconTint = Color.Red,
                onClick = onClear,
                enabled = true,
                scale = scale,
                modifier = Modifier.weight(1f)
            )
        }

        if (showBackspaceButton) {
            ActionButton(
                icon = Icons.AutoMirrored.Filled.Backspace,
                backgroundColor = Color(0xFFF8BBD0),
                iconTint = Color(0xFFC2185B),
                onClick = onBackspace,
                enabled = true,
                scale = scale,
                modifier = Modifier.weight(1f)
            )
        }

        if (showSpeakButton) {
            ActionButton(
                icon = Icons.AutoMirrored.Filled.VolumeUp,
                backgroundColor = Color(0xFF64B5F6),
                iconTint = Color.White,
                onClick = onSpeak,
                enabled = true,
                scale = scale,
                modifier = Modifier.weight(2f)
            )
        }

        if (homeInActionBar) {
            ActionButton(
                icon = Icons.Default.Home,
                backgroundColor = Color(0xFFE0E0E0),
                iconTint = Color.DarkGray,
                onClick = onHomeClick,
                enabled = true,
                scale = scale,
                modifier = Modifier.weight(1f)
            )
        }

        if (showSettingsFallback) {
            BoardSettingsButton(
                onSettingsClick = onSettingsClick,
                onRefreshBoardUpdates = onRefreshBoardUpdates,
                iconSize = (32 * scale).dp,
                iconTint = Color.White,
                modifier = Modifier
                    .weight(1f)
                    .height((64 * scale).dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF454950)),
            )
        }
    }
}

@Composable
private fun BoardSettingsButton(
    onSettingsClick: () -> Unit,
    onRefreshBoardUpdates: (() -> Unit)?,
    iconSize: Dp,
    iconTint: Color,
    modifier: Modifier,
) {
    val settingsLabel = stringResource(R.string.board_settings_open_caregiver)
    val refreshLabel = stringResource(R.string.board_settings_refresh_updates)
    val openSettings by rememberUpdatedState(onSettingsClick)
    val gestures = if (onRefreshBoardUpdates != null) {
        Modifier.combinedClickable(
            role = Role.Button,
            onClickLabel = refreshLabel,
            onClick = onRefreshBoardUpdates,
            onLongClickLabel = settingsLabel,
            onLongClick = onSettingsClick,
        )
    } else {
        Modifier
            .pointerInput(Unit) {
                detectTapGestures(onLongPress = { openSettings() })
            }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                onLongClick(label = settingsLabel) {
                    openSettings()
                    true
                }
            }
    }

    Box(
        modifier = modifier.then(gestures),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Default.Settings,
            contentDescription = settingsLabel,
            tint = iconTint,
            modifier = Modifier.size(iconSize),
        )
    }
}

@Composable
fun ActionButton(
    icon: ImageVector,
    backgroundColor: Color,
    iconTint: Color,
    onClick: () -> Unit,
    enabled: Boolean,
    scale: Float,
    modifier: Modifier = Modifier
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height((64 * scale).dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = backgroundColor,
            disabledContainerColor = backgroundColor.copy(alpha = 0.4f)
        ),
        shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(0.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (enabled) iconTint else iconTint.copy(alpha = 0.4f),
            modifier = Modifier.size((32 * scale).dp)
        )
    }
}

@Composable
fun AACTileItem(
    tile: CombinedTile,
    userGender: Gender,
    scale: Float,
    modifier: Modifier = Modifier,
    labelLines: Int = 1,
    fitEmoji: Boolean = false,
    onClick: () -> Unit,
) {
    val backgroundColor =
        remember(tile.definition.backgroundColorHex, tile.definition.partOfSpeech) {
            if (tile.definition.backgroundColorHex != null) {
                try {
                    Color(tile.definition.backgroundColorHex.toColorInt())
                } catch (_: Exception) {
                    resolveFitzgeraldColor(tile.definition.partOfSpeech)
                }
            } else {
                resolveFitzgeraldColor(tile.definition.partOfSpeech)
            }
        }

    val displayLabel = if (userGender == Gender.FEMALE) {
        tile.definition.labelFeminine ?: tile.definition.label
    } else {
        tile.definition.label
    }

    TileUI(
        label = displayLabel,
        imageUri = tile.definition.imageUri,
        emoji = tile.definition.emoji,
        backgroundColor = backgroundColor,
        tileType = tile.definition.resolvedType,
        isHidden = tile.layoutState.isHidden,
        scale = scale,
        labelLines = labelLines,
        fitEmoji = fitEmoji,
        modifier = modifier,
        onClick = onClick
    )
}

@Composable
fun TileUI(
    label: String,
    imageUri: String?,
    emoji: String?,
    backgroundColor: Color,
    tileType: TileType,
    modifier: Modifier = Modifier,
    isHidden: Boolean = false,
    scale: Float = 1.0f,
    labelFontSize: TextUnit = 14.sp,
    labelLines: Int = 1,
    fitEmoji: Boolean = false,
    onClick: () -> Unit,
) {
    if (isHidden) return

    val isFolder = tileType == TileType.FOLDER

    val context = LocalContext.current
    val imageModel = remember(imageUri, context) {
        ImageStorageService.resolveImageModel(context, imageUri)
    }

    Card(
        modifier = modifier
            .clickable(onClick = onClick)
            .border(
                width = if (isFolder) 3.dp else 0.dp,
                color = if (isFolder) Color.DarkGray else Color.Transparent,
                shape = RoundedCornerShape(8.dp)
            ),
        shape = RoundedCornerShape(8.dp),
        colors = CardDefaults.cardColors(containerColor = backgroundColor),
        elevation = CardDefaults.cardElevation(2.dp)
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (imageModel != null) {
                        Image(
                            painter = rememberAsyncImagePainter(imageModel),
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit
                        )
                    } else if (emoji != null) {
                        val emojiSize = (56f * scale).sp
                        Text(
                            text = emoji,
                            fontSize = emojiSize,
                            maxLines = if (fitEmoji) 1 else Int.MAX_VALUE,
                            autoSize = if (fitEmoji) boardEmojiAutoSize(emojiSize) else null,
                        )
                    }
                }

                Text(
                    text = label,
                    fontSize = (labelFontSize.value * scale).sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    maxLines = labelLines,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                    color = FitzgeraldTileContent
                )
            }

            val indicatorIcon = when (tileType) {
                TileType.FOLDER -> Icons.Default.Folder
                TileType.CONNECTOR -> Icons.AutoMirrored.Filled.ArrowForward
                TileType.QUICK_FIRE -> Icons.Default.FlashOn
                TileType.BASIC -> null
            }

            if (indicatorIcon != null) {
                Icon(
                    imageVector = indicatorIcon,
                    contentDescription = null,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .size((18f * scale).dp),
                    tint = FitzgeraldTileContent
                )
            }
        }
    }
}
