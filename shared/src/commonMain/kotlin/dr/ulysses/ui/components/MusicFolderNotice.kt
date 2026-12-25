package dr.ulysses.ui.components

import androidx.compose.runtime.Composable

/**
 * Above the lists, what the web app needs to play the songs of a folder on the computer: picking it, access to it, or
 * time to read it. [onConnect] opens Connections instead. Nothing on other devices, and while connected to a server.
 */
@Composable
expect fun MusicFolderNotice(onConnect: () -> Unit)
