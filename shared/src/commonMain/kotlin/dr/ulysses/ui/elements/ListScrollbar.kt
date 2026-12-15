package dr.ulysses.ui.elements

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable

/**
 * A scrollbar at the end of the box for the list in it, dragged to jump through the list. On a phone it shows while
 * the list moves, and while dragged a bubble shows [label] of the row at the thumb, e.g. the first letter of a sorted
 * list; null shows no bubble.
 */
@Composable
expect fun BoxScope.ListScrollbar(
    state: LazyListState,
    label: (index: Int) -> String? = {
        null
    },
)
