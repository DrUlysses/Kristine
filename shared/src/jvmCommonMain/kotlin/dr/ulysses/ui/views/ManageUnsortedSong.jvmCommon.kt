package dr.ulysses.ui.views

import dr.ulysses.entities.Song
import dr.ulysses.entities.editSongFile
import dr.ulysses.entities.opusTagsOf
import dr.ulysses.fingerprint.saveOpusTags
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.audio.wav.WavSaveOptions
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.Tag
import org.jaudiotagger.tag.TagOptionSingleton
import org.jaudiotagger.tag.id3.valuepair.ImageFormats
import org.jaudiotagger.tag.images.StandardArtwork
import org.jaudiotagger.tag.reference.PictureTypes
import java.io.File

/**
 * FLAC and Ogg Vorbis want the picture's size, which jaudiotagger reads with javax.imageio: Android has none, and it
 * knows no WebP. 0 stands for an unknown size.
 */
private class TagArtwork : StandardArtwork() {
    override fun setImageFromData(): Boolean {
        val _ = runCatching {
            super.setImageFromData()
        }
        return true
    }
}

private fun Tag.setCover(artwork: ByteArray) {
    deleteArtworkField()
    if (artwork.isEmpty()) {
        return
    }
    // Without its type and role, MP3 players don't show the picture
    setField(
        TagArtwork().apply {
            binaryData = artwork
            // jaudiotagger knows every common type but WebP
            mimeType = ImageFormats.getMimeTypeForBinarySignature(artwork) ?: "image/webp"
            pictureType = PictureTypes.DEFAULT_ID
        }
    )
}

actual suspend fun onSongSave(song: Song): Result<Song> = runCatching {
    val file = File(song.path.substringAfter("file:///"))
    require(file.exists()) {
        "Song file $file doesn't exist"
    }
    editSongFile(file) { editable ->
        if (opusTagsOf(editable) != null) {
            saveOpusTags(
                path = editable.path,
                title = song.title,
                artist = song.artist,
                album = song.album.orEmpty(),
                artwork = song.artwork
            )?.let {
                error(it)
            }
            return@editSongFile
        }
        val audio = runCatching {
            AudioFileIO.read(editable)
        }.getOrElse {
            throw NoTagsException(it)
        }
        audio.apply {
            tagOrCreateAndSetDefault.apply {
                setField(FieldKey.TITLE, song.title)
                setField(FieldKey.ALBUM, song.album.orEmpty())
                setField(FieldKey.ARTIST, song.artist)
                try {
                    song.artwork?.let(::setCover)
                } catch (_: UnsupportedOperationException) {
                    // WAV files without ID3 tags take names, but no cover: only the library keeps it
                }
            }
            // Else a WAV file with INFO tags only gets empty ID3 tags too, which are read first
            TagOptionSingleton.getInstance().wavSaveOptions = WavSaveOptions.SAVE_BOTH_AND_SYNC
            commit()
        }
    }
    song
}
