package dr.ulysses.ui.elements

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import dr.ulysses.entities.TEXT_MODEL_SIZE
import dr.ulysses.entities.TextModel
import kotlinx.coroutines.launch

/**
 * Downloads and removes the model that reads playlist requests on this device ([TextModel]).
 */
@Composable
fun TextModelRow(
    modifier: Modifier = Modifier,
) {
    val state by TextModel.state.collectAsState()
    val scope = rememberCoroutineScope()
    val progress = state.progress
    Column(
        modifier = modifier
    ) {
        ListItem(
            supportingContent = {
                Text(
                    when {
                        progress != null -> "Downloading, ${(progress * 100).toInt()} % of $TEXT_MODEL_SIZE"
                        state.isInstalled -> "Makes playlists from text without the AI server. Uses $TEXT_MODEL_SIZE."
                        state.hasFailed -> "The download stopped. Check the connection and the free space, then go on."
                        else -> "Makes playlists from text without the AI server. $TEXT_MODEL_SIZE from Hugging Face."
                    }
                )
            },
            trailingContent = {
                TextButton(
                    onClick = {
                        when {
                            progress != null -> TextModel.cancelDownload()
                            state.isInstalled -> scope.launch {
                                TextModel.remove()
                            }

                            else -> TextModel.download()
                        }
                    }
                ) {
                    Text(
                        when {
                            progress != null -> "Cancel"
                            state.isInstalled -> "Remove"
                            state.hasFailed -> "Go on"
                            else -> "Download"
                        }
                    )
                }
            },
            colors = ListItemDefaults.colors(
                containerColor = Color.Transparent
            )
        ) {
            Text("Text model on this phone")
        }
        progress?.let {
            LinearProgressIndicator(
                progress = {
                    it
                },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
