package dr.ulysses.ui.elements

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import dr.ulysses.models.MainViewModel

/**
 * Tells that the edits of the songs with these [titles] weren't saved, as their files couldn't be changed.
 */
@Composable
fun NotSavedDialog(titles: List<String>) {
    AlertDialog(
        onDismissRequest = MainViewModel::dismissNotSaved,
        title = {
            Text("Not saved")
        },
        text = {
            val names = titles.take(MAX_TITLES).joinToString {
                "“$it”"
            }
            val more = titles.size - MAX_TITLES
            Text(
                "${songs(titles.size)} couldn't be changed: $names${
                    if (more > 0) {
                        " and $more more"
                    } else {
                        ""
                    }
                }. The old details stay, in the app and in the file. To change them, save again and allow access to " +
                        "the file when asked."
            )
        },
        confirmButton = {
            TextButton(
                onClick = MainViewModel::dismissNotSaved
            ) {
                Text("OK")
            }
        }
    )
}

private const val MAX_TITLES = 3
