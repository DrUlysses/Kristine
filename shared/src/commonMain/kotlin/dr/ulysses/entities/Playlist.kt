package dr.ulysses.entities

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dr.ulysses.api.internal.LibraryClient
import dr.ulysses.api.internal.PlaylistSaveRequest
import dr.ulysses.api.internal.isRemote
import dr.ulysses.database.SharedDatabase
import dr.ulysses.entities.base.Searchable
import kotlinx.serialization.Serializable
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import kotlin.math.abs
import kotlin.time.Clock
import kotlin.time.Instant
import dr.ulysses.database.Playlist as PlaylistRow

@Serializable
data class Playlist(
    val name: String = "Unnamed",
    val songs: List<Song> = emptyList(),
    val artwork: ByteArray? = null,
    val duration: Int? = null,
    val state: State = State(),
    val createdAt: Instant = Clock.System.now(),
    val updatedAt: Instant = Clock.System.now(),
) : Searchable {
    @Serializable
    data class State(
        val state: StateName = StateName.Stopped,
        val position: Int = 0,
    ) {
        enum class StateName {
            Playing,
            PlayingShuffled,
            Paused,
            PausedShuffled,
            Stopped,
            StoppedShuffled
        }

        override fun toString() = "$state $position"

        companion object {
            fun fromString(value: String?) = State(
                state = StateName.valueOf(value?.split(" ")?.firstOrNull() ?: StateName.Stopped.name),
                position = value?.split(" ")?.lastOrNull()?.toInt() ?: 0
            )
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) {
            return true
        }
        if (other == null || this::class != other::class) {
            return false
        }

        other as Playlist

        if (name != other.name) {
            return false
        }
        if (songs != other.songs) {
            return false
        }

        return true
    }

    override fun hashCode(): Int {
        var result = name.hashCode()
        result = 31 * result + songs.hashCode()
        return result
    }
}

object PlaylistRepository : KoinComponent {
    private val sharedDatabase: SharedDatabase by inject()

    /**
     * Stores [playlist] with its songs in their order, in place of the playlist named [oldName], or as a new one when
     * that's null. Fails, changing nothing, when another playlist has the name. [onThisDevice] saves here also while
     * connected to a server, as Sync does.
     */
    suspend fun save(
        playlist: Playlist,
        oldName: String?,
        onThisDevice: Boolean = false,
    ) {
        if (isRemote && !onThisDevice) {
            LibraryClient.savePlaylist(
                PlaylistSaveRequest(
                    playlist = playlist,
                    oldName = oldName
                )
            )
            return
        }
        sharedDatabase { appDatabase ->
            appDatabase.playlistQueries.transaction {
                if (oldName != null) {
                    appDatabase.playlistSongQueries.deleteByPlaylist(oldName)
                    appDatabase.playlistQueries.deleteByName(oldName)
                }
                appDatabase.playlistQueries.insert(
                    name = playlist.name,
                    artwork = playlist.artwork,
                    state = playlist.state.toString(),
                    created_at = playlist.createdAt.toString(),
                    updated_at = Clock.System.now().toString(),
                )
                playlist.songs.forEachIndexed { index, song ->
                    appDatabase.playlistSongQueries.insert(
                        playlist_name = playlist.name,
                        song_path = song.path,
                        position = index.toLong(),
                    )
                }
            }
        }
    }

    suspend fun delete(name: String) {
        if (isRemote) {
            LibraryClient.deletePlaylist(name)
            return
        }
        sharedDatabase { appDatabase ->
            appDatabase.playlistQueries.transaction {
                appDatabase.playlistSongQueries.deleteByPlaylist(name)
                appDatabase.playlistQueries.deleteByName(name)
            }
        }
    }

    /**
     * The playlists without their songs; [onThisDevice] reads this device's also while connected to a server.
     */
    suspend fun getAllPlaylists(onThisDevice: Boolean = false): List<Playlist> {
        if (isRemote && !onThisDevice) {
            return LibraryClient.playlists()
        }
        return sharedDatabase { appDatabase ->
            appDatabase.playlistQueries.selectAll().awaitAsList().map {
                it.toPlaylist()
            }
        }
    }

    suspend fun getPlaylistSongs(
        playlistName: String,
        onThisDevice: Boolean = false,
    ): List<Song> {
        if (isRemote && !onThisDevice) {
            return LibraryClient.playlistSongs(playlistName)
        }
        return sharedDatabase { appDatabase ->
            appDatabase.playlistSongQueries.selectSongsByPlaylist(
                playlist_name = playlistName,
                mapper = SongRepository::listedSong
            ).awaitAsList()
        }
    }

    suspend fun getArtwork(playlistName: String): ByteArray? {
        if (isRemote) {
            return LibraryClient.playlistArtwork(playlistName)
        }
        return sharedDatabase { appDatabase ->
            appDatabase.playlistQueries.selectArtworkByName(playlistName).awaitAsOneOrNull()?.artwork
        }
    }

    /**
     * The playlists that match [input] by name or by a song's path.
     */
    suspend fun search(input: String): List<Playlist> {
        val query = input.trim()
        if (isRemote) {
            return LibraryClient.searchPlaylists(query)
        }
        return sharedDatabase { appDatabase ->
            val withSong = appDatabase.playlistSongQueries.selectNamesAndPaths().awaitAsList().filter {
                it.song_path.containsText(query)
            }.map {
                it.playlist_name
            }.toSet()
            appDatabase.playlistQueries.selectAll().awaitAsList().filter {
                it.name in withSong || it.name.containsText(query)
            }.map {
                it.toPlaylist()
            }
        }
    }

    // Without its songs, which are read when it's opened
    private fun PlaylistRow.toPlaylist() = Playlist(
        name = name,
        artwork = artwork,
        state = Playlist.State.fromString(state),
        createdAt = Instant.parse(created_at),
        updatedAt = Instant.parse(updated_at),
    )
}

/**
 * The same list with the element at [from] taken out and put in at [to].
 */
fun <T> List<T>.moved(
    from: Int,
    to: Int,
): List<T> = toMutableList().apply {
    add(
        index = to,
        element = removeAt(from)
    )
}

/**
 * Where the song at [path] is in this queue: the copy closest to [index], as the queue may have changed since it was
 * shown; null when it's gone.
 */
internal fun List<Song>.closestCopy(
    path: String,
    index: Int,
): Int? = indices.filter {
    this[it].path == path
}.minByOrNull {
    abs(it - index)
}
