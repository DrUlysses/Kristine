package dr.ulysses.entities

import dr.ulysses.api.external.LanguageModel
import dr.ulysses.entities.PlaylistMaker.MIN_SONGS
import kotlinx.serialization.Serializable

/**
 * A playlist described by tag words: songs with more [wanted] words come first, a song with an [avoided] word is
 * left out, and a song by one of [artists] counts as one more match. Songs with an [unlikely] word only fill up what
 * is left.
 */
@Serializable
data class PlaylistIdea(
    val name: String,
    val wanted: List<String> = emptyList(),
    val avoided: List<String> = emptyList(),
    val unlikely: List<String> = emptyList(),
    val artists: List<String> = emptyList(),
)

/**
 * Playlists from a request in plain text and ideas for the library: the model only picks tag words from the library's
 * own, the songs are picked here, so a playlist holds library songs only.
 */
object PlaylistMaker {
    // The last ideas and the words they were made from: opening the list again must not ask the model again
    private var lastIdeas: Pair<Map<String, Int>, List<PlaylistIdea>>? = null

    @Serializable
    private class Ideas(
        val ideas: List<PlaylistIdea>,
    )

    /**
     * The AI server's reading of [request], or without its answer this device's own; null when neither can.
     */
    suspend fun idea(request: String): PlaylistIdea? {
        val vocabulary = vocabulary()
        val artists = SongRepository.getAllSongs().map {
            it.artist
        }.distinct()
        return LanguageModel.askJson<PlaylistIdea>(
            system = "You build music playlists from a library. Read the user's request and answer as " +
                    "{\"name\": \"<short playlist name in the request's language>\", \"wanted\": [<1-5 tags>], " +
                    "\"avoided\": [<0-3 tags>], \"artists\": [<artists the request names>]}. " +
                    "Take tags only from the library's tags and artists only from its artists.",
            prompt = "Library tags (word: songs): ${vocabulary.entries.joinToString { "${it.key}: ${it.value}" }}\n" +
                    "Library artists: ${artists.joinToString()}\n" +
                    "Request: $request"
        )?.withKnownTags(vocabulary)?.let {
            it.copy(
                name = it.name.trim().ifEmpty {
                    request.trim()
                },
                // The model also names artists the request doesn't; those would pull in all their songs
                artists = artists.filter { artist ->
                    it.artists.any { named ->
                        named.equals(
                            other = artist,
                            ignoreCase = true
                        )
                    } && request.contains(
                        other = artist,
                        ignoreCase = true
                    )
                }
            )
        } ?: RequestReader.idea(
            request = request,
            vocabulary = vocabulary.keys,
            artists = artists
        )
    }

    /**
     * A few playlists the library's tags make, each with at least [MIN_SONGS] songs; empty when the model doesn't
     * answer.
     */
    suspend fun ideas(): List<PlaylistIdea> {
        val vocabulary = vocabulary()
        if (vocabulary.isEmpty()) {
            return emptyList()
        }
        lastIdeas?.takeIf {
            it.first == vocabulary
        }?.let {
            return it.second
        }
        val ideas = LanguageModel.askJson<Ideas>(
            system = "You suggest music playlists for a library from its tags. Answer as {\"ideas\": [{\"name\": " +
                    "\"<short catchy English name>\", \"wanted\": [<1-3 tags>], \"avoided\": [<0-2 tags>]}]} with " +
                    "4 to 6 different ideas. Take tags only from the list.",
            prompt = "Library tags (word: songs): ${vocabulary.entries.joinToString { "${it.key}: ${it.value}" }}"
        )?.ideas.orEmpty()
        return ideas.map {
            it.withKnownTags(vocabulary).copy(
                artists = emptyList()
            )
        }.distinct().filter {
            it.name.isNotBlank() && songs(
                idea = it,
                size = null
            ).size >= MIN_SONGS
        }.also {
            if (it.isNotEmpty()) {
                lastIdeas = vocabulary to it
            }
        }
    }

    /**
     * The library's available songs matching [idea], best first and shuffled among equals; all of them when [size] is
     * null.
     */
    suspend fun songs(
        idea: PlaylistIdea,
        size: Int?,
    ): List<Song> {
        val tags = TagRepository.all().mapValues { (_, words) ->
            words.filterNot {
                it.isRemoved
            }.map {
                it.word
            }
        }
        val matches = SongRepository.getAllSongs().filter {
            it.state != Song.State.NotDownloaded
        }.map { song ->
            val words = tags[song.path].orEmpty()
            val score = if (idea.avoided.any(words::contains)) {
                0
            } else {
                idea.wanted.count(words::contains) + idea.artists.count {
                    it == song.artist
                }
            }
            song to score
        }.filter {
            it.second > 0
        }.shuffled().sortedByDescending {
            it.second
        }.map {
            it.first
        }
        val (likely, others) = matches.partition {
            tags[it.path].orEmpty().none(idea.unlikely::contains)
        }
        return if (size == null) {
            likely.ifEmpty {
                others
            }
        } else {
            (likely + others.sortedBy {
                tags[it.path].orEmpty().count(idea.unlikely::contains)
            }).take(size)
        }
    }

    // The model also writes "Female vocals" for female-vocals
    private fun PlaylistIdea.withKnownTags(vocabulary: Map<String, Int>): PlaylistIdea {
        fun known(words: List<String>) = words.mapNotNull(::tagWord).filter(vocabulary::containsKey).distinct()
        return copy(
            wanted = known(wanted),
            avoided = known(avoided)
        )
    }

    /**
     * Each of the library's tag words with the number of songs it describes; the user's removed words don't count.
     */
    suspend fun vocabulary(): Map<String, Int> = TagRepository.all().values.flatten().filterNot {
        it.isRemoved
    }.groupingBy {
        it.word
    }.eachCount()

    private const val MIN_SONGS = 5
}
