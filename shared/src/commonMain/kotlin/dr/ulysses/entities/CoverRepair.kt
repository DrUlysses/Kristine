package dr.ulysses.entities

import dr.ulysses.Logger
import dr.ulysses.api.external.MetadataSearch
import dr.ulysses.api.internal.LibraryTasks
import dr.ulysses.api.internal.RepairCoversCommand
import dr.ulysses.api.internal.isRemote
import dr.ulysses.player.Player
import dr.ulysses.ui.views.forgetArtwork
import dr.ulysses.ui.views.onSongSave
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/**
 * A song with another song's cover: in its file, or only in the library, where the file may have its own.
 */
private class WrongCover(
    val song: Song,
    val isInFile: Boolean,
    val hasOwnInFile: Boolean,
)

/**
 * Replaces the covers that versions before 1.19.0 took from other songs, in the library and in the files, with the
 * right one or none. Only the very picture the catalog has for another song counts as wrong.
 */
// shortcut: a song renamed since isn't found, as the catalog is asked with its present names; compare with every cover
// the catalog has for its album if that matters
fun repairCovers(): Flow<SongRepository.Progress> {
    if (isRemote) {
        return LibraryTasks.maintenance(RepairCoversCommand)
    }
    return channelFlow {
        val songs = SongRepository.ownSongs()
        val start = SongRepository.Progress(
            total = songs.size
        )
        send(start)
        val found = songs.mapParallel(
            parallel = PARALLEL_LOOKUPS,
            onDone = {
                trySend(
                    start.copy(
                        processed = it
                    )
                )
            }
        ) { song ->
            attempt("Couldn't check the cover of ${song.path}") {
                findWrongCover(song)
            }
        }
        val wrong = found.mapNotNull {
            it.getOrNull()
        }
        // One question for all files
        allowChanges(
            wrong.filter {
                it.isInFile
            }.map {
                it.song.path
            }
        )
        val repaired = wrong.count {
            attempt("Couldn't repair the cover of ${it.song.path}") {
                repair(it)
            }.isSuccess
        }
        send(
            start.copy(
                processed = songs.size,
                changed = repaired,
                isComplete = true,
                failed = found.count {
                    it.isFailure
                } + wrong.size - repaired
            )
        )
    }.flowOn(Dispatchers.Default)
}

private suspend fun findWrongCover(song: Song): WrongCover? {
    val others = MetadataSearch.coversOfOthers(song)
    if (others.isEmpty()) {
        return null
    }
    val inFile = coverInFile(song.path)
    val stored = SongRepository.storedArtwork(song.path)
    if (inFile == null && stored == null) {
        return null
    }
    val wrong = others.firstNotNullOfOrNull { url ->
        MetadataSearch.downloadArtwork(url).takeIf {
            isSamePicture(it, inFile) || isSamePicture(it, stored)
        }
    } ?: return null
    val isInFile = isSamePicture(wrong, inFile)
    return WrongCover(
        song = song,
        isInFile = isInFile,
        hasOwnInFile = inFile != null && !isInFile
    )
}

private suspend fun repair(wrong: WrongCover) {
    val song = wrong.song
    // The file's own cover is read when it's shown next
    val cover = if (wrong.hasOwnInFile) {
        null
    } else {
        MetadataSearch.cover(song)
    }
    if (wrong.isInFile) {
        val _ = onSongSave(
            song.copy(
                artwork = cover ?: ByteArray(0)
            )
        ).getOrThrow()
    }
    SongRepository.saveArtwork(
        path = song.path,
        artwork = cover
    )
    withContext(Dispatchers.Main) {
        forgetArtwork(song.path)
        if (wrong.isInFile) {
            Player.onSongFileChanged(
                song = song,
                newPath = song.path
            )
        }
    }
}

private suspend fun <T> attempt(
    problem: String,
    action: suspend () -> T,
): Result<T> = runCatching {
    action()
}.onFailure {
    currentCoroutineContext().ensureActive()
    Logger.w(it) {
        problem
    }
}

private const val PARALLEL_LOOKUPS = 4
