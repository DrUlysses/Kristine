package dr.ulysses.entities

import io.github.vinceglb.filekit.PlatformFile

// The browser has no access to the song files
actual suspend fun musicFolder(): String? = null

actual fun pickerFolder(path: String): PlatformFile? = null

actual suspend fun moveSongFile(
    from: String,
    to: String,
): Boolean = false

actual suspend fun writeSongFile(
    file: String,
    content: SongContent,
): String? = null

actual fun readSongFile(path: String): SongContent? = null

internal actual suspend fun playlistFiles(root: String): List<String> = emptyList()

internal actual suspend fun readTextFile(path: String): String? = null

internal actual suspend fun emptyFolders(
    root: String,
    delete: Boolean,
): Int = 0
