package dr.ulysses.network

import dr.ulysses.entities.SongContent

internal actual val canPlayServerSongsHere = false

// The browser can't store song files, so the web app only remote-controls a server
internal actual class SongCache {
    actual suspend fun pathFor(
        serverPath: String,
        download: suspend (into: suspend (SongContent) -> Unit) -> Unit,
    ): String? = null

    actual suspend fun retain(serverPaths: Set<String>) = Unit
}
