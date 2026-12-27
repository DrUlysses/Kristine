package dr.ulysses.ui.elements

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dr.ulysses.player.CastDevice
import dr.ulysses.player.CastState
import dr.ulysses.player.Caster
import dr.ulysses.player.Casting
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.seconds

// Most devices answer within this; after it the hint helps more than waiting
private val HINT_AFTER = 5.seconds

/**
 * The Google Cast devices nearby; it searches while it's open and closes once one plays.
 */
@Composable
fun CastDialog(
    caster: Caster,
    onDismiss: () -> Unit,
) {
    val cast = Casting.state
    val found by remember(caster) {
        caster.devices
    }.collectAsState(emptyList())
    // The one in use stays in the list, also when its announcement got lost
    val devices = (listOfNotNull(cast.device) + found).distinctBy(CastDevice::id)
    val wasConnecting = remember {
        mutableStateOf(false)
    }
    LaunchedEffect(cast) {
        if (cast.isConnecting) {
            wasConnecting.value = true
        } else if (wasConnecting.value && cast.device != null) {
            onDismiss()
        }
    }
    val showsHint by produceState(false) {
        delay(HINT_AFTER)
        value = true
    }

    fun close() {
        // Read once: next time it would look like a new failure
        if (cast.error != null) {
            Casting.state = CastState()
        }
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = ::close,
        icon = {
            Icon(
                imageVector = Icons.Rounded.Cast,
                contentDescription = null
            )
        },
        title = {
            Text("Cast to")
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                cast.error?.let {
                    Text(
                        text = it,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(
                            bottom = 8.dp
                        )
                    )
                }
                devices.forEach { device ->
                    val isChosen = device.id == cast.device?.id
                    RadioRow(
                        selected = isChosen,
                        onClick = {
                            if (!isChosen) {
                                caster.castTo(device)
                            }
                        }
                    ) {
                        Text(
                            text = device.name,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (isChosen && cast.isConnecting) {
                            Text("Connecting…")
                        }
                    }
                }
                if (devices.isEmpty()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(
                            vertical = 12.dp
                        )
                    ) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(24.dp)
                        )
                        Text("Searching…")
                    }
                    if (showsHint) {
                        Text("Turn the TV or speaker on, and use the same Wi-Fi without a VPN.")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = ::close
            ) {
                Text("Close")
            }
        },
        dismissButton = if (cast.device == null) {
            null
        } else {
            {
                TextButton(
                    onClick = {
                        caster.castTo(null)
                        onDismiss()
                    }
                ) {
                    Text("Stop casting")
                }
            }
        }
    )
}
