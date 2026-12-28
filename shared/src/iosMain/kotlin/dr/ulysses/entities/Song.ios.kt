@file:OptIn(ExperimentalForeignApi::class)

package dr.ulysses.entities

import dr.ulysses.SUPPORTED_EXTENSIONS
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import platform.AVFoundation.*
import platform.CoreMedia.CMTimeGetSeconds
import platform.Foundation.NSURL

/**
 * The song's file at [path] for Apple's player, which also reads its tags.
 */
internal fun audioFile(path: String): AVURLAsset = AVURLAsset(
    uRL = NSURL.fileURLWithPath(localFilePath(path)),
    // Else the position after a seek in an MP3 with a variable bitrate is only a guess
    options = mapOf<Any?, Any>(AVURLAssetPreferPreciseDurationAndTimingKey to true)
)

actual suspend fun refreshSongs(): List<Song> = withContext(Dispatchers.IO) {
    // Read again only when new: Apple's tag reader takes a while for each file
    val known = SongRepository.ownSongs().associateBy {
        it.path
    }
    val songs = filesIn(MUSIC_FOLDER).filter {
        // "Name.part.mp3" is a transfer still being written, or left by one that broke off
        it.substringAfterLast('.').lowercase() in SUPPORTED_EXTENSIONS &&
                !it.substringBeforeLast('.').endsWith(".part")
    }.map {
        known[it] ?: scannedSong(it)
    }.toList()
    SongRepository.syncWithScan(songs)
    songs
}

private fun isFlac(path: String) = path.endsWith(
    suffix = ".flac",
    ignoreCase = true
)

private fun scannedSong(path: String): Song {
    val file = audioFile(path)
    val flacTexts = if (isFlac(path)) {
        flacTexts(localFilePath(path))
    } else {
        emptyMap()
    }
    return Song(
        path = path,
        title = file.text(AVMetadataCommonKeyTitle)
            ?: flacTexts["TITLE"]
            ?: path.substringAfterLast('/').substringBeforeLast('.'),
        artist = file.text(AVMetadataCommonKeyArtist) ?: flacTexts["ARTIST"] ?: "Unknown artist",
        album = file.text(AVMetadataCommonKeyAlbumName) ?: flacTexts["ALBUM"] ?: "Unknown album",
        duration = file.seconds()
    )
}

private fun AVURLAsset.item(key: String?): AVMetadataItem? = commonMetadata.firstNotNullOfOrNull { item ->
    (item as? AVMetadataItem)?.takeIf {
        it.commonKey == key
    }
}

private fun AVURLAsset.text(key: String?): String? = item(key)?.stringValue?.ifBlank {
    null
}

// Not a number when the file can't be read
private fun AVURLAsset.seconds(): Int? = CMTimeGetSeconds(duration).takeIf {
    it.isFinite()
}?.toInt()

actual suspend fun getDurationFromMetadata(path: String): Int? = withContext(Dispatchers.IO) {
    audioFile(path).seconds()
}

actual suspend fun artworkFromFile(path: String): ByteArray? = coverInFile(path)

actual suspend fun coverInFile(path: String): ByteArray? = withContext(Dispatchers.IO) {
    if (isFlac(path)) {
        flacCover(localFilePath(path))
    } else {
        audioFile(path).item(AVMetadataCommonKeyArtwork)?.dataValue?.toBytes()
    }
}

actual fun isSamePicture(
    picture: ByteArray,
    other: ByteArray?,
): Boolean = haveSamePixels(
    picture = picture,
    other = other
)
