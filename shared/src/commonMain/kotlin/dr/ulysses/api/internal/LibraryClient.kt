package dr.ulysses.api.internal

import dr.ulysses.Logger
import dr.ulysses.api.external.AudioFingerprint
import dr.ulysses.entities.*
import dr.ulysses.network.ApprovedDevice
import dr.ulysses.network.NetworkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * Whether the library functions work on the connected server's library instead of this device's.
 */
// shortcut: a device that serves clients while connected to another server passes their calls on to that server;
// fine while the headless server never connects anywhere
internal val isRemote
    get() = NetworkManager.isConnected.value

/**
 * The connected server's [LibraryRoutes], one call each.
 */
internal object LibraryClient {
    suspend fun allSongs(): List<Song> = call(
        route = LibraryRoutes.SONGS,
        body = Unit,
        fallback = emptyList()
    )

    suspend fun songsByNotState(state: Song.State): List<Song> = call(
        route = LibraryRoutes.SONGS_BY_NOT_STATE,
        body = state,
        fallback = emptyList()
    )

    suspend fun songByPath(path: String): Song? = call(
        route = LibraryRoutes.SONG_BY_PATH,
        body = path,
        fallback = null
    )

    /**
     * Whether the server took the song out of its library; false also when it couldn't be reached.
     */
    suspend fun removeSong(request: RemoveRequest): Boolean = call(
        route = LibraryRoutes.SONG_REMOVE,
        body = request,
        fallback = false
    )

    suspend fun searchSongs(query: String): List<Song> = call(
        route = LibraryRoutes.SONGS_SEARCH,
        body = query,
        fallback = emptyList()
    )

    /**
     * Null when the server didn't save it, e.g. because it couldn't be reached.
     */
    suspend fun saveSong(
        song: Song,
        sort: Boolean,
    ): Song? = call(
        route = LibraryRoutes.SONG_SAVE,
        body = SaveRequest(
            song = song,
            sort = sort
        ),
        fallback = null
    )

    suspend fun fingerprint(path: String): AudioFingerprint? = call(
        route = LibraryRoutes.FINGERPRINT,
        body = path,
        fallback = null
    )

    /**
     * The server's stored print of its song at [path], computed there first when it has none.
     */
    suspend fun rawFingerprint(path: String): IntArray? = call(
        route = LibraryRoutes.RAW_FINGERPRINT,
        body = path,
        fallback = null
    )

    /**
     * The rhythm of the server's song at [path].
     */
    suspend fun rhythm(path: String): Rhythm? = call(
        route = LibraryRoutes.RHYTHM,
        body = path,
        fallback = null
    )

    /**
     * As [rhythm], but the server may calculate it for a while; null when it can't.
     */
    suspend fun betterRhythm(path: String): Rhythm? = call(
        route = LibraryRoutes.BETTER_RHYTHM,
        body = path,
        fallback = null,
        timeout = 3.minutes
    )

    /**
     * The server's sorted song that sounds like each print, or null.
     */
    suspend fun sameSound(prints: List<IntArray>): List<Song?> = call(
        route = LibraryRoutes.SAME_SOUND,
        body = prints,
        fallback = prints.map {
            null
        }
    )

    suspend fun scan(): Unit = call(
        route = LibraryRoutes.SCAN,
        body = Unit,
        fallback = Unit
    )

    suspend fun playlists(): List<Playlist> = call(
        route = LibraryRoutes.PLAYLISTS,
        body = Unit,
        fallback = emptyList()
    )

    suspend fun playlistSongs(name: String): List<Song> = call(
        route = LibraryRoutes.PLAYLIST_SONGS,
        body = name,
        fallback = emptyList()
    )

    suspend fun playlistArtwork(name: String): ByteArray? = call(
        route = LibraryRoutes.PLAYLIST_ARTWORK,
        body = name,
        fallback = null
    )

    suspend fun searchPlaylists(query: String): List<Playlist> = call(
        route = LibraryRoutes.PLAYLISTS_SEARCH,
        body = query,
        fallback = emptyList()
    )

