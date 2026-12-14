package dr.ulysses.entities

import dr.ulysses.SUPPORTED_EXTENSIONS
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
            it.extension in SUPPORTED_EXTENSIONS && !it.nameWithoutExtension.endsWith(".part")
        }.mapNotNull { file ->
            // Unreadable or tagless files are skipped, not fatal for the whole scan
            runCatching {
                val audio = AudioFileIO.read(file)
                Song(
                    path = "file:///" + file.absolutePath,
                    title = audio.tag?.getFirst(FieldKey.TITLE).orEmpty().ifBlank {
                        file.nameWithoutExtension
                    },
                    artist = audio.tag?.getFirst(FieldKey.ARTIST).orEmpty().ifBlank {
                        "Unknown artist"
                    },
                    album = audio.tag?.getFirst(FieldKey.ALBUM).orEmpty().ifBlank {
                        "Unknown album"
                    },
                    artwork = audio.tag?.firstArtwork?.binaryData,
                    duration = audio.audioHeader.trackLength,
                )
            }.getOrNull()
        }.toList()

    SongRepository.syncWithScan(songs)
    SongFingerprints.fillInBackground()
    songs
}

actual fun getDurationFromMetadata(path: String): Int? =
    runCatching {
        AudioFileIO.read(File(path.substringAfter("file:///"))).audioHeader.trackLength
    }.getOrNull()

internal actual fun editSongFile(
    file: File,
    edit: (File) -> Unit,
) = edit(file)

// The scan stores the cover; this finds it for songs whose entry has none, e.g. ones scanned before it did
actual suspend fun artworkFromFile(path: String): ByteArray? = withContext(Dispatchers.IO) {
    runCatching {
        AudioFileIO.read(File(localFilePath(path))).tag?.firstArtwork?.binaryData
    }.getOrNull()
}
