package dr.ulysses.ui.game

import androidx.compose.ui.window.DialogProperties

internal actual val fullScreenDialog = DialogProperties(
    decorFitsSystemWindows = false,
    dismissOnClickOutside = false,
    usePlatformDefaultWidth = false
)
