package dr.ulysses.entities

// The browser has no access to the song files
actual suspend fun deleteSongFile(path: String): Boolean = false

actual fun needsAllFilesAccess(): Boolean = false

actual fun requestAllFilesAccess() = Unit
