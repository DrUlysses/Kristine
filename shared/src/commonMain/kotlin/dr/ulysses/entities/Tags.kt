package dr.ulysses.entities

import app.cash.sqldelight.async.coroutines.awaitAsList
import dr.ulysses.api.internal.LibraryClient
import dr.ulysses.api.internal.TagEdit
import dr.ulysses.api.internal.isRemote
import dr.ulysses.database.SharedDatabase
import kotlinx.serialization.Serializable
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * A word describing a song, in English: "melancholic", "post-punk", "rainy-evening".
 *
 * @param isUser Added or removed by the user, so tagging again leaves it as it is
 * @param isRemoved Removed by the user: not shown, and never added again
 */
@Serializable
data class SongTag(
    val word: String,
    val isUser: Boolean,
    val isRemoved: Boolean,
)

/**
 * The library's tags: this device's, or the server's while connected.
 */
object TagRepository : KoinComponent {
    private val sharedDatabase: SharedDatabase by inject()

    suspend fun of(path: String): List<SongTag> = if (isRemote) {
        LibraryClient.tagsOf(path)
    } else {
        ownOf(path)
    }

    suspend fun ownOf(path: String): List<SongTag> = sharedDatabase { db ->
        db.songTagQueries.selectBySong(path).awaitAsList().map {
            SongTag(
                word = it.word,
                isUser = it.source == USER,
                isRemoved = it.removed != 0L
            )
        }
    }

    /**
     * Every song's tags, by its path.
     */
    suspend fun all(): Map<String, List<SongTag>> = if (isRemote) {
        LibraryClient.allTags()
    } else {
        ownAll()
    }

    suspend fun ownAll(): Map<String, List<SongTag>> = sharedDatabase { db ->
        db.songTagQueries.selectAll().awaitAsList().groupBy(
            keySelector = {
                it.song_path
            },
            valueTransform = {
                SongTag(
                    word = it.word,
                    isUser = it.source == USER,
                    isRemoved = it.removed != 0L
                )
            }
        )
    }

    /**
     * The user adds [TagEdit.word] to the song or removes it.
     */
    suspend fun edit(edit: TagEdit) {
        if (isRemote) {
            LibraryClient.editTag(edit)
        } else {
            ownEdit(edit)
        }
    }

    suspend fun ownEdit(edit: TagEdit) = sharedDatabase { db ->
        db.songTagQueries.upsertUser(
            song_path = edit.path,
            word = tagWord(edit.word) ?: return@sharedDatabase,
            removed = if (edit.add) {
                0
            } else {
                1
            }
        )
    }

    /**
     * Stores the model's words for a song of this device; the user's own words stay as they are.
     */
    suspend fun addAi(
        path: String,
        words: List<String>,
    ) = sharedDatabase { db ->
        db.songTagQueries.transaction {
            words.forEach {
                db.songTagQueries.insertAi(
                    song_path = path,
                    word = it
                )
            }
        }
    }

    /**
     * This device's sorted songs the AI hasn't tagged yet; the user's own words don't count, removed ones do.
     */
    suspend fun untagged(): List<Song> = sharedDatabase { db ->
        db.songTagQueries.untaggedSorted().awaitAsList().map {
            Song(
                path = it.path,
                title = it.title,
                artist = it.artist,
                album = it.album,
                state = Song.State.Sorted
            )
        }
    }

    /**
     * This device's most used words, so new tags reuse them instead of near-synonyms.
     */
    suspend fun vocabulary(limit: Int): List<String> = sharedDatabase { db ->
        db.songTagQueries.wordCounts(limit.toLong()).awaitAsList().map {
            it.word
        }
    }

    private const val USER = "user"
}

/**
 * [word] as a tag: lowercase English letters and digits, words joined by "-"; null when nothing is left.
 */
fun tagWord(word: String): String? = word.lowercase()
    .removePrefix("#")
    .trim()
    .replace(
        regex = SEPARATORS,
        replacement = "-"
    ).replace(
        regex = NOT_TAG,
        replacement = ""
    ).trim('-')
    .takeIf {
        it.length in 2..MAX_TAG_LENGTH
    }

private val SEPARATORS = Regex("""[\s_/]+""")
private val NOT_TAG = Regex("""[^a-z0-9-]""")
private const val MAX_TAG_LENGTH = 30
