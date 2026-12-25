package dr.ulysses.ui.elements

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dr.ulysses.network.NetworkManager

/**
 * Asks for the password when an MPD server wants one, or refused the one it got.
 */
@Composable
fun MpdPasswordDialog() {
    val request by NetworkManager.passwordRequest.collectAsState()
    request?.let {
        // An empty field after each refusal
        key(it) {
            MpdPasswordDialog(it)
        }
    }
}

@Composable
private fun MpdPasswordDialog(request: NetworkManager.PasswordRequest) {
    val password = rememberTextFieldState()
    fun connect() {
        NetworkManager.connectToMpd(
            address = request.address,
            port = request.port,
            password = password.text.toString()
        )
    }
    AlertDialog(
        onDismissRequest = NetworkManager::dismissPasswordRequest,
        title = {
            Text("MPD password")
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                Text(request.reason)
                MpdPasswordField(
                    password = password,
                    label = "Password",
                    onConnect = ::connect
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = ::connect
            ) {
                Text("Connect")
            }
        },
        dismissButton = {
            TextButton(
                onClick = NetworkManager::dismissPasswordRequest
            ) {
                Text("Cancel")
            }
        }
    )
}

@Composable
fun MpdPasswordField(
    password: TextFieldState,
    label: String,
    onConnect: () -> Unit,
) = OutlinedSecureTextField(
    state = password,
    label = {
        Text(label)
    },
    supportingText = {
        Text("Remembered here until you forget the server. MPD sends it unencrypted.")
    },
    keyboardOptions = KeyboardOptions(
        autoCorrectEnabled = false,
        keyboardType = KeyboardType.Password,
        imeAction = ImeAction.Go
    ),
    onKeyboardAction = {
        onConnect()
    },
    modifier = Modifier.fillMaxWidth()
)
