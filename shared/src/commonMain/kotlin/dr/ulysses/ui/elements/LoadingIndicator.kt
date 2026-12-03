package dr.ulysses.ui.elements

import androidx.compose.foundation.layout.*
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dr.ulysses.network.NetworkManager
import androidx.compose.material3.LoadingIndicator as ExpressiveLoadingIndicator

/**
 * A screen-filling placeholder while content loads: Material 3 Expressive's morphing shape, with a label below.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LoadingIndicator() {
    val serverBusy by NetworkManager.serverBusy.collectAsState()
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        ExpressiveLoadingIndicator(
            modifier = Modifier.size(64.dp)
        )
        Spacer(
            modifier = Modifier.height(16.dp)
        )
        Text(
            // The server scans its library; the list comes once it's done
            text = if (serverBusy) {
                "Server busy…"
            } else {
                "Loading…"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
