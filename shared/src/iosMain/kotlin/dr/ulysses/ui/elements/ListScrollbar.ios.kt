package dr.ulysses.ui.elements

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable

@Composable
actual fun BoxScope.ListScrollbar(
    state: LazyListState,
    label: (index: Int) -> String?,
) = TouchScrollbar(
    state = state,
    label = label
)
