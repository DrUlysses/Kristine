package dr.ulysses.entities

actual suspend fun deleteSongFile(path: String): Boolean = MusicFolder.delete(path)

// The browser allows the whole folder or nothing
actual suspend fun allowChanges(
    paths: List<String>,
    again: Boolean,
) = MusicFolder.allowChanges()

internal actual fun isSameFile(
    a: String,
    b: String,
): Boolean = a == b
