package dr.ulysses.ui.elements

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kristine.shared.generated.resources.Res

/**
 * The licenses of Kristine and of what the builds contain, from `files/licenses.txt`; a tap on a title opens its text.
 */
@Composable
fun LicensesDialog(
    onDismiss: () -> Unit,
) {
    val sections by produceState(
        initialValue = emptyList()
    ) {
        value = licenseSections(Res.readBytes("files/licenses.txt").decodeToString())
    }
    var opened by remember {
        mutableStateOf<String?>(null)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("Licenses")
        },
        text = {
            LazyColumn {
                sections.forEach { (val title, val paragraphs) ->
                    val isOpen = title == opened
                    item(
                        key = title
                    ) {
                        val rotation by animateFloatAsState(
                            if (isOpen) {
                                180f
                            } else {
                                0f
                            }
                        )
                        ListItem(
                            colors = ListItemDefaults.colors(
                                containerColor = AlertDialogDefaults.containerColor
                            ),
                            trailingContent = {
                                Icon(
                                    imageVector = Icons.Default.ArrowDropDown,
                                    contentDescription = null,
                                    modifier = Modifier.rotate(rotation)
                                )
                            },
                            modifier = Modifier
                                .clickable {
                                    opened = title.takeUnless {
                                        isOpen
                                    }
                                }.semantics {
                                    stateDescription = if (isOpen) {
                                        "Expanded"
                                    } else {
                                        "Collapsed"
                                    }
                                }
                        ) {
                            Text(title)
                        }
                    }
                    if (isOpen) {
                        items(paragraphs) {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(
                                    horizontal = 16.dp,
                                    vertical = 4.dp
                                )
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss
            ) {
                Text("Close")
            }
        }
    )
}

private data class LicenseSection(
    val title: String,
    val paragraphs: List<String>,
)

/**
 * Splits the text at its `==== Title ====` lines, and each part into paragraphs, so that only the visible ones are laid out.
 */
private fun licenseSections(text: String) = text.split(Regex("(?m)^==== ")).drop(1).map { part ->
    LicenseSection(
        title = part.substringBefore(" ===="),
        paragraphs = part.substringAfter('\n').split("\n\n").filter {
            it.isNotBlank()
        }.map {
            it.trim('\n')
        }
    )
}