    /**
     * Throws when the server didn't save it, e.g. because it has another playlist of that name.
     */
    suspend fun savePlaylist(request: PlaylistSaveRequest): Unit = request(
        route = LibraryRoutes.PLAYLIST_SAVE,
        body = request
    )

    suspend fun deletePlaylist(name: String): Unit = call(
        route = LibraryRoutes.PLAYLIST_DELETE,
        body = name,
        fallback = Unit
    )

    suspend fun organizePlan(): OrganizePlan? = call(
        route = LibraryRoutes.ORGANIZE_PLAN,
        body = Unit,
        fallback = null
    )

    /**
     * The server does its own plan's moves of these songs; returns the moves that failed.
     */
    suspend fun organize(moves: List<Move>): List<Move> = call(
        route = LibraryRoutes.ORGANIZE,
        body = moves.map {
            it.song.path
        },
        fallback = moves
    )

    suspend fun resolveDuplicates(
        group: DuplicateGroup,
        keep: List<Recording>,
    ): List<Song> = call(
        route = LibraryRoutes.DUPLICATES_RESOLVE,
        body = ResolveRequest(
            group = group,
            keep = keep.map {
                group.recordings.indexOf(it)
            }
        ),
        fallback = group.songs
    )

    suspend fun settings(): List<Setting> = call(
        route = LibraryRoutes.SETTINGS,
        body = Unit,
        fallback = emptyList()
    )

    suspend fun saveSetting(setting: Setting): Unit = call(
        route = LibraryRoutes.SETTING_SAVE,
        body = setting,
        fallback = Unit
    )

    /**
     * Null when the server is too old to approve devices.
     */
    suspend fun devices(): List<ApprovedDevice>? = call(
        route = LibraryRoutes.DEVICES,
        body = Unit,
        fallback = null
    )

    suspend fun removeDevice(id: String): Unit = call(
        route = LibraryRoutes.DEVICE_REMOVE,
        body = id,
        fallback = Unit
    )

    suspend fun tagsOf(path: String): List<SongTag> = call(
        route = LibraryRoutes.TAGS_OF,
        body = path,
        fallback = emptyList()
    )

    suspend fun allTags(): Map<String, List<SongTag>> = call(
        route = LibraryRoutes.TAGS_ALL,
        body = Unit,
        fallback = emptyMap()
    )

    suspend fun editTag(edit: TagEdit): Unit = call(
        route = LibraryRoutes.TAG_EDIT,
        body = edit,
        fallback = Unit
    )

    /**
     * The server's model's answer; null when the server has none or can't reach it.
     */
    suspend fun ask(request: AskRequest): String? = try {
        withContext(Dispatchers.Default) {
            Json.decodeFromString<String?>(
                NetworkManager.callLibrary(
                    route = LibraryRoutes.AI_ASK,
                    body = Json.encodeToString(request),
                    // A long answer from a 9B model takes minutes
                    timeout = 5.minutes
                )
            )
        }
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        Logger.w(e) {
            "The server's AI couldn't answer"
        }
        null
    }

    /**
     * [fallback] when the call fails, e.g. because the connection dropped: nothing found, nothing done.
     */
    private suspend inline fun <reified B, reified T> call(
        route: String,
        body: B,
        fallback: T,
        timeout: Duration? = null,
    ): T = try {
        request(
            route = route,
            body = body,
            timeout = timeout
        )
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        Logger.e(e) {
            "Library call $route failed"
        }
        fallback
    }

    /**
     * One call of [route]; throws when it fails, for callers that must tell a failure from an empty answer.
     */
    suspend inline fun <reified B, reified T> request(
        route: String,
        body: B,
        timeout: Duration? = null,
    ): T = withContext(Dispatchers.Default) {
        // Off the UI thread: a whole library is a large answer to read and decode
        Json.decodeFromString(
            NetworkManager.callLibrary(
                route = route,
                body = Json.encodeToString(body),
                timeout = timeout
            )
        )
    }
}
