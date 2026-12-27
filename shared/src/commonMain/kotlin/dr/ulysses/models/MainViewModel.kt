package dr.ulysses.models

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import dr.ulysses.Logger
import dr.ulysses.api.internal.LibraryClient
import dr.ulysses.api.internal.isRemote
import dr.ulysses.entities.*
import dr.ulysses.network.NetworkManager
import dr.ulysses.player.Player
import dr.ulysses.ui.views.AlbumRef
import dr.ulysses.ui.views.NoTagsException
import dr.ulysses.ui.views.forgetArtwork
import dr.ulysses.ui.views.onSongSave
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update

/**
 * The single source of the Main screen's state; it outlives navigation.
 */
object MainViewModel {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // Every new state counts as a change: Song.equals ignores artwork, so an artwork-only edit would be dropped
    var state: MainState by mutableStateOf(
        value = MainState(),
        policy = referentialEqualityPolicy()
    )
        private set

    /**
     * The titles of songs whose edits weren't saved, as their files couldn't be changed, until the user has seen them.
     */
    val notSaved: StateFlow<List<String>>
        field = MutableStateFlow(emptyList<String>())

    init {
        loadSongs()
        // Connecting and disconnecting switch between the server's library and this device's, also while the
        // window isn't drawn
        scope.launch {
            NetworkManager.isConnected.drop(1).collect {
                loadSongs()
                loadPlaylists()
            }
        }
    }

    /**
     * The connected server's library, otherwise this device's.
     */
    fun loadSongs() {
        scope.launch {
            state = state.copy(
                isLoadingSongs = true
            )
            val songs = SongRepository.getAllSongs()
            state = state.copy(
                allSongs = songs,
                isLoadingSongs = false
            )
        }
    }

    /**
     * Scans the music folder for new files, the connected server's when [onServer], then reloads.
     */
    fun scanLibrary(onServer: Boolean = isRemote) {
        scope.launch {
            if (onServer) {
                LibraryClient.scan()
            } else {
                withContext(Dispatchers.Default) {
                    LibraryScan.run()
                }
            }
            loadSongs()
        }
    }

    fun loadPlaylists() {
        // Only the first load shows the indicator: a reload swapping the list for it rebuilt the list and its covers
        scope.launch {
            // Read before copying: a copy taken before the wait would undo the songs loaded meanwhile
            val playlists = PlaylistRepository.getAllPlaylists()
            state = state.copy(
                currentPlaylists = playlists,
                isLoadingPlaylists = false
            )
        }
    }

    /**
     * The artwork of a listed song: from the connected server, otherwise from this device.
     */
    suspend fun artwork(path: String): ByteArray? = if (isRemote) {
        NetworkManager.remoteArtwork(path)
    } else {
        SongRepository.getArtwork(path)
    }

    /**
     * The cover of an album or artist: the first of [songs] that has one, as often only some files carry it.
     */
    suspend fun artwork(songs: List<Song>): ByteArray? = songs.firstNotNullOfOrNull {
        artwork(it.path)
    }

    suspend fun playlistSongs(name: String): List<Song> = PlaylistRepository.getPlaylistSongs(name)

    fun dismissNotSaved() {
        notSaved.value = emptyList()
    }

