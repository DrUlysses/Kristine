package dr.ulysses.ui.elements

import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

// A mouse finds the row by the scrollbar's position; no bubble
@Composable
actual fun BoxScope.ListScrollbar(
    state: LazyListState,
    label: (index: Int) -> String?,
) {
    VerticalScrollbar(
        adapter = rememberScrollbarAdapter(
            scrollState = state
        ),
        style = LocalScrollbarStyle.current.copy(
            minimalHeight = 48.dp,
            thickness = 20.dp,
            shape = RoundedCornerShape(24.dp)
        ),
        modifier = Modifier
            .align(Alignment.CenterEnd)
            .fillMaxHeight()
    )
}
