package dr.ulysses.entities

import dr.ulysses.Logger
import dr.ulysses.api.external.LanguageModel
import dr.ulysses.api.external.MetadataCandidate
import dr.ulysses.api.external.MetadataSearch
import dr.ulysses.api.external.MetadataSearch.guesses
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlin.math.abs

/**
 * Finds songs the shops' catalogs don't know well enough: guesses artist and title, with the AI server when one is
 * set, searches MusicBrainz and Discogs for the album, then listens to the finds on YouTube and compares their sound
 * with the file's.
 */
internal object RareSongs {
    // Each guess asks MusicBrainz, once a second at most
    private const val MAX_GUESSES = 5

    // Each candidate searches YouTube once
    private const val MAX_CANDIDATES = 3

    // Each video is downloaded whole
    private const val MAX_VIDEOS = 3

    // Scores apart by less say too little to choose by
    private const val CLOSE_SCORES = 0.15

    /**
     * The best match for [song], with a [MetadataCandidate.soundMatch] only when a video of it sounds the same; null
     * when nothing with its name and length has an album. [known] are the catalogs' answers so far.
     */
    suspend fun find(
        song: Song,
        known: List<MetadataCandidate>,
    ): MetadataCandidate? {
        val guesses = (modelGuesses(song) + song.guesses()).filter {
            it.title.isNotBlank() && it.artist.isNotBlank()
        }.distinctBy {
            MetadataSearch.normalize(withoutBrackets(it.title)) to MetadataSearch.normalize(it.artist)
        }.take(MAX_GUESSES)
        // MusicBrainz and Discogs first: of equal ones, theirs is never a compilation
        val found = guesses.flatMap {
            search(
                guess = it,
                song = song
            )
        } + known.map {
            // AcoustID's word wasn't enough: only the comparison below counts as the same sound
            it.copy(
                soundMatch = null
            )
        }
        val candidates = found.asSequence().map {
            MetadataSearch.withAlbum(
                candidate = it,
                others = found
            )
        }.filter { candidate ->
            fits(
                song = song,
                candidate = candidate
            ) && guesses.any {
                isLike(
                    candidate = candidate,
                    guess = it
                )
            }
        }.map {
            it.copy(
                score = MetadataSearch.score(
                    candidate = it,
                    guesses = guesses,
                    song = song
                )
            )
        }.sortedByDescending {
            it.score
        }.map(MetadataSearch::withPlainNames).distinctBy { (val title, val artist) ->
            MetadataSearch.normalize(title) to MetadataSearch.normalize(artist)
        }.take(MAX_CANDIDATES).toList()
        return sameSound(
            song = song,
            candidates = candidates
        ) ?: pick(
            song = song,
            candidates = candidates
        )
    }

    /**
     * What the AI server makes of the file's names; empty without one.
     */
    private suspend fun modelGuesses(song: Song): List<MetadataSearch.Guess> = LanguageModel.askJson<Guesses>(
        system = "You identify songs from file names and tags. The names may be a YouTube channel and video title, " +
                "transliterated from another script, misspelled, swapped, or full of noise like years and " +
                "\"official video\". Give the likeliest performer (not the composer) and title, spelled right and " +
                "in full: a surname alone becomes the full name, a transliterated Russian name is given once in " +
                "Cyrillic and once in English. At most 3 guesses, the best first, as " +
                """{"guesses": [{"artist": "...", "title": "..."}]}. Guess also when unsure; give none only when """ +
                "the names hold no real words, like \"track 07\".",
        prompt = describe(song)
    )?.guesses.orEmpty()

    // "Title (1917)" is the same search as "Title"
    private fun withoutBrackets(title: String) = title.substringBefore(" (").substringBefore(" [")

    private fun describe(song: Song) = """
        File: ${song.fileName}
        Folder: ${song.path.substringBeforeLast('/').substringAfterLast('/')}
        Title tag: ${song.title}
        Artist tag: ${song.artist}
        Album tag: ${song.album.orEmpty()}
    """.trimIndent()

    private suspend fun search(
        guess: MetadataSearch.Guess,
        song: Song,
    ): List<MetadataCandidate> = listOf<suspend () -> List<MetadataCandidate>>(
        {
            MetadataSearch.musicBrainz(
                guess = guess,
                duration = song.duration
            )
        },
        {
            MetadataSearch.discogs(guess)
        }
    ).flatMap { lookup ->
        runCatching {
            lookup()
        }.onFailure {
            currentCoroutineContext().ensureActive()
            Logger.w(it) {
                "Looking further for ${song.path} failed"
            }
        }.getOrDefault(emptyList())
    }

    /**
     * About as long as [song], the same version, and with an album and an artist to file it under.
     */
    private fun fits(
        song: Song,
        candidate: MetadataCandidate,
    ) = isSameLength(
        a = song.duration,
        b = candidate.durationSeconds
    ) && AutoSort.isSameVersion(
        song = song,
        match = candidate
    ) && (AutoSort.albumToKeep(song) ?: candidate.album) != null &&
            // MusicBrainz writes "[unknown]" or "[no artist]" when it has none
            !candidate.artist.startsWith('[')

    private fun isLike(
        candidate: MetadataCandidate,
        guess: MetadataSearch.Guess,
    ) = MetadataSearch.similarity(
        a = MetadataSearch.clean(candidate.title),
        b = MetadataSearch.clean(guess.title)
    ) >= MetadataSearch.MIN_TITLE_SIMILARITY && MetadataSearch.similarity(
        a = candidate.artist,
        b = guess.artist
    ) >= MetadataSearch.MIN_TITLE_SIMILARITY && isSameNumber(
        a = numbers(candidate.title),
        b = numbers(guess.title)
    )

