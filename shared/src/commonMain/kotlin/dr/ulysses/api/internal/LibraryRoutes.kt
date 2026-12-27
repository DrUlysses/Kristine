package dr.ulysses.api.internal

import dr.ulysses.entities.DuplicateGroup
import dr.ulysses.entities.Playlist
import dr.ulysses.entities.Song
import kotlinx.serialization.Serializable

/**
 * Kristine's library API: a connected client manages the server's library through these routes, which run the
 * same functions the server's own screens use. Requests and answers are JSON; long tasks go over [TASKS_ROUTE].
 */
internal object LibraryRoutes {
    const val SONGS = "/api/songs"
    const val SONGS_BY_NOT_STATE = "/api/songs/by-not-state"
    const val SONG_BY_PATH = "/api/songs/by-path"
    const val SONGS_SEARCH = "/api/songs/search"
    const val SONG_SAVE = "/api/songs/save"
    const val SONG_REMOVE = "/api/songs/remove"
    const val FINGERPRINT = "/api/songs/fingerprint"
    const val SAME_SOUND = "/api/songs/same-sound"
    const val RAW_FINGERPRINT = "/api/songs/raw-fingerprint"
    const val RHYTHM = "/api/songs/rhythm"
    const val BETTER_RHYTHM = "/api/songs/better-rhythm"
    const val SCAN = "/api/scan"

    const val PLAYLISTS = "/api/playlists"
    const val PLAYLIST_SONGS = "/api/playlists/songs"
    const val PLAYLIST_ARTWORK = "/api/playlists/artwork"
    const val PLAYLISTS_SEARCH = "/api/playlists/search"
    const val PLAYLIST_SAVE = "/api/playlists/save"
    const val PLAYLIST_DELETE = "/api/playlists/delete"

    const val ORGANIZE_PLAN = "/api/organize/plan"
    const val ORGANIZE = "/api/organize"
    const val DUPLICATES_RESOLVE = "/api/duplicates/resolve"

    const val SETTINGS = "/api/settings"
    const val SETTING_SAVE = "/api/settings/save"

    const val DEVICES = "/api/devices"
    const val DEVICE_REMOVE = "/api/devices/remove"

    const val TAGS_OF = "/api/tags/of"
    const val TAGS_ALL = "/api/tags/all"
    const val TAG_EDIT = "/api/tags/edit"

    const val AI_ASK = "/api/ai/ask"

    /**
     * The WebSocket for long tasks: [TaskCommand]s in, [TaskUpdate]s out.
     */
    const val TASKS_ROUTE = "/api/tasks"

    /**
     * The WebSocket for a web app's own downloads: one [YouTubeRequest] in, [YouTubeAnswer]s out.
     */
    const val YOUTUBE_ROUTE = "/api/youtube"
}

/**
 * A playlist to store in place of the one named [oldName], or as a new one when that's null.
 */
@Serializable
internal data class PlaylistSaveRequest(
    val playlist: Playlist,
    val oldName: String?,
)

@Serializable
internal data class SaveRequest(
    val song: Song,
    val sort: Boolean,
)

/**
 * Takes [song] out of the library, with its file when [deleteFile].
 */
@Serializable
internal data class RemoveRequest(
    val song: Song,
    val deleteFile: Boolean,
)

/**
 * The recordings of [group] to keep, by their index, since the server's copies are other objects.
 */
@Serializable
internal data class ResolveRequest(
    val group: DuplicateGroup,
    val keep: List<Int>,
)

/**
 * The user adds [word] to the song at [path], or removes it when not [add].
 */
@Serializable
data class TagEdit(
    val path: String,
    val word: String,
    val add: Boolean,
)

/**
 * A question for the server's AI model, from a client without one of its own.
 */
@Serializable
internal data class AskRequest(
    val system: String,
    val prompt: String,
    val asJson: Boolean,
)
