package dr.ulysses.player

import dr.ulysses.entities.Song
import dr.ulysses.entities.SongRepository
import dr.ulysses.entities.TagRepository
import kotlin.math.ln

/**
 * Picks the songs radio plays next: each like the song before it by their tags, so the station drifts the way a DJ
 * chains songs.
 */
internal object Radio {
    /**
     * [count] songs to follow [after], each picked after the one before it; songs whose paths are in [avoid] (the
     * recently queued) only when nothing else is left.
     */
    suspend fun next(
        after: Song,
        avoid: Set<String>,
        count: Int,
    ): List<Song> {
        val words = TagRepository.all().mapValues { [_, tags] ->
            tags.filterNot {
                it.isRemoved
            }.map {
                it.word
            }.toSet()
        }
        val library = SongRepository.getAllSongs().filter {
            it.state != Song.State.NotDownloaded
        }
        // A word few songs share says more about a song than one most of them have
        val weights = words.values.flatten().groupingBy {
            it
        }.eachCount().mapValues {
            ln(library.size.toDouble() / it.value)
        }
        val picked = mutableListOf<Song>()
        var previous = after
        repeat(count) {
            val taken = buildSet {
                addAll(avoid)
                picked.mapTo(this) {
                    it.path
                }
                add(previous.path)
            }
            val fresh = library.filter {
                it.path !in taken
            }.ifEmpty {
                library.filter {
                    it.path != previous.path
                }
            }
            val pick = pick(
                after = previous,
                candidates = fresh,
                words = words,
                weights = weights
            ) ?: return picked
            picked += pick
            previous = pick
        }
        return picked
    }

    // One of the likest songs, a different artist when one fits; the artist's songs, then any, for an untagged song
    private fun pick(
        after: Song,
        candidates: List<Song>,
        words: Map<String, Set<String>>,
        weights: Map<String, Double>,
    ): Song? {
        val own = words[after.path].orEmpty()
        val others = candidates.filter {
            it.artist != after.artist
        }.ifEmpty {
            candidates
        }
        val likest = others.map { song ->
            song to words[song.path].orEmpty().intersect(own).sumOf {
                weights[it] ?: 0.0
            }
        }.filter {
            it.second > 0
        }.sortedByDescending {
            it.second
        }.take(LIKEST)
        if (likest.isNotEmpty()) {
            return likest.random().first
        }
        return candidates.filter {
            it.artist == after.artist
        }.randomOrNull() ?: candidates.randomOrNull()
    }

    private const val LIKEST = 10
}
