package dr.ulysses.entities

actual suspend fun refreshSongs(): List<Song> {
    MusicFolder.scan()
    return SongRepository.ownSongs()
}

actual fun fileExists(path: String): Boolean = path in MusicFolder

// A browser reads files only asynchronously; scans store the durations already
actual fun getDurationFromMetadata(path: String): Int? = null

actual suspend fun artworkFromFile(path: String): ByteArray? = MusicFolder.read(path) {
    coverOf(it)?.toBytes()
}
