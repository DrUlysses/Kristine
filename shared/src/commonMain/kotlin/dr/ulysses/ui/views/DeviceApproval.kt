package dr.ulysses.ui.views

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dr.ulysses.api.internal.LibraryClient
import dr.ulysses.network.*
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.time.Instant

private const val CODE_LENGTH = 6

/**
 * Asks for approval on a server that doesn't know this device, and answers other devices that ask for it.
 */
@Composable
fun DeviceApproval() {
    // Requests for this device's own server can be answered while its screen is on
    LaunchedEffect(Unit) {
        DeviceAccess.asApprover {
            awaitCancellation()
        }
    }
    val pairing by NetworkManager.pairing.collectAsState()
    pairing?.let {
        PairingDialog(it)
    }
    val own by DeviceAccess.requests.collectAsState(emptyList())
    val remote by NetworkManager.approvalRequests.collectAsState()
    val request = own.firstOrNull() ?: remote.firstOrNull() ?: return
    // A new dialog for each request, so a tap meant for one can't answer the next
    key(request.id) {
        ApprovalDialog(
            request = request,
            onAnswer = { number ->
                if (request in own) {
                    DeviceAccess.answer(
                        requestId = request.id,
                        number = number
                    )
                } else {
                    NetworkManager.send(
                        AnswerApprovalCommand(
                            requestId = request.id,
                            number = number
                        )
                    )
                }
            }
        )
    }
}

@Composable
private fun PairingDialog(pairing: NetworkManager.Pairing) {
    var code by remember {
        mutableStateOf("")
    }
    val canSend = code.length == CODE_LENGTH && pairing.code != NetworkManager.CodeState.Checking
    fun send() {
        if (canSend) {
            NetworkManager.enterPairingCode(code)
        }
    }
    AlertDialog(
        // Only Cancel ends it, not a tap beside it
        onDismissRequest = {},
        title = {
            Text("Approve this device")
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                if (pairing.needsCode) {
                    Text(
                        "Enter the code from the log of the server at ${pairing.address}, " +
                                "e.g. in Arcane or with docker logs."
                    )
                    OutlinedTextField(
                        value = code,
                        onValueChange = { text ->
                            code = text.filter {
                                it in '0'..'9'
                            }.take(CODE_LENGTH)
                        },
                        label = {
                            Text("Code")
                        },
                        singleLine = true,
                        isError = pairing.code == NetworkManager.CodeState.Wrong,
                        supportingText = {
                            Text(
                                when (pairing.code) {
                                    NetworkManager.CodeState.Empty -> "$CODE_LENGTH digits"
                                    NetworkManager.CodeState.Checking -> "Checking…"
                                    NetworkManager.CodeState.Wrong -> "Wrong code, look at the log's last one"
                                }
                            )
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                send()
                            }
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    Text(
                        text = pairing.number.toString(),
                        style = MaterialTheme.typography.displayLarge,
                        color = MaterialTheme.colorScheme.primary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        "Open Kristine on a device that is connected to ${pairing.address} and tap this number there."
                    )
                    TextButton(
                        onClick = NetworkManager::askForPairingCode
                    ) {
                        Text("No other device at hand")
                    }
                }
            }
        },
        confirmButton = {
            if (pairing.needsCode) {
                TextButton(
                    onClick = ::send,
                    enabled = canSend
                ) {
                    Text("Approve")
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = NetworkManager::disconnect
            ) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun ApprovalDialog(
    request: ApprovalRequest,
    onAnswer: (Int?) -> Unit,
) {
    AlertDialog(
        // Only an answer ends it, not a tap beside it
        onDismissRequest = {},
        title = {
            Text("${request.name} wants to connect")
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    request.numbers.forEach { number ->
                        FilledTonalButton(
                            onClick = {
                                onAnswer(number)
                            },
                            contentPadding = PaddingValues(
                                vertical = 16.dp
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = number.toString(),
                                style = MaterialTheme.typography.headlineSmall
                            )
                        }
                    }
                }
                // Below the numbers, so these fit a phone on its side
                Text(
                    "Tap the number it shows. Refuse if it isn't yours: it could play, change and delete the " +
                            "server's songs. Its address is ${request.address}."
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onAnswer(null)
                },
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                )
            ) {
                Text("Refuse")
            }
        }
    )
}

/**
 * Opens the list of the devices approved on the connected server when [onServer], else on this device's own.
 */
@Composable
internal fun ApprovedDevicesButton(
    onServer: Boolean,
    enabled: Boolean = true,
) {
    var isOpen by remember {
        mutableStateOf(false)
    }
    TextButton(
        onClick = {
            isOpen = true
        },
        enabled = enabled,
        colors = ButtonDefaults.textButtonColors(
            contentColor = LocalContentColor.current
        ),
        contentPadding = ButtonDefaults.TextButtonWithIconContentPadding
    ) {
        Icon(
            imageVector = Icons.Filled.Devices,
            contentDescription = null,
            modifier = Modifier.size(ButtonDefaults.IconSize)
        )
        Spacer(Modifier.size(ButtonDefaults.IconSpacing))
        Text("Approved devices")
    }
    if (isOpen) {
        ApprovedDevices(
            onServer = onServer,
            onDismiss = {
                isOpen = false
            }
        )
    }
}

@Composable
private fun ApprovedDevices(
    onServer: Boolean,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var isLoading by remember {
        mutableStateOf(true)
    }
    var devices by remember {
        mutableStateOf<List<ApprovedDevice>?>(null)
    }

    suspend fun load() {
        devices = if (onServer) {
            LibraryClient.devices()
        } else {
            DeviceAccess.devices.first()
        }
        isLoading = false
    }

    LaunchedEffect(Unit) {
        load()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("Approved devices")
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                val list = devices
                when {
                    isLoading -> CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    )

                    list == null -> Text("The server didn't answer. An older Kristine has no approved devices; update it.")
                    list.isEmpty() -> Text("No other device may use this one's server yet. Connect from it to approve it here.")
                    else -> list.forEach { device ->
                        ListItem(
                            supportingContent = {
                                // The date, e.g. 2026-01-31
                                val date = Instant.fromEpochMilliseconds(device.approvedAt).toString().take(10)
                                Text(
                                    if (device.isThis) {
                                        "This device · $date"
                                    } else {
                                        date
                                    }
                                )
                            },
                            trailingContent = {
                                IconButton(
                                    onClick = {
                                        scope.launch {
                                            if (onServer) {
                                                LibraryClient.removeDevice(device.id)
                                            } else {
                                                DeviceAccess.remove(device.id)
                                            }
                                            load()
                                        }
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = "Remove ${device.name}"
                                    )
                                }
                            },
                            colors = ListItemDefaults.colors(
                                containerColor = AlertDialogDefaults.containerColor
                            )
                        ) {
                            Text(device.name)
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
