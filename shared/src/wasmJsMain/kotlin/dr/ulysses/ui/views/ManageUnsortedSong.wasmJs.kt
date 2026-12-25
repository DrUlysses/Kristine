package dr.ulysses.ui.views

import dr.ulysses.entities.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

actual suspend fun onSongSave(song: Song): Result<Song> = runCatching {
    MusicFolder.edit(song.path) { audio ->
        setTagOf(audio, "title", song.title)
        setTagOf(audio, "album", song.album.orEmpty())
        setTagOf(audio, "artist", song.artist)
        song.artwork?.let {
            setCoverOf(
                audio = audio,
                cover = it.toJs()
            )
        }
    }
    song
}.onFailure {
    currentCoroutineContext().ensureActive()
}
