package dr.ulysses.ui.elements

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp

/**
 * A new name for the artist or album [current], written into the tags of its songs.
 *
 * @param kind What it names, e.g. "Album"
 */
@Composable
fun RenameDialog(
    kind: String,
    current: String,
    onDismiss: () -> Unit,
    onRename: (String) -> Unit,
) {
    var name by remember {
        mutableStateOf(current)
    }
    val isChanged = name.isNotBlank() && name.trim() != current
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Outlined.Edit,
                contentDescription = null
            )
        },
        title = {
            Text("Rename ${kind.lowercase()}")
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Every song of $current gets the new name, written into its tags.")
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                    },
                    label = {
                        Text(kind)
                    },
                    singleLine = true
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = isChanged,
                onClick = {
                    onRename(name.trim())
                }
            ) {
                Text("Rename")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss
            ) {
                Text("Cancel")
            }
        }
    )
}
