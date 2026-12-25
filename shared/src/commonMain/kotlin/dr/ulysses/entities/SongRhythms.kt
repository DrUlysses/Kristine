package dr.ulysses.entities

import dr.ulysses.api.external.betterRhythm
import dr.ulysses.api.external.rhythm

/**
 * What the hidden game follows in this device's songs: a quick guess at once, and better beats that are kept in the
 * library, so each song is calculated only once.
 */
// shortcut: kept by path, as the fingerprints are; clear the column if a file is replaced under the same path
object SongRhythms {
    /**
     * The kept beats of the song at [path], else a guess.
     */
    suspend fun of(path: String): Rhythm? = SongRepository.rhythm(path)?.takeIf(::isSure) ?: rhythm(path)

    /**
     * The better beats of the song at [path], calculated first when none are kept; null when there are none to get.
     */
    suspend fun better(path: String): Rhythm? {
        val kept = SongRepository.rhythm(path) ?: betterRhythm(path)?.also {
            // Also when it found none, so the next game doesn't look again
            SongRepository.saveRhythm(
                path = path,
                rhythm = it
            )
        }
        return kept?.takeIf(::isSure)
    }

    private fun isSure(rhythm: Rhythm) = rhythm.bars.isNotEmpty()
}