    // "Nocturne No. 1" isn't "Nocturne No. 2", but may be "Nocturne"
    private fun isSameNumber(
        a: Set<String>,
        b: Set<String>,
    ) = a.isEmpty() || b.isEmpty() || a == b

    private fun numbers(title: String) = MetadataSearch.tokens(withoutBrackets(title)).filterTo(HashSet()) {
        it.all(Char::isDigit)
    }

    private fun isSameLength(
        a: Int?,
        b: Int?,
    ) = (lengthGap(
        a = a,
        b = b
    ) ?: 0) <= MetadataSearch.MAX_SAME_LENGTH_GAP

    /**
     * Null when a length isn't known.
     */
    private fun lengthGap(
        a: Int?,
        b: Int?,
    ) = if (a == null || b == null || a == 0) {
        null
    } else {
        abs(a - b)
    }

    /**
     * The first of [candidates] with a video that names it and sounds like [song].
     */
    private suspend fun sameSound(
        song: Song,
        candidates: List<MetadataCandidate>,
    ): MetadataCandidate? {
        if (!canDownloadSongs.value || candidates.isEmpty()) {
            return null
        }
        // Null for files that can't be decoded, like WMA on Android
        val print = SongFingerprints.of(song.path) ?: return null
        val heard = HashMap<String, Double>()
        // A file from YouTube is often still named after its video
        val named = searchYouTube(MetadataSearch.clean(song.fileName))
        candidates.forEach { candidate ->
            val sound = videosOf(
                song = song,
                candidate = candidate,
                named = named
            ).firstNotNullOfOrNull { video ->
                heard.getOrPut(video.url) {
                    likeness(
                        print = print,
                        video = video
                    )
                }.takeIf {
                    it >= SAME_RECORDING
                }
            }
            if (sound != null) {
                return candidate.copy(
                    soundMatch = sound
                )
            }
        }
        return null
    }

    /**
     * The videos, of [named] and a search, that name [candidate]'s artist and title and last as long as [song]: a
     * search for a cover also finds the original, whose sound would confirm the wrong artist. An old record has
     * several transfers and only the file's own sounds the same: first the video the file seems named after, then the
     * closest.
     */
    private suspend fun videosOf(
        song: Song,
        candidate: MetadataCandidate,
        named: List<YouTubeVideo>,
    ): List<YouTubeVideo> {
        val artist = MetadataSearch.tokens(candidate.artist.substringBefore(','))
        val title = MetadataSearch.tokens(MetadataSearch.clean(candidate.title))
        return (named + searchYouTube("${candidate.artist} ${candidate.title}")).distinctBy {
            it.url
        }.filter { video ->
            val name = MetadataSearch.tokens(video.name)
            // More than half of the artist's words: "Jazz Band" alone is in many names
            name.containsAll(title) && artist.count {
                it in name
            } * 2 > artist.size && isSameLength(
                a = song.duration,
                b = video.duration
            )
        }.sortedWith(
            compareBy(
                {
                    -MetadataSearch.similarity(
                        a = it.name,
                        b = song.fileName
                    )
                },
                {
                    lengthGap(
                        a = song.duration,
                        b = it.duration
                    ) ?: Int.MAX_VALUE
                }
            )
        ).take(MAX_VIDEOS)
    }

    private suspend fun searchYouTube(query: String): List<YouTubeVideo> = runCatching {
        youTubeVideos("ytsearch10:$query")
    }.onFailure {
        currentCoroutineContext().ensureActive()
        Logger.w(it) {
            "Searching YouTube for $query failed"
        }
    }.getOrDefault(emptyList())

    private suspend fun likeness(
        print: IntArray,
        video: YouTubeVideo,
    ): Double = runCatching {
        youTubeFingerprint(video.url)
    }.onFailure {
        currentCoroutineContext().ensureActive()
        Logger.w(it) {
            "Listening to ${video.url} failed"
        }
    }.getOrNull()?.let {
        similarity(
            a = print,
            b = it,
            maxShift = MAX_COPY_SHIFT
        )
    } ?: 0.0

    /**
     * The best of [candidates] by name and a known length; the AI server chooses between close ones.
     */
    private suspend fun pick(
        song: Song,
        candidates: List<MetadataCandidate>,
    ): MetadataCandidate? {
        val measured = candidates.filter {
            lengthGap(
                a = song.duration,
                b = it.durationSeconds
            ) != null
        }
        val best = measured.firstOrNull() ?: return null
        val close = measured.filter {
            best.score - it.score < CLOSE_SCORES
        }
        if (close.size == 1) {
            return best
        }
        val choice = LanguageModel.askJson<Choice>(
            system = "You choose which catalog entry a music file is, by its names and length. " +
                    """Answer with the entry's number, as {"number": 1}.""",
            prompt = describe(song) + "\nLength: ${song.duration} s\n\n" + close.mapIndexed { index, match ->
                "${index + 1}. ${match.artist} - ${match.title}, album ${match.album}, ${match.durationSeconds} s"
            }.joinToString("\n")
        )
        return choice?.let {
            close.getOrNull(it.number - 1)
        } ?: best
    }

    @Serializable
    private data class Guesses(val guesses: List<MetadataSearch.Guess> = emptyList())

    @Serializable
    private data class Choice(val number: Int)
}
