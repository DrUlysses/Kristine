package dr.ulysses.entities

import dr.ulysses.api.internal.LibraryClient
import dr.ulysses.api.internal.isRemote
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/**
 * The folder sorted songs are filed in; null where song files can't be moved (the browser).
 */
expect suspend fun musicFolder(): String?

/**
 * Moves the song file at [from] to [to], creating its folders; false when that isn't possible or allowed.
 */
expect suspend fun moveSongFile(
    from: String,
    to: String,
): Boolean

/**
 * A song file's bytes, read as they're consumed, so any size fits in memory, and how many there are when known.
 */
class SongContent(
    val channel: ByteReadChannel,
    val length: Long?,
)

/**
 * Writes a new song file at [file], a plain file path, with its folders, as [content] comes in; returns the song's
 * path, or null when a file is there already, or it can't be written, or fewer bytes came than [SongContent.length]
 * promised (a transfer cut off).
 */
expect suspend fun writeSongFile(
    file: String,
    content: SongContent,
): String?

/**
 * The file of the song at [path], read as it's consumed, so any size fits; null when it can't be read, and in the
 * browser.
 */
expect fun readSongFile(path: String): SongContent?

/**
 * The playlist files (.m3u, .m3u8) in the folder [root] and below; empty in the browser.
 */
internal expect suspend fun playlistFiles(root: String): List<String>

/**
 * The text of the file at [path], a plain file path; null when it can't be read, and in the browser.
 */
internal expect suspend fun readTextFile(path: String): String?

/**
 * The folders in [root] holding no file, also through empty folders inside, without [root] itself; deleted first when
 * [delete]. Returns how many there are, or were deleted; a folder that can't be deleted isn't counted then.
 */
internal expect suspend fun emptyFolders(
    root: String,
    delete: Boolean,
): Int

/**
 * A sorted song whose file goes to [target], in the same path form as the song's own path.
 */
@Serializable
data class Move(
    val song: Song,
    val target: String,
)

/**
 * What organizing would do: the moves into [root], and the songs it leaves where they are, with why; the playlist
 * files it imports as playlists, and how many empty folders it deletes.
 */
@Serializable
data class OrganizePlan(
    val root: String,
    val moves: List<Move>,
    val skipped: List<Pair<Song, String>>,
    val playlistFiles: List<String> = emptyList(),
    val emptyFolders: Int = 0,
) {
    @Transient
    val hasWork = moves.isNotEmpty() || playlistFiles.isNotEmpty() || emptyFolders > 0
}

/**
 * Sorted songs not yet at <music folder>/<Artist>/<Album>/<Title>.<ext> (without the album folder when the album
 * is unknown). A song stays where it is when its target is taken, by a file or by another song moving there.
 */
suspend fun planOrganize(): OrganizePlan? {
    if (isRemote) {
        return LibraryClient.organizePlan()
    }
    val root = musicFolder() ?: return null
    val moves = SongRepository.getAllSongs()
        .filter {
            it.state == Song.State.Sorted
        }.map {
            Move(
                song = it,
                target = target(
                    root = root,
                    song = it
                )
            )
        }.filter {
            it.target != it.song.path
        }
    val sameTarget = moves.groupBy {
        it.target
    }.filterValues {
        it.size > 1
    }.keys
    // A disk check per song: kept off the UI thread
    val (taken, free) = withContext(Dispatchers.Default) {
        moves.partition {
            it.target in sameTarget || fileExists(it.target)
        }
    }
    return OrganizePlan(
        root = root,
        playlistFiles = playlistFiles(root),
        emptyFolders = emptyFolders(
            root = root,
            delete = false
        ),
        moves = free,
        // Where names ignore letter case (Android, Windows, macOS), a target differing only in case is the song's own
        // file: it's in place, and renaming it would leave the folder as it is but the entry pointing elsewhere
        skipped = taken.filterNot {
            it.target.equals(
                other = it.song.path,
                ignoreCase = true
            )
        }.map { move ->
            move.song to if (move.target in sameTarget) {
                "another sorted song has the same artist, album and title"
            } else {
                "a file is already at ${move.target.removePrefix("file://")}"
            }
        }
    )
}

/**
 * Imports the playlist files of the music folder as playlists, moves the files and their entries, then deletes the
 * empty folders; returns the moves that failed, whose files and entries stay as they were.
 */
suspend fun organize(moves: List<Move>): List<Move> {
    if (isRemote) {
        return LibraryClient.organize(moves)
    }
    val root = musicFolder()
    // Before the moves: the files name the songs by the paths they have now, and playlists follow the moves
    root?.let {
        importPlaylistFiles(it)
    }
    allowChanges(moves.map {
        it.song.path
    })
    val failed = moves.filterNot {
        moveHere(it)
    }
    root?.let {
        emptyFolders(
            root = it,
            delete = true
        )
    }
    return failed
}

/**
 * Moves the file and its entry on this device; false when the file can't be moved.
 */
private suspend fun moveHere(move: Move): Boolean {
    val moved = moveSongFile(
        from = move.song.path,
        to = move.target
    )
    if (moved) {
        SongRepository.move(
            oldPath = move.song.path,
            newPath = move.target
        )
    }
    return moved
}

/**
 * Moves a song just sorted to where [planOrganize] would, and returns its path afterward: the old one when it
 * stays, because files can't be moved here, it is there already, or its target is taken.
 */
suspend fun fileSorted(song: Song): String {
    val root = musicFolder() ?: return song.path
    val target = target(
        root = root,
        song = song
    )
    if (
        target == song.path ||
        withContext(Dispatchers.Default) {
            fileExists(target)
        }
    ) {
        return song.path
    }
    // On this device also while connected: Sync files songs here
    val moved = moveHere(
        Move(
            song = song,
            target = target
        )
    )
    return if (moved) {
        target
    } else {
        song.path
    }
}

/**
 * Where [song] belongs, written like its own path: desktop paths start with file:///, Android paths don't.
 */
internal fun target(
    root: String,
    song: Song,
): String {
    val prefix = if (song.path.startsWith("file:///")) {
        "file:///"
    } else {
        ""
    }
    val extension = song.path.substringAfterLast(
        delimiter = '.',
        missingDelimiterValue = ""
    )
    // The main artist, so a song with a guest is in the artist's folder
    val folders = listOfNotNull(
        root.trimEnd('/'),
        folderName(artistOf(song).ifBlank {
            "Unknown artist"
        }),
        albumOf(song)?.let(::folderName)
    )
    return prefix + (folders + "${folderName(song.title)}.$extension").joinToString("/")
}

/**
 * [name] as a file or folder name on every file system: no separators or reserved characters, no trailing dots.
 */
private fun folderName(name: String) = name.replace(
    regex = UNSAFE_IN_NAME,
    replacement = "_"
).trim().trimEnd('.').ifEmpty {
    "_"
}

private val UNSAFE_IN_NAME = Regex("""[/\\:*?"<>|]""")
