package com.kon.myaacapp.ui.admin.grid

import android.content.res.Configuration
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.graphics.toColorInt
import coil.compose.rememberAsyncImagePainter
import com.kon.myaacapp.R
import com.kon.myaacapp.data.repository.DEFAULT_KEEP_PORTRAIT_LAYOUT_IN_LANDSCAPE
import com.kon.myaacapp.domain.model.CombinedTile
import com.kon.myaacapp.domain.model.TileType
import com.kon.myaacapp.service.image.ImageStorageService
import com.kon.myaacapp.ui.communication.boardEmojiAutoSize
import com.kon.myaacapp.ui.communication.boardGridLayout
import com.kon.myaacapp.ui.communication.boardTileContentScale
import com.kon.myaacapp.ui.communication.hasRoomForLargerBoardControls
import com.kon.myaacapp.ui.theme.FitzgeraldTileContent
import com.kon.myaacapp.ui.theme.resolveFitzgeraldColor

@Composable
fun AdminEditableGridScreen(
    state: AdminGridState,
    onAction: (AdminGridAction) -> Unit,
    keepPortraitLayoutInLandscape: Boolean = DEFAULT_KEEP_PORTRAIT_LAYOUT_IN_LANDSCAPE,
) {
    val roomyWindow = hasRoomForLargerBoardControls()
    val orientation =
        LocalConfiguration.current.orientation

    val gridState =
        rememberLazyGridState()

    val tileMap = remember(state.tiles) {
        state.tileMap
    }
    val visibleRows = state.safeGridRows
    val portraitColumns = state.safeGridColumns
    val gridLayout = remember(portraitColumns, visibleRows, orientation, keepPortraitLayoutInLandscape, tileMap) {
        boardGridLayout(
            portraitColumns = portraitColumns,
            rows = visibleRows,
            landscape = orientation == Configuration.ORIENTATION_LANDSCAPE,
            keepPortraitLayout = keepPortraitLayoutInLandscape,
            highestCellIndex = tileMap.keys.maxOrNull() ?: -1,
            editing = true,
        )
    }
    val columns = gridLayout.columns

    BoxWithConstraints(
        modifier = Modifier.fillMaxSize()
    ) {
        val spacing = 8.dp

        val contentPadding = 8.dp

        val totalVerticalSpacing =
            spacing * (visibleRows - 1)

        val cellHeight = maxOf(
            0.dp,
            (
                    maxHeight -
                            totalVerticalSpacing -
                            16.dp
                    ) / visibleRows
        )
        val cellWidth = (maxWidth - 16.dp - spacing * (columns - 1)) / columns
        val containerScale = state.gridTileContainerScale.coerceIn(0.1f, 1f)
        val tileScale = if (roomyWindow) {
            boardTileContentScale(cellWidth * containerScale, cellHeight * containerScale)
        } else {
            1f
        }

        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Fixed(columns),
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(
                    gridState,
                    gridLayout,
                    onAction,
                ) {
                    fun getIndexFromTouch(
                        touchX: Float,
                        touchY: Float,
                    ): Int? {
                        val paddingPx = contentPadding.roundToPx()
                        val matchedItem =
                            gridState.layoutInfo
                                .visibleItemsInfo
                                .find { itemInfo ->
                                    val left =
                                        itemInfo.offset.x + paddingPx

                                    val right =
                                        left + itemInfo.size.width

                                    val top =
                                        itemInfo.offset.y + paddingPx

                                    val bottom =
                                        top + itemInfo.size.height

                                    touchX >= left && touchX < right &&
                                            touchY >= top && touchY < bottom
                                }

                        return matchedItem?.key as? Int
                    }

                    detectDragGesturesAfterLongPress(
                        onDragStart = { offset ->
                            val draggedCellIndex =
                                getIndexFromTouch(
                                    touchX = offset.x,
                                    touchY = offset.y,
                                )

                            onAction(
                                AdminGridAction.DragStarted(
                                    cellIndex = draggedCellIndex,
                                )
                            )
                        },
                        onDrag = { change, _ ->
                            change.consume()

                            val hoveredCellIndex =
                                getIndexFromTouch(
                                    touchX = change.position.x,
                                    touchY = change.position.y,
                                )

                            onAction(
                                AdminGridAction.DragHovered(
                                    cellIndex = hoveredCellIndex,
                                )
                            )
                        },
                        onDragEnd = {
                            onAction(
                                AdminGridAction.DragEnded
                            )
                        },
                        onDragCancel = {
                            onAction(
                                AdminGridAction.DragCancelled
                            )
                        },
                    )
                },
            contentPadding = PaddingValues(contentPadding),
            horizontalArrangement =
                Arrangement.spacedBy(spacing),
            verticalArrangement =
                Arrangement.spacedBy(spacing)
        ) {
            items(
                count = gridLayout.cellIndices.size,
                key = { index ->
                    gridLayout.cellIndices[index] ?: "unused_cell_$index"
                }
            ) { index ->
                val cellIndex = gridLayout.cellIndices[index]
                val tile = cellIndex?.let(tileMap::get)

                val isDragged =
                    cellIndex != null && cellIndex == state.draggedIndex

                val isHovered =
                    cellIndex != null && cellIndex == state.hoveredIndex

                val dragScale by animateFloatAsState(
                    targetValue = if (isDragged) {
                        0.9f
                    } else {
                        1f
                    },
                    label = "tileDragScale"
                )

                val dragAlpha by animateFloatAsState(
                    targetValue = if (isDragged) {
                        0.6f
                    } else {
                        1f
                    },
                    label = "tileDragAlpha"
                )

                Box(
                    modifier = Modifier
                        .height(cellHeight)
                        .fillMaxWidth()
                        .graphicsLayer {
                            scaleX = dragScale
                            scaleY = dragScale
                            alpha = dragAlpha
                        }
                        .border(
                            width = if (isHovered) {
                                3.dp
                            } else {
                                0.dp
                            },
                            color = if (isHovered) {
                                Color.Blue
                            } else {
                                Color.Transparent
                            },
                            shape = RoundedCornerShape(8.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (tile != null) {
                        Box(
                            modifier = Modifier.fillMaxSize(
                                fraction = containerScale,
                            )
                        ) {
                            AdminTileItem(
                                tile = tile,
                                scale = state.gridTileScale * tileScale,
                                labelLines = if (tileScale >= 1.25f) 2 else 1,
                                fitEmoji = roomyWindow,
                                onEdit = {
                                    onAction(
                                        AdminGridAction.TileEditClicked(
                                            tile = tile,
                                        )
                                    )
                                },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    } else if (cellIndex != null) {
                        EmptySlot(
                            onClick = {
                                onAction(
                                    AdminGridAction.EmptyCellClicked(
                                        cellIndex = cellIndex,
                                    )
                                )
                            },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun AdminTileItem(
    tile: CombinedTile,
    scale: Float,
    onEdit: () -> Unit,
    modifier: Modifier = Modifier,
    labelLines: Int = 1,
    fitEmoji: Boolean = false,
) {
    val definition = tile.definition

    val backgroundColor = remember(
        definition.backgroundColorHex,
        definition.partOfSpeech
    ) {
        definition.backgroundColorHex
            ?.let { colorHex ->
                runCatching {
                    Color(colorHex.toColorInt())
                }.getOrNull()
            }
            ?: resolveFitzgeraldColor(
                definition.partOfSpeech
            )
    }

    AdminTileUI(
        label = definition.label,
        emoji = definition.emoji,
        imageUri = definition.imageUri,
        backgroundColor = backgroundColor,
        tileType = definition.resolvedType,
        scale = scale,
        labelLines = labelLines,
        fitEmoji = fitEmoji,
        onEdit = onEdit,
        isHidden = tile.layoutState.isHidden,
        modifier = modifier
    )
}

@Composable
fun AdminTileUI(
    label: String,
    emoji: String?,
    imageUri: String?,
    backgroundColor: Color,
    tileType: TileType,
    scale: Float,
    onEdit: () -> Unit,
    modifier: Modifier = Modifier,
    labelSize: TextUnit = 12.sp,
    isHidden: Boolean = false,
    labelLines: Int = 1,
    fitEmoji: Boolean = false,
) {
    val isFolder = tileType == TileType.FOLDER

    val context = LocalContext.current
    val imageModel = remember(imageUri, context) {
        ImageStorageService.resolveImageModel(context, imageUri)
    }

    Card(
        modifier = modifier
            .fillMaxSize()
            .border(
                width = if (isFolder) {
                    3.dp
                } else {
                    0.dp
                },
                color = if (isFolder) {
                    Color.DarkGray
                } else {
                    Color.Transparent
                },
                shape = RoundedCornerShape(8.dp)
            ),
        shape = RoundedCornerShape(8.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isHidden) {
                backgroundColor.copy(alpha = 0.5f)
            } else {
                backgroundColor
            }
        ),
        elevation = CardDefaults.cardElevation(
            defaultElevation = 2.dp
        )
    ) {
        Box(
            modifier = Modifier.fillMaxSize()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(4.dp),
                horizontalAlignment =
                    Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    when {
                        imageModel != null -> {
                            Image(
                                painter =
                                    rememberAsyncImagePainter(
                                        model = imageModel
                                    ),
                                contentDescription = null,
                                modifier =
                                    Modifier.fillMaxSize(),
                                contentScale = ContentScale.Fit
                            )
                        }

                        emoji != null -> {
                            val emojiSize = (56f * scale).sp
                            Text(
                                text = emoji,
                                fontSize = emojiSize,
                                maxLines = if (fitEmoji) 1 else Int.MAX_VALUE,
                                autoSize = if (fitEmoji) boardEmojiAutoSize(emojiSize) else null,
                            )
                        }
                    }
                }

                Text(
                    text = label,
                    fontSize = (
                            labelSize.value * scale
                            ).sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    maxLines = labelLines,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                    color = FitzgeraldTileContent
                )
            }

            val indicatorIcon = when (tileType) {
                TileType.FOLDER -> null

                TileType.CONNECTOR -> {
                    Icons.AutoMirrored.Filled.ArrowForward
                }

                TileType.QUICK_FIRE -> {
                    Icons.Default.FlashOn
                }

                TileType.BASIC -> null
            }

            if (indicatorIcon != null) {
                Icon(
                    imageVector = indicatorIcon,
                    contentDescription = null,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .zIndex(2f)
                        .padding(6.dp)
                        .size((16f * scale).dp),
                    tint = FitzgeraldTileContent
                )
            }

            /*
             * The hidden-state overlay is drawn before the edit
             * button and uses a lower z-index. This prevents it
             * from visually or interactively covering the button.
             */
            if (isHidden) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(1f)
                        .background(
                            Color.Gray.copy(alpha = 0.5f)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.tile_hidden),
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            /*
             * The edit button is the topmost interactive element.
             * Only this button opens the tile edit menu.
             */
            IconButton(
                onClick = onEdit,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .zIndex(3f)
                    .padding(4.dp)
                    .size(36.dp)
                    .background(
                        color = Color.Black.copy(
                            alpha = 0.55f
                        ),
                        shape = RoundedCornerShape(6.dp)
                    )
            ) {
                Icon(
                    imageVector = Icons.Default.Edit,
                    contentDescription = "Edit tile",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
fun EmptySlot(
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(8.dp))
            .background(
                MaterialTheme.colorScheme.surfaceVariant.copy(
                    alpha = 0.5f
                )
            )
            .clickable(
                onClick = onClick
            )
            .border(
                width = 1.dp,
                color =
                    MaterialTheme.colorScheme.outline.copy(
                        alpha = 0.3f
                    ),
                shape = RoundedCornerShape(8.dp)
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Default.Add,
            contentDescription = "Add tile",
            tint =
                MaterialTheme.colorScheme.onSurfaceVariant.copy(
                    alpha = 0.5f
                )
        )
    }
}