    /**
     * Saves the song's tags, marked sorted unless [sort] is false, and files a sorted song in <music folder>/Artist/
     * Album/Title like Organize folders; returns the song at its new path. Null when its file can't be changed, e.g.
     * without the user's permission: then nothing changes and [notSaved] names the song. [onThisDevice] saves to this
     * device's library also while connected to a server, as Sync does. With [wasAsked], the user was asked for many
     * songs at once and isn't asked again for one they refused.
     */
    suspend fun saveSong(
        song: Song,
        sort: Boolean = true,
        onThisDevice: Boolean = false,
        wasAsked: Boolean = false,
    ): Song? = withContext(Dispatchers.Default) {
        if (isRemote && !onThisDevice) {
            val saved = LibraryClient.saveSong(
                song = song,
                sort = sort
            )
            if (saved == null) {
                addNotSaved(song)
            }
            withContext(Dispatchers.Main) {
                forgetArtwork(song.path)
                saved?.let {
                    list(
                        song = it,
                        oldPath = song.path
                    )
                }
            }
            return@withContext saved
        }
        // The file first: when it can't be changed, the app must not show what the file doesn't have. A missing file
        // or one that takes no tags leaves only the library to keep the edit
        if (fileExists(song.path)) {
            allowChanges(
                paths = listOf(song.path),
                again = !wasAsked
            )
            onSongSave(song).onFailure {
                Logger.e(it) {
                    "Couldn't write the tags of ${song.path}"
                }
                if (it !is NoTagsException) {
                    addNotSaved(song)
                    return@withContext null
                }
            }
        }
        val sorted = if (sort) {
            song.copy(
                state = Song.State.Sorted
            )
        } else {
            song
        }
        SongRepository.upsert(sorted)
        withContext(Dispatchers.Main) {
            forgetArtwork(song.path)
        } // the cache is only touched on the UI thread
        val path = if (sorted.state == Song.State.Sorted) {
            fileSorted(sorted)
        } else {
            song.path
        }
        if (path == song.path) {
            // A moved file has told the player already
            withContext(Dispatchers.Main) {
                Player.onSongFileChanged(
                    song = sorted,
                    newPath = path
                )
            }
        }
        val saved = sorted.copy(
            path = path
        )
        // After many songs, the lists load again
        if (!wasAsked) {
            withContext(Dispatchers.Main) {
                list(
                    song = saved,
                    oldPath = song.path
                )
            }
        }
        saved
    }

    /**
     * Shows [song] in the lists in place of the one at [oldPath].
     */
    private fun list(
        song: Song,
        oldPath: String,
    ) {
        state = state.copy(
            allSongs = state.allSongs.map {
                if (it.path == oldPath) {
                    song.copy(
                        artwork = null
                    )
                } else {
                    it
                }
            }
        )
    }

    private fun addNotSaved(song: Song) = notSaved.update {
        it + song.title
    }

    fun openDetail(
        title: String,
        fromTab: Int,
    ) {
        state = state.copy(
            topBarText = title,
            previousTabIndex = fromTab,
            returningFromDetail = false
        )
    }

    fun closeDetail() {
        state = state.copy(
            topBarText = null,
            returningFromDetail = true
        )
    }

    fun setTopBarText(text: String?) {
        state = state.copy(
            topBarText = text
        )
    }

    fun setReturningFromDetail(returning: Boolean) {
        state = state.copy(
            returningFromDetail = returning
        )
    }

    fun setCurrentArtist(artist: String) {
        state = state.copy(
            currentArtist = artist
        )
    }

    fun setCurrentAlbum(album: AlbumRef) {
        state = state.copy(
            currentAlbum = album
        )
    }

    fun setCurrentPlaylist(playlist: Playlist) {
        state = state.copy(
            currentPlaylist = playlist
        )
    }

    fun setSelectedSong(song: Song?) {
        state = state.copy(
            selectedSong = song
        )
    }

    fun setPendingSaveJobs(jobs: List<Job>) {
        state = state.copy(
            pendingSaveJobs = jobs
        )
    }

    data class MainState(
        val allSongs: List<Song> = emptyList(),
        val selectedSong: Song? = null,
        val isLoadingSongs: Boolean = true,
        val currentArtist: String = "",
        val currentAlbum: AlbumRef = AlbumRef(
            title = "",
            artist = ""
        ),
        val currentPlaylist: Playlist = Playlist(),
        val currentPlaylists: List<Playlist> = emptyList(),
        val isLoadingPlaylists: Boolean = true,
        val topBarText: String? = null,
        val previousTabIndex: Int = 1, // Songs tab
        val returningFromDetail: Boolean = false,
        val pendingSaveJobs: List<Job> = emptyList(),
    )
}
