package dr.ulysses.ui.permissions

import androidx.compose.runtime.Composable

// iOS asks by itself when the app first uses the local network; its own folder needs no permission
@Composable
actual fun PermissionsAlert(
    permissionsGranted: Boolean,
    onPermissionsChange: (Boolean) -> Unit,
) {
}
