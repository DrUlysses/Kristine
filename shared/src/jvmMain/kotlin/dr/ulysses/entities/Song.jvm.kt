package dr.ulysses.entities

import dr.ulysses.SUPPORTED_EXTENSIONS
import dr.ulysses.fingerprint.opusArtwork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import java.io.File

actual suspend fun refreshSongs(): List<Song> = withContext(Dispatchers.IO) {
    // jaudiotagger only reads java.io.File, so the scan walks Files too
    val songsRoot = File(songsFolder())
    // An unmounted drive would otherwise mark the whole library NotDownloaded
    if (!songsRoot.isDirectory) {
        return@withContext SongRepository.getAllSongs()
    }
    val songs = songsRoot.walkTopDown()
        .filter {
            // "Name.part.mp3" is a download or upload still being written, or left by one that broke off
            it.extension.lowercase() in SUPPORTED_EXTENSIONS && !it.nameWithoutExtension.endsWith(".part")
        }.mapNotNull { file ->
            // Unreadable or tagless files are skipped, not fatal for the whole scan
            runCatching {
                opusTagsOf(file)?.let {
                    scannedSong(
                        file = file,
                        title = it.title,
                        artist = it.artist,
                        album = it.album,
                        duration = it.durationSeconds.toInt()
                    )
                } ?: AudioFileIO.read(file).let {
                    scannedSong(
                        file = file,
                        title = it.tag?.getFirst(FieldKey.TITLE).orEmpty(),
                        artist = it.tag?.getFirst(FieldKey.ARTIST).orEmpty(),
                        album = it.tag?.getFirst(FieldKey.ALBUM).orEmpty(),
                        duration = it.audioHeader.trackLength
                    )
                }
            }.getOrNull()
        }.toList()

    SongRepository.syncWithScan(songs)
    SongFingerprints.fillInBackground()
    songs
}

private fun scannedSong(
    file: File,
    title: String,
    artist: String,
    album: String,
    duration: Int,
) = Song(
    path = "file:///" + file.absolutePath,
    title = title.ifBlank {
        file.nameWithoutExtension
    },
    artist = artist.ifBlank {
        "Unknown artist"
    },
    album = album.ifBlank {
        "Unknown album"
    },
    duration = duration,
)

actual fun getDurationFromMetadata(path: String): Int? =
    runCatching {
        val file = File(path.substringAfter("file:///"))
        opusTagsOf(file)?.durationSeconds?.toInt() ?: AudioFileIO.read(file).audioHeader.trackLength
    }.getOrNull()

internal actual fun editSongFile(
    file: File,
    edit: (File) -> Unit,
) = edit(file)

actual suspend fun artworkFromFile(path: String): ByteArray? = withContext(Dispatchers.IO) {
    runCatching {
        val file = File(localFilePath(path))
        if (opusTagsOf(file) != null) {
            opusArtwork(file.path)
        } else {
            AudioFileIO.read(file).tag?.firstArtwork?.binaryData
        }
    }.getOrNull()
}
