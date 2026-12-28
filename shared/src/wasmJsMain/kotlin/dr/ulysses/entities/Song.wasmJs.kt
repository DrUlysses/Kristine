package dr.ulysses.entities

import kotlin.math.roundToInt

actual suspend fun refreshSongs(): List<Song> {
    MusicFolder.scan()
    return SongRepository.ownSongs()
}

actual fun fileExists(path: String): Boolean = path in MusicFolder

actual suspend fun getDurationFromMetadata(path: String): Int? = MusicFolder.read(path) {
    durationOf(it).roundToInt()
}

actual suspend fun artworkFromFile(path: String): ByteArray? = coverInFile(path)

actual suspend fun coverInFile(path: String): ByteArray? = MusicFolder.read(path) {
    coverOf(it)?.toBytes()
}

actual fun isSamePicture(
    picture: ByteArray,
    other: ByteArray?,
): Boolean = haveSamePixels(
    picture = picture,
    other = other
)
