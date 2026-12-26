package com.ogabassey.contactscleaner.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.ogabassey.contactscleaner.ui.theme.PrimaryNeon
import kotlinx.coroutines.launch

/**
 * A shared Vertical Scroll Bar that renders entirely in the Draw phase (`drawBehind`)
 * so scrolling 50,000+ contact lists causes zero recompositions or layout passes per frame.
 */
@Composable
fun VerticalScrollBar(
    listState: LazyListState,
    modifier: Modifier = Modifier
) {
    val coroutineScope = rememberCoroutineScope()
    var isDragging by remember { mutableStateOf(false) }

    val isScrolling by remember(listState) {
        derivedStateOf { listState.isScrollInProgress }
    }

    val scrollbarAlpha by animateFloatAsState(
        targetValue = if (isScrolling || isDragging) 1.0f else 0.4f,
        animationSpec = tween(durationMillis = 300),
        label = "scrollbarAlpha"
    )

    val thumbWidth by animateDpAsState(
        targetValue = if (isDragging) 10.dp else 5.dp,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioLowBouncy,
            stiffness = Spring.StiffnessLow
        ),
        label = "scrollbarThumbWidth"
    )

    Box(
        modifier = modifier
            .fillMaxHeight()
            .width(20.dp) // Wide invisible touch target for easier grabbing
            .pointerInput(listState) {
                awaitPointerEventScope {
                    while (true) {
                        val down = awaitFirstDown()
                        try {
                            isDragging = true
                            verticalDrag(down.id) { change ->
                                val trackHeight = size.height.toFloat()
                                val totalItems = listState.layoutInfo.totalItemsCount
                                if (totalItems <= 0 || trackHeight <= 0f) return@verticalDrag

                                val dragPosition = change.position.y.coerceIn(0f, trackHeight)
                                val scrollRatio = dragPosition / trackHeight
                                val targetIndex = (totalItems * scrollRatio).toInt().coerceIn(0, totalItems - 1)

                                coroutineScope.launch {
                                    listState.scrollToItem(targetIndex)
                                }
                                change.consume()
                            }
                        } finally {
                            isDragging = false
                        }
                    }
                }
            }
            .drawBehind {
                // Read layoutInfo & firstVisibleItemIndex ONLY inside drawBehind (Draw phase)
                val layoutInfo = listState.layoutInfo
                val totalItemsCount = layoutInfo.totalItemsCount
                val visibleItems = layoutInfo.visibleItemsInfo
                val currentTrackHeight = size.height

                if (totalItemsCount > 0 && visibleItems.isNotEmpty() && currentTrackHeight > 0f) {
                    val sizeRatio = visibleItems.size.toFloat() / totalItemsCount
                    val scrollRatio = listState.firstVisibleItemIndex.toFloat() / totalItemsCount

                    val thumbHeightPx = (currentTrackHeight * sizeRatio).coerceAtLeast(60f).coerceAtMost(currentTrackHeight)
                    val maxOffset = (currentTrackHeight - thumbHeightPx).coerceAtLeast(0f)
                    val thumbOffsetY = (currentTrackHeight * scrollRatio).coerceIn(0f, maxOffset)
                    val thumbWidthPx = thumbWidth.toPx()
                    val thumbOffsetX = (size.width - thumbWidthPx) / 2f
                    val radius = thumbWidthPx / 2f

                    drawRoundRect(
                        color = PrimaryNeon.copy(alpha = scrollbarAlpha.coerceAtLeast(0.4f)),
                        topLeft = Offset(thumbOffsetX, thumbOffsetY),
                        size = Size(thumbWidthPx, thumbHeightPx),
                        cornerRadius = CornerRadius(radius, radius)
                    )
                }
            }
    )
}
