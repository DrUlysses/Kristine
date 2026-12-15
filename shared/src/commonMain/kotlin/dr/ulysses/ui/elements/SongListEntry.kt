package dr.ulysses.ui.elements

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dr.ulysses.models.MainViewModel

/**
 * @param isAvailable False for a song whose file is missing: dimmed and not clickable
 * @param trailing At the end of the row, never dimmed, e.g. a [SongDownloadButton]
 */
@Composable
fun SongListEntry(
    modifier: Modifier = Modifier,
    /**
     * The song's path, for loading its cover when [artwork] is null.
     */
    path: String,
    artwork: ByteArray? = null,
    title: String = "Title",
    artist: String = "Unknown Artist",
    isAvailable: Boolean = true,
    onClick: () -> Unit = {},
    trailing: @Composable () -> Unit = {},
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .clickable(
                enabled = isAvailable,
                onClick = onClick
            )
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .alpha(
                    if (isAvailable) {
                        1f
                    } else {
                        0.4f
                    }
                )
        ) {
            SongInfo(
                path = path,
                artwork = artwork,
                title = title,
                artist = artist
            )
        }
        trailing()
    }
}

@Composable
private fun RowScope.SongInfo(
    path: String,
    artwork: ByteArray?,
    title: String,
    artist: String,
) {
    // Cover keeps decoded art in memory and remembers songs without any: scrolling back doesn't load or decode again
    Box(
        modifier = Modifier.padding(8.dp)
    ) {
        Cover(
            key = path,
            size = 64.dp
        ) {
            artwork ?: MainViewModel.artwork(path)
        }
    }
    Column(
        modifier = Modifier
            .align(Alignment.CenterVertically)
            .padding(8.dp)
            .fillMaxWidth(),
        verticalArrangement = Arrangement.SpaceEvenly
    ) {
        Text(
            text = title,
            style = TextStyle(
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
        )
        Text(
            text = artist,
            style = TextStyle(
                fontSize = 14.sp,
                fontWeight = FontWeight.Normal
            )
        )
    }
}
