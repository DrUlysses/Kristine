package dr.ulysses.ui.elements

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

// Shown while the list moves; only the thumb takes touches, so the rows' end buttons stay usable
@Composable
internal fun BoxScope.TouchScrollbar(
    state: LazyListState,
    label: (index: Int) -> String?,
) {
    val scope = rememberCoroutineScope()
    // Where the thumb is held, as a fraction of its way down; null while not dragged
    var dragFraction by remember(state) {
        mutableStateOf<Float?>(null)
    }
    // How far the list is scrolled, as a fraction; null when it all fits
    val scrolled by remember(state) {
        derivedStateOf {
            val scrollable = scrollableItems(state)
            if (scrollable > 0) {
                (state.firstVisibleItemIndex.toFloat() / scrollable).coerceIn(
                    minimumValue = 0f,
                    maximumValue = 1f
                )
            } else {
                null
            }
        }
    }
    val isShown = state.isScrollInProgress || dragFraction != null
    val alpha by animateFloatAsState(
        targetValue = if (isShown) {
            1f
        } else {
            0f
        },
        animationSpec = tween(
            durationMillis = 300,
            delayMillis = if (isShown) {
                0
            } else {
                HIDE_DELAY_MS
            }
        )
    )
    val fraction = dragFraction ?: scrolled
    if (fraction == null || alpha == 0f) {
        return
    }
    BoxWithConstraints(
        modifier = Modifier.matchParentSize()
    ) {
        val density = LocalDensity.current
        val travel = constraints.maxHeight - with(density) {
            THUMB_HEIGHT.toPx()
        }
        val thumbY = (travel * fraction).roundToInt()
        Box(
            contentAlignment = Alignment.CenterEnd,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset {
                    IntOffset(
                        x = 0,
                        y = thumbY
                    )
                }.size(
                    width = TOUCH_WIDTH,
                    height = THUMB_HEIGHT
                ).alpha(alpha)
                .pointerInput(
                    state,
                    travel
                ) {
                    // The row the list was last moved to while dragging
                    var shownIndex = -1
                    detectVerticalDragGestures(
                        onDragStart = {
                            dragFraction = scrolled ?: 0f
                            shownIndex = -1
                        },
                        onDragEnd = {
                            dragFraction = null
                        },
                        onDragCancel = {
                            dragFraction = null
                        }
                    ) { change, dragAmount ->
                        change.consume()
                        val next = ((dragFraction ?: 0f) + dragAmount / travel).coerceIn(
                            minimumValue = 0f,
                            maximumValue = 1f
                        )
                        dragFraction = next
                        val index = indexAt(
                            state = state,
                            fraction = next
                        )
                        // Each move lays the list out anew: only when the thumb reaches another row
                        if (index != shownIndex) {
                            shownIndex = index
                            scope.launch {
                                state.scrollToItem(index)
                            }
                        }
                    }
                }
        ) {
            Box(
                modifier = Modifier
                    .padding(
                        end = 4.dp
                    ).size(
                        width = if (dragFraction != null) {
                            8.dp
                        } else {
                            6.dp
                        },
                        height = THUMB_HEIGHT
                    ).background(
                        color = if (dragFraction != null) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        shape = RoundedCornerShape(4.dp)
                    )
            )
        }
        val held = dragFraction
        val text = held?.let {
            label(
                indexAt(
                    state = state,
                    fraction = it
                )
            )
        }
        if (text != null) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset {
                        IntOffset(
                            x = -(TOUCH_WIDTH + 8.dp).roundToPx(),
                            y = (thumbY + (THUMB_HEIGHT - BUBBLE_SIZE).roundToPx() / 2).coerceAtLeast(0)
                        )
                    }.size(BUBBLE_SIZE)
            ) {
                Box(
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = text,
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        }
    }
}

// How many rows the list can scroll past: all but the ones on screen
private fun scrollableItems(state: LazyListState): Int {
    val info = state.layoutInfo
    return info.totalItemsCount - info.visibleItemsInfo.size
}

// The row at the top of the list when the thumb is at [fraction]: the inverse of where the thumb shows a row
private fun indexAt(
    state: LazyListState,
    fraction: Float,
): Int = (fraction * scrollableItems(state).coerceAtLeast(0)).roundToInt()

private val TOUCH_WIDTH = 32.dp
private val THUMB_HEIGHT = 48.dp
private val BUBBLE_SIZE = 64.dp
private const val HIDE_DELAY_MS = 1500
