package dr.ulysses.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dr.ulysses.entities.Maintenance
import dr.ulysses.entities.SongRepository
import dr.ulysses.entities.repairCovers
import dr.ulysses.ui.elements.songs
import kotlinx.coroutines.flow.Flow

/**
 * A long task over the whole library that the menu offers.
 *
 * @param question Asked before it starts, with [explanation]
 * @param taskName Shown in the menu's list of running tasks
 * @param doneSoFar What it did to the songs so far; null when it only tells at the end
 */
private enum class Operation(
    val icon: ImageVector,
    val description: String,
    val question: String,
    val explanation: String,
    val taskName: String,
    val runningTitle: String,
    val doneSoFar: String?,
    val start: () -> Flow<SongRepository.Progress>,
    val result: (SongRepository.Progress) -> String,
) {
    RemoveMissing(
        icon = Icons.Filled.Delete,
        description = "Remove non-existing",
        question = "Remove non-existing?",
        explanation = "This will remove all songs from the database where the file no longer exists on the device.",
        taskName = "Removing missing songs",
        runningTitle = "Removing non-existing songs",
        doneSoFar = "Removed",
        start = {
            SongRepository.removeNonExistingSongs()
        },
        result = {
            "Removed ${it.changed} non-existing song${
                if (it.changed != 1) {
                    "s"
                } else {
                    ""
                }
            } from the database."
        }
    ),
    UpdateDurations(
        icon = Icons.Filled.Update,
        description = "Update song durations",
        question = "Update song durations?",
        explanation = "This will update the duration for all songs in the database from their metadata. This can fix " +
                "issues with the player slider.",
        taskName = "Updating durations",
        runningTitle = "Updating song durations",
        doneSoFar = "Updated",
        start = {
            SongRepository.updateSongDurations()
        },
        result = {
            "Updated the duration of ${songs(it.changed)}. The player slider should now work correctly."
        }
    ),
    RepairCovers(
        icon = Icons.Filled.ImageSearch,
        description = "Repair wrong covers",
        question = "Repair wrong covers?",
        explanation = "Before version 1.19.0, a song without a cover could get the one of another song. This looks " +
                "up every song online and replaces such covers, also in the files. Other covers stay.",
        taskName = "Repairing covers",
        runningTitle = "Checking covers",
        // What it found is repaired at the end
        doneSoFar = null,
        start = {
            repairCovers()
        },
        result = {
            "Repaired the covers of ${songs(it.changed)}." + if (it.failed > 0) {
                " ${songs(it.failed)} couldn't be checked or changed; try again later."
            } else {
                ""
            }
        }
    ),
}

/**
 * FAB menu of the ManageUnsortedList screen, modeled on material3's FloatingActionButtonMenu.
 */
@Composable
fun UnsortedFabMenu() {
    var isExpanded by remember {
        mutableStateOf(false)
    }
    var asked by remember {
        mutableStateOf<Operation?>(null)
    }
    // Until its result was read
    var running by remember {
        mutableStateOf<Operation?>(null)
    }
    var progress by remember {
        mutableStateOf(SongRepository.Progress())
    }

    asked?.let { operation ->
        QuestionDialog(
            operation = operation,
            onDismiss = {
                asked = null
            },
            onConfirm = {
                asked = null
                // Only one runs at a time; the dialog of another would never close
                if (Maintenance.running.value == null) {
                    running = operation
                    progress = SongRepository.Progress()
                    // Runs on when this screen is left; the menu then shows its progress
                    Maintenance.run(
                        name = operation.taskName,
                        progress = operation.start()
                    ) {
                        progress = it
                    }
                }
            }
        )
    }
    running?.let { operation ->
        if (progress.isComplete) {
            ResultDialog(
                text = operation.result(progress),
                onDismiss = {
                    running = null
                }
            )
        } else {
            ProgressDialog(
                operation = operation,
                progress = progress
            )
        }
    }

    Column(
        horizontalAlignment = Alignment.End,
        modifier = Modifier.fillMaxSize().padding(8.dp)
    ) {
        Spacer(
            modifier = Modifier.weight(1f)
        )
        if (isExpanded) {
            Operation.entries.forEach {
                SmallFloatingActionButton(
                    onClick = {
                        isExpanded = false
                        asked = it
                    },
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.padding(
                        bottom = 8.dp
                    )
                ) {
                    Icon(
                        imageVector = it.icon,
                        contentDescription = it.description
                    )
                }
            }
        }
        MenuButton(
            isExpanded = isExpanded,
            onClick = {
                isExpanded = !isExpanded
            }
        )
    }
}

@Composable
private fun MenuButton(
    isExpanded: Boolean,
    onClick: () -> Unit,
) {
    val rotation by animateFloatAsState(
        targetValue = if (isExpanded) {
            90f
        } else {
            0f
        },
        label = "rotation"
    )
    val fabScale by animateFloatAsState(
        targetValue = if (isExpanded) {
            1.1f
        } else {
            1.0f
        },
        label = "fabScale"
    )
    FloatingActionButton(
        onClick = onClick,
        modifier = Modifier.scale(fabScale)
    ) {
        Icon(
            imageVector = if (isExpanded) {
                Icons.Filled.Close
            } else {
                Icons.Filled.Add
            },
            contentDescription = if (isExpanded) {
                "Close menu"
            } else {
                "Open menu"
            },
            modifier = Modifier.rotate(rotation)
        )
    }
}

@Composable
private fun QuestionDialog(
    operation: Operation,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) = AlertDialog(
    onDismissRequest = onDismiss,
    title = {
        Text(operation.question)
    },
    text = {
        Text(operation.explanation)
    },
    confirmButton = {
        TextButton(
            onClick = onConfirm
        ) {
            Text("Yes")
        }
    },
    dismissButton = {
        TextButton(
            onClick = onDismiss
        ) {
            Text("No")
        }
    }
)

@Composable
private fun ProgressDialog(
    operation: Operation,
    progress: SongRepository.Progress,
) = AlertDialog(
    onDismissRequest = { /* Not dismissable while the operation runs */ },
    title = {
        Text(operation.runningTitle)
    },
    text = {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Processed ${progress.processed} of ${progress.total} songs",
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(
                    bottom = 8.dp
                )
            )
            LinearProgressIndicator(
                progress = {
                    progress.processed.toFloat() / progress.total.coerceAtLeast(1)
                },
                modifier = Modifier.fillMaxWidth()
            )
            operation.doneSoFar?.let {
                Text(
                    text = "$it ${progress.changed} songs so far",
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(
                        top = 8.dp
                    )
                )
            }
        }
    },
    confirmButton = {}
)

@Composable
private fun ResultDialog(
    text: String,
    onDismiss: () -> Unit,
) = AlertDialog(
    onDismissRequest = onDismiss,
    title = {
        Text("Operation Complete")
    },
    text = {
        Text(text)
    },
    confirmButton = {
        TextButton(
            onClick = onDismiss
        ) {
            Text("OK")
        }
    }
)
