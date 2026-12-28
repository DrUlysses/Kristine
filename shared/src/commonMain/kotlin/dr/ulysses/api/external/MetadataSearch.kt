package dr.ulysses.api.external

import dr.ulysses.Logger
import dr.ulysses.api.internal.LibraryClient
import dr.ulysses.api.internal.isRemote
import dr.ulysses.entities.*
import io.ktor.client.request.*
import io.ktor.client.request.forms.*
import io.ktor.client.statement.*
import io.ktor.http.*
import kotlinx.coroutines.*
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlin.math.abs
import kotlin.math.roundToInt

@Serializable
data class MetadataCandidate(
    val title: String,
    val artist: String,
    val album: String?,
    val artworkUrl: String?,
    val durationSeconds: Int?,
    val source: String,
    val trackNumber: Int? = null,
    /**
     * AcoustID's confidence that the audio is this recording, 0..1
     */
    val soundMatch: Double? = null,
    val score: Double = 0.0,
)

/**
 * Audio fingerprint from Chromaprint, or null where the file can't be decoded (WMA needs ffmpeg, and
 * doesn't work on Android).
 */
@Serializable
data class AudioFingerprint(
    val durationSeconds: Int,
    val fingerprint: String,
)

expect suspend fun audioFingerprint(path: String): AudioFingerprint?

/**
 * [audioFingerprint] of a song of the connected server's library, which has the file, or of this device's.
 */
private suspend fun fingerprintOf(path: String): AudioFingerprint? = if (isRemote) {
    LibraryClient.fingerprint(path)
} else {
    audioFingerprint(path)
}

/**
 * Chromaprint's uncompressed fingerprint, one 32-bit value per ~0.12 s of sound, of the first two minutes; null where
 * [audioFingerprint] is.
 */
expect suspend fun rawFingerprint(path: String): IntArray?

/**
 * What the hidden game follows in a song; null where [audioFingerprint] is.
 */
expect suspend fun rhythm(path: String): Rhythm?

/**
 * As [rhythm], but with the beats and bars a neural network hears, which takes seconds to minutes; without beats when
 * it isn't sure of them. Null when this device can't run it, or not now.
 */
expect suspend fun betterRhythm(path: String): Rhythm?

/**
 * Finds metadata for a song whose tags may be empty or wrong, the way Picard and beets do:
 * - text guesses (tags, file name in both `Title - Artist` orders, cleaned of noise) asked from several providers
 * - the album's track list when artist and album are known, matched by track number and length
 * - the sound itself via a Chromaprint fingerprint and AcoustID, for files whose names say nothing
 * Every result is ranked by title/artist similarity, sound match, track number and duration.
 */
object MetadataSearch {
    @Serializable
    internal data class Guess(
        val title: String,
        val artist: String = "",
    )

    // "(6).mp3", "06 - Title.mp3", "6. Title.mp3": the position on the album
    private val leadingNumber = Regex("""^\(?(\d{1,3})\)?(?:[\s.\-_]|$)""")

    // Half the words in common, e.g. "Some Title" and "Some Title (Live)"
    internal const val MIN_TITLE_SIMILARITY = 0.5

    // Seconds two releases of one recording may differ by; a live or extended version differs more
    internal const val MAX_SAME_LENGTH_GAP = 10

    // Editions of a release list the same tracks
    private const val MAX_DISCOGS_RELEASES = 3

    private val noiseInBrackets = Regex(
        pattern = """\s*[(\[][^)\]]*(official|video|audio|lyric|remaster|feat|ft\.|\bhd\b|\bhq\b|\d{3,4}p|edition|bonus|deluxe)[^)\]]*[)\]]""",
        option = RegexOption.IGNORE_CASE
    )
    private val numberOnly = Regex("""^\(\d+\)$""") // "(6)": no title at all; a bare number like "42" is one
    private val copyMarker = Regex("""\s*\(\d+\)$""") // "Song (1)" from duplicate downloads

    // "01 - Song", "01. Song", "05 Song"; not the number that starts a title like "12 Words"
    private val trackNumber = Regex("""^(?:\d{1,3}\s*[.\-_]+|0\d\s+)\s*""")
    private val whitespace = Regex("""\s+""")

    // Discogs numbers artists of one name, "Artist (2)", and marks other spellings, "Artist*"
    private val discogsMark = Regex("""\s*(\(\d+\)|\*)$""")
    private val featuring = Regex(
        pattern = """\s+(feat\.?|ft\.?|featuring)\s.*$""",
        option = RegexOption.IGNORE_CASE
    )

    private val NOT_THE_SONGS_ALBUM = setOf(
        "Compilation",
        "Live",
        "DJ-mix",
        "Mixtape/Street",
        "Remix"
    )

    /**
     * Best match first, at most 3. [library] holds sorted songs, ranked like the catalogs' answers.
     */
    suspend fun find(
        song: Song,
        library: List<MetadataCandidate> = emptyList(),
    ): List<MetadataCandidate> = coroutineScope {
        val guesses = song.guesses()
        val trackHint = trackNumberHint(song)
        val queries = guesses.map {
            "${it.artist} ${it.title}".trim()
        }.filter {
            it.isNotBlank()
        }.distinct().take(3)
        val artist = knownArtist(song)
        val album = song.album?.takeUnless {
            it.isBlank() || it.equals(
                other = "Unknown album",
                ignoreCase = true
            )
        }

        val lookups = buildList<suspend () -> List<MetadataCandidate>> {
            queries.forEach { query ->
                listOf(::deezer, ::itunes).forEach {
                    add {
                        it(query)
                    }
                }
            }
            if (artist != null && album != null) {
                add {
                    deezerAlbumTracks(
                        artist = artist,
                        album = album
                    )
                }
                add {
                    itunesAlbumTracks(
                        artist = artist,
                        album = album
                    )
                }
            }
            add {
                bySound(song)
            }
            // Without a title the length alone would rank random songs; the same sound counts anyway
            add {
                library.filter {
                    guesses.isNotEmpty() || it.soundMatch != null
                }
            }
        }
        val ranked = lookups.map { lookup ->
            async {
                runCatching {
                    lookup()
                }.onFailure { error ->
                    currentCoroutineContext().ensureActive()
                    Logger.d(error) {
                        "Metadata lookup failed for ${song.path}"
                    }
                }.getOrDefault(emptyList())
            }
        }.awaitAll()
            .asSequence()
            .flatten()
            .map {
                it.copy(
                    score = score(
                        candidate = it,
                        guesses = guesses,
                        song = song,
                        trackHint = trackHint
                    )
                )
            }
            // With a title to go by, a candidate must have that title: the album's other tracks share artist, album
            // and often length, and would win for a track the catalog doesn't have, like a bonus track.
            // AcoustID knows the recording by its sound, so its answers count whatever their title
            .filter { candidate ->
                guesses.isEmpty() || candidate.soundMatch != null || guesses.any { guess ->
                    similarity(
                        a = candidate.title,
                        b = guess.title
                    ) >= MIN_TITLE_SIMILARITY
                }
            }.sortedByDescending {
                it.score
            }.map(::withPlainNames)
            .toList()
        ranked.distinctBy {
            normalize(it.title) to normalize(it.artist)
        }.take(3)
            .map {
                withAlbum(
                    candidate = it,
                    others = ranked
                )
            }
    }

    /**
     * [candidate] as its names are written into the library: catalogs add "(Deluxe Edition)" or "(2011 Remaster)".
     */
    internal fun withPlainNames(candidate: MetadataCandidate) = candidate.copy(
        title = plainTitle(candidate.title),
        album = candidate.album?.let(::plainAlbum)
    )

    /**
     * [candidate] with the album of the same recording among [others] when it has none: AcoustID often knows a song
     * without its album, which a catalog has.
     */
    internal fun withAlbum(
        candidate: MetadataCandidate,
        others: List<MetadataCandidate>,
    ): MetadataCandidate {
        if (candidate.album != null) {
            return candidate
        }
        val title = normalize(clean(candidate.title))
        val mainArtist = tokens(candidate.artist.substringBefore(','))
        val same = others.firstOrNull { other ->
            val length = other.durationSeconds
            val ownLength = candidate.durationSeconds
            other.album != null &&
                    normalize(clean(other.title)) == title &&
                    tokens(other.artist).containsAll(mainArtist) &&
                    // Not a live or extended version of the same title
                    (length == null || ownLength == null || abs(length - ownLength) <= MAX_SAME_LENGTH_GAP)
        } ?: return candidate
        return candidate.copy(
            album = same.album,
            artworkUrl = candidate.artworkUrl ?: same.artworkUrl
        )
    }

    /**
     * [songs] as candidates from [source]; they bring no artwork, so a sorted song keeps its own. [soundMatches] are
     * the songs that sound the same, by path, ranked like AcoustID's answers.
     */
    fun candidates(
        songs: List<Song>,
        source: String,
        soundMatches: Map<String, Double> = emptyMap(),
    ) = songs.map {
        MetadataCandidate(
            title = it.title,
            artist = it.artist,
            album = it.album,
            artworkUrl = null,
            durationSeconds = it.duration,
            source = source,
            soundMatch = soundMatches[it.path]
        )
    }

    /**
     * The catalog's cover for a song whose file has none, from its own album when the catalog has that one; null when
     * nothing is clearly the same song, as nobody looks at it before it's stored.
     */
    suspend fun cover(song: Song): ByteArray? {
        val title = clean(song.title)
        val url = deezer("${song.artist} $title").filter {
            it.artworkUrl != null && AutoSort.isSameSong(
                song = song,
                match = it
            )
        }.maxByOrNull {
            similarity(
                a = it.album,
                b = song.album
            )
        }?.artworkUrl ?: return null
        return downloadArtwork(url)
    }

    /**
     * The addresses of covers that versions before 1.19.0 could take for [song] from another one: half the words in
     * common were enough for them.
     */
    suspend fun coversOfOthers(song: Song): List<String> {
        val title = clean(song.title)
        val [others, own] = deezer("${song.artist} $title").filter {
            similarity(
                a = it.artist,
                b = song.artist
            ) >= MIN_TITLE_SIMILARITY &&
                    similarity(
                        a = it.title,
                        b = title
                    ) >= MIN_TITLE_SIMILARITY
        }.partition {
            AutoSort.isAnotherSong(
                song = song,
                match = it
            )
        }
        return others.mapNotNull {
            it.artworkUrl
        }.distinct() - own.mapNotNull {
            it.artworkUrl
        }.toSet()
    }

    suspend fun downloadArtwork(
        url: String,
    ): ByteArray = http.get(url).also {
        check(it.status.isSuccess()) {
            "Artwork download failed: ${it.status}"
        }
    }.bodyAsBytes()

    internal fun knownArtist(
        song: Song,
    ) = song.artist.trim().takeUnless {
        // Android's name for a file without an artist
        it.isEmpty() ||
                it == "<unknown>" ||
                it.equals(
                    other = "Unknown artist",
                    ignoreCase = true
                )
    }

    internal fun Song.guesses(): List<Guess> = buildList {
        val tagArtist = knownArtist(this@guesses)?.let(::clean).orEmpty()
        if (title.isNotBlank()) {
            add(
                Guess(
                    title = clean(title),
                    artist = tagArtist
                )
            )
        }
        val name = clean(fileName)
        val sections = name.split(" - ").map {
            it.trim()
        }
        // "Artist - Album - Title", or a channel's upload named "Channel - Artist - Title"
        if (sections.size >= 3) {
            add(
                Guess(
                    title = sections.last(),
                    artist = sections[0]
                )
            )
            add(
                Guess(
                    title = sections.last(),
                    artist = sections[1]
                )
            )
        }
        val parts = name.split(
            " - ",
            limit = 2
        ).map {
            it.trim()
        }
        if (parts.size == 2) {
            add(
                Guess(
                    title = parts[0],
                    artist = parts[1]
                )
            )
            add(
                Guess(
                    title = parts[1],
                    artist = parts[0]
                )
            )
        } else {
            add(
                Guess(
                    title = name,
                    artist = tagArtist
                )
            )
        }
    }.filter {
        it.title.isNotBlank()
    }

    private fun trackNumberHint(song: Song) =
        leadingNumber.find(song.fileName.trim())?.groupValues?.get(1)?.toIntOrNull()

    /**
     * [text] without what search engines stumble on: track numbers, "(Official Video)", "feat. …", underscores.
     */
    internal fun clean(text: String) = text.replace(
        oldChar = '_',
        newChar = ' '
    ).replace(
        regex = noiseInBrackets,
        replacement = ""
    ).replace(
        regex = numberOnly,
        replacement = ""
    ).replace(
        regex = copyMarker,
        replacement = ""
    ).replace(
        regex = trackNumber,
        replacement = ""
    ).replace(
        regex = featuring,
        replacement = ""
    ).replace(
        regex = whitespace,
        replacement = " "
    ).trim()

    /**
     * Lower case letters, digits and single spaces only, for comparing names written differently. A name of symbols
     * only, like "░ ▒ ▓ █", keeps its symbols: without them it would match nothing.
     */
    internal fun normalize(
        text: String?,
    ): String {
        val hasWords = text.orEmpty().any {
            it.isLetterOrDigit()
        }
        return composed(text.orEmpty()).lowercase().replace(
            // Russian names are written with "ё" or plain "е"
            oldChar = 'ё',
            newChar = 'е'
        ).filter {
            it.isLetterOrDigit() || it.isWhitespace() || !hasWords
        }.replace(
            regex = whitespace,
            replacement = " "
        ).trim()
    }

    internal fun tokens(
        text: String?,
    ) = normalize(text).split(' ').filter {
        it.isNotEmpty()
    }.toSet()

    // Dice coefficient over words: 1 for the same words, 0 for none in common
    internal fun similarity(
        a: String?,
        b: String?,
    ): Double {
        val ta = tokens(a)
        val tb = tokens(b)
        if (ta.isEmpty() || tb.isEmpty()) {
            return 0.0
        }
        return 2.0 * ta.intersect(tb).size / (ta.size + tb.size)
    }

    internal fun score(
        candidate: MetadataCandidate,
        guesses: List<Guess>,
        song: Song,
        trackHint: Int? = null,
    ): Double {
        val text = guesses.maxOfOrNull { (val title, val artist) ->
            if (artist.isBlank()) {
                similarity(
                    a = "${candidate.artist} ${candidate.title}",
                    b = title
                )
            } else {
                0.6 * similarity(
                    a = candidate.title,
                    b = title
                ) + 0.4 * similarity(
                    a = candidate.artist,
                    b = artist
                )
            }
        } ?: 0.0
        // Album track lists have no title to compare when the title is unknown; the album and position decide
        val albumMatch = 0.2 * similarity(
            a = candidate.album,
            b = song.album
        ) + if (trackHint != null && candidate.trackNumber == trackHint) {
            0.4
        } else {
            0.0
        }
        // The file's length is the one fact the tags can't get wrong
        val duration = song.duration
        val lengthMatch = if (duration != null && duration > 0 && candidate.durationSeconds != null) {
            val difference = abs(duration - candidate.durationSeconds)
            if (difference > 30) {
                -0.3
            } else {
                0.2 * (1 - difference / 30.0)
            }
        } else {
            0.0
        }
        val sound = 1.5 * (candidate.soundMatch ?: 0.0)
        return text + albumMatch + lengthMatch + sound
    }

    private suspend fun deezer(
        query: String,
    ): List<MetadataCandidate> = getJson<DeezerTracks>("https://api.deezer.com/search") {
        parameter(
            key = "q",
            value = query
        )
        parameter(
            key = "limit",
            value = 10
        )
    }.data.map {
        it.toCandidate(
            album = it.album?.title,
            artworkUrl = it.album?.coverXl
        )
    }

    private suspend fun deezerAlbumTracks(
        artist: String,
        album: String,
    ): List<MetadataCandidate> {
        val found = getJson<DeezerAlbums>("https://api.deezer.com/search/album") {
            parameter(
                key = "q",
                value = "$artist $album"
            )
            parameter(
                key = "limit",
                value = 3
            )
        }.data.maxByOrNull {
            similarity(
                a = it.title,
                b = album
            ) + similarity(
                a = it.artist?.name,
                b = artist
            )
        } ?: return emptyList()
        return getJson<DeezerTracks>(
            "https://api.deezer.com/album/${found.id}/tracks"
        ).data.map {
            it.toCandidate(
                album = found.title,
                artworkUrl = found.coverXl
            )
        }
    }

    private suspend fun itunes(
        query: String,
    ): List<MetadataCandidate> = getJson<ItunesResults>("https://itunes.apple.com/search") {
        parameter(
            key = "term",
            value = query
        )
        parameter(
            key = "entity",
            value = "song"
        )
        parameter(
            key = "limit",
            value = 10
        )
    }.results.mapNotNull {
        it.toCandidate()
    }

    private suspend fun itunesAlbumTracks(
        artist: String,
        album: String,
    ): List<MetadataCandidate> {
        val found = getJson<ItunesResults>("https://itunes.apple.com/search") {
            parameter(
                key = "term",
                value = "$artist $album"
            )
            parameter(
                key = "entity",
                value = "album"
            )
            parameter(
                key = "limit",
                value = 3
            )
        }.results.maxByOrNull {
            similarity(
                a = it.collectionName,
                b = album
            ) + similarity(
                a = it.artistName,
                b = artist
            )
        }?.collectionId ?: return emptyList()
        return getJson<ItunesResults>("https://itunes.apple.com/lookup") {
            parameter(
                key = "id",
                value = found
            )
            parameter(
                key = "entity",
                value = "song"
            )
        }.results.mapNotNull {
            it.toCandidate()
        }
    }

    /**
     * MusicBrainz's recordings like [guess]: it lists rare releases the shops don't have, in their own script. Of the
     * same title by the same artist, the recording closest to [duration] seconds.
     */
    internal suspend fun musicBrainz(
        guess: Guess,
        duration: Int?,
    ): List<MetadataCandidate> {
        val title = normalize(clean(guess.title))
        val artist = normalize(clean(guess.artist))
        // A name of symbols only would be read as search syntax
        if (!title.any(Char::isLetterOrDigit) || !artist.any(Char::isLetterOrDigit)) {
            return emptyList()
        }
        return getJson<MusicBrainzRecordings>("https://musicbrainz.org/ws/2/recording") {
            nameClient()
            parameter(
                key = "query",
                // Any of the words, the best first: a quoted name would miss a typo
                value = "recording:($title) AND artist:($artist)"
            )
            parameter(
                key = "fmt",
                value = "json"
            )
            parameter(
                key = "limit",
                value = 50
            )
        }.recordings.map {
            0.0 to it.toRecording()
        }.sortedBy { [_, recording] ->
            if (duration == null || recording.duration == null) {
                Double.MAX_VALUE
            } else {
                abs(recording.duration - duration)
            }
        }.let {
            candidatesOf(
                recordings = it,
                source = "MusicBrainz"
            )
        }.map {
            it.copy(
                soundMatch = null
            )
        }
    }


    /**
     * The tracks like [guess] of Discogs's releases; empty without the token of [SettingKey.DiscogsToken].
     */
    internal suspend fun discogs(guess: Guess): List<MetadataCandidate> {
        val token = SettingsRepository.get(SettingKey.DiscogsToken)?.value?.trim()?.ifEmpty {
            null
        } ?: return emptyList()
        val found = getJson<DiscogsResults>("https://api.discogs.com/database/search") {
            nameClient()
            header(
                key = HttpHeaders.Authorization,
                value = "Discogs token=$token"
            )
            parameter(
                key = "type",
                value = "release"
            )
            parameter(
                key = "artist",
                value = guess.artist
            )
            parameter(
                key = "track",
                value = clean(guess.title)
            )
            parameter(
                key = "per_page",
                value = 25
            )
        }.results
        return found.filter { release ->
            "Compilation" !in release.format
        }.distinctBy {
            normalize(it.title)
        }.take(MAX_DISCOGS_RELEASES).flatMap { result ->
            (val title, val artists, val tracklist) = getJson<DiscogsRelease>("https://api.discogs.com/releases/${result.id}") {
                nameClient()
                header(
                    key = HttpHeaders.Authorization,
                    value = "Discogs token=$token"
                )
            }
            tracklist.map { track ->
                MetadataCandidate(
                    title = track.title,
                    artist = track.artists.ifEmpty {
                        artists
                    }.joinToString(", ") {
                        it.name.replace(
                            regex = discogsMark,
                            replacement = ""
                        )
                    },
                    album = title,
                    artworkUrl = result.coverImage,
                    durationSeconds = track.seconds,
                    source = "Discogs"
                )
            }
        }
    }

    /**
     * Why identifying [song] by its sound gave nothing, for when no match was found at all: the setup that is
     * missing, AcoustID's error, or that AcoustID doesn't know the recording.
     */
    suspend fun whyNoSoundMatch(song: Song): String {
        if (acoustIdKey() == null) {
            return "To identify songs by their sound, set AcoustIdApiKey in Settings: a free application key " +
                    "from acoustid.org."
        }
        if (fingerprintOf(song.path) == null) {
            return "Couldn't fingerprint this file: it can't be read or decoded. " +
                    "WMA needs FFmpeg on the computer that has the file, and isn't supported on Android."
        }
        return runCatching {
            bySound(song)
        }.onFailure {
            currentCoroutineContext().ensureActive()
        }.fold(
            onSuccess = {
                "AcoustID doesn't know this recording."
            },
            // E.g. "invalid API key" when the key is a user key: lookups need an application key
            onFailure = {
                "AcoustID refused the lookup: ${it.message}"
            }
        )
    }

    private suspend fun acoustIdKey() =
        SettingsRepository.get(SettingKey.AcoustIdApiKey)?.value?.trim()?.takeIf {
            it.isNotEmpty()
        }

    private suspend fun bySound(song: Song): List<MetadataCandidate> {
        val key = acoustIdKey() ?: return emptyList()
        val print = fingerprintOf(song.path) ?: return emptyList()
        // POST, because a fingerprint is a few kilobytes
        ACOUSTID_LIMIT.acquire()
        val response = http.submitForm(
            url = "https://api.acoustid.org/v2/lookup",
            formParameters = parameters {
                append(
                    name = "client",
                    value = key
                )
                append(
                    name = "meta",
                    value = "recordings releasegroups"
                )
                append(
                    name = "duration",
                    value = print.durationSeconds.toString()
                )
                append(
                    name = "fingerprint",
                    value = print.fingerprint
                )
            },
        )
        val body = response.bodyAsText()
        check(response.status.isSuccess()) {
            "AcoustID: ${response.status} $body"
        }
        return candidatesOf(
            recordings = json.decodeFromString<AcoustIdResponse>(body).results.flatMap { result ->
                result.recordings.map {
                    result.score to it
                }
            },
            source = "AcoustID"
        )
    }

    /**
     * [recordings] with their scores as candidates. AcoustID and MusicBrainz often list one song as several
     * recordings, even with about the same score, with the studio album on one and compilations on another: they are
     * one candidate here.
     */
    private fun candidatesOf(
        recordings: List<Pair<Double, AcoustIdRecording>>,
        source: String,
    ): List<MetadataCandidate> =
        recordings.filter { [_, recording] ->
            recording.title != null
        }.groupBy { [_, recording] ->
            // Without spaces: "The Band" is "TheBand"
            (recording.title + recording.artists.joinToString("") {
                it.name
            }).let(::normalize).replace(" ", "")
        }.values
            .map { same ->
                val [score, recording] = same.maxBy {
                    it.first
                }
                // The studio album rather than a compilation, live recording or soundtrack that has the song too
                val group = same.flatMap {
                    it.second.releasegroups
                }.groupBy {
                    it.id
                }.values
                    // Of the equally good: the album of the song's own artist, not one that has it as a bonus track,
                    // then the one most of its recordings are on
                    .minWithOrNull(
                        compareBy(
                            {
                                it.first().rank
                            },
                            { group ->
                                group.first().artists.none {
                                    it.name == recording.artists.firstOrNull()?.name
                                }
                            },
                            {
                                -it.size
                            }
                        )
                    )?.first()
                    // A compilation or live album isn't the song's album: none is better
                    ?.takeIf {
                        it.rank < 2
                    }
                MetadataCandidate(
                    title = recording.title!!,
                    artist = recording.artists.joinToString(", ") {
                        it.name
                    },
                    album = group?.title,
                    // Cover Art Archive serves the MusicBrainz release group's front cover, if it has one
                    artworkUrl = group?.let {
                        "https://coverartarchive.org/release-group/${it.id}/front-500"
                    },
                    durationSeconds = recording.duration?.roundToInt(),
                    source = source,
                    soundMatch = score,
                )
            }

    @Serializable
    private data class MusicBrainzRecordings(val recordings: List<MusicBrainzRecording> = emptyList())

    @Serializable
    private data class MusicBrainzRecording(
        val title: String? = null,
        // Milliseconds
        val length: Long? = null,
        @SerialName("artist-credit") val artists: List<AcoustIdName> = emptyList(),
        val releases: List<MusicBrainzRelease> = emptyList(),
    ) {
        fun toRecording() = AcoustIdRecording(
            title = title,
            duration = length?.div(1000.0),
            artists = artists,
            releasegroups = releases.mapNotNull { (val title1 = title, val artists1 = artists, val group) ->
                group?.let { (val id, val title2 = title, val type, val secondaryTypes) ->
                    AcoustIdReleaseGroup(
                        id = id,
                        title = title2 ?: title1,
                        type = type,
                        secondarytypes = secondaryTypes.orEmpty(),
                        // Named only where they aren't the recording's
                        artists = artists1 ?: artists
                    )
                }
            }
        )
    }

    @Serializable
    private data class MusicBrainzRelease(
        val title: String? = null,
        @SerialName("artist-credit") val artists: List<AcoustIdName>? = null,
        @SerialName("release-group") val group: MusicBrainzGroup? = null,
    )

    @Serializable
    private data class MusicBrainzGroup(
        val id: String,
        val title: String? = null,
        @SerialName("primary-type") val type: String? = null,
        @SerialName("secondary-types") val secondaryTypes: List<String>? = null,
    )

    @Serializable
    private data class DiscogsResults(val results: List<DiscogsResult> = emptyList())

    @Serializable
    private data class DiscogsResult(
        val id: Long,
        val title: String = "",
        val format: List<String> = emptyList(),
        @SerialName("cover_image") val coverImage: String? = null,
    )

    @Serializable
    private data class DiscogsRelease(
        val title: String,
        val artists: List<AcoustIdName> = emptyList(),
        val tracklist: List<DiscogsTrack> = emptyList(),
    )

    @Serializable
    private data class DiscogsTrack(
        val title: String = "",
        // "3:45", empty when nobody entered it
        val duration: String = "",
        val artists: List<AcoustIdName> = emptyList(),
    ) {
        @Transient
        val seconds = duration.split(':').map {
            it.toIntOrNull()
        }.reduce { total, part ->
            if (total == null || part == null) {
                null
            } else {
                total * 60 + part
            }
        }
    }

    @Serializable
    private data class DeezerTracks(val data: List<DeezerTrack> = emptyList())

    @Serializable
    private data class DeezerTrack(
        val title: String,
        val duration: Int? = null,
        @SerialName("track_position") val trackPosition: Int? = null,
        val artist: DeezerName,
        val album: DeezerAlbum? = null,
    ) {
        fun toCandidate(
            album: String?,
            artworkUrl: String?,
        ) = MetadataCandidate(
            title = title,
            artist = artist.name,
            album = album,
            artworkUrl = artworkUrl,
            durationSeconds = duration,
            source = "Deezer",
            trackNumber = trackPosition
        )
    }

    @Serializable
    private data class DeezerAlbums(val data: List<DeezerAlbum> = emptyList())

    @Serializable
    private data class DeezerName(val name: String)

    @Serializable
    private data class DeezerAlbum(
        val id: Long = 0,
        val title: String? = null,
        @SerialName("cover_xl") val coverXl: String? = null,
        val artist: DeezerName? = null,
    )

    @Serializable
    private data class ItunesResults(val results: List<ItunesItem> = emptyList())

    @Serializable
    private data class ItunesItem(
        val trackName: String? = null,
        val artistName: String? = null,
        val collectionName: String? = null,
        val collectionId: Long? = null,
        val artworkUrl100: String? = null,
        val trackTimeMillis: Long? = null,
        val trackNumber: Int? = null,
    ) {
        // Lookups also return the album itself as the first item; only tracks become candidates
        fun toCandidate(): MetadataCandidate? = MetadataCandidate(
            title = trackName ?: return null,
            artist = artistName.orEmpty(),
            album = collectionName,
            // The API names a 100 px thumbnail; the same URL serves larger sizes
            artworkUrl = artworkUrl100?.replace(
                oldValue = "100x100bb",
                newValue = "600x600bb"
            ),
            durationSeconds = trackTimeMillis?.div(1000)?.toInt(),
            source = "iTunes",
            trackNumber = trackNumber,
        )
    }

    @Serializable
    private data class AcoustIdResponse(val results: List<AcoustIdResult> = emptyList())

    @Serializable
    private data class AcoustIdResult(
        val score: Double,
        val recordings: List<AcoustIdRecording> = emptyList(),
    )

    @Serializable
    private data class AcoustIdRecording(
        val title: String? = null,
        // Seconds with a fraction, e.g. 444.346
        val duration: Double? = null,
        val artists: List<AcoustIdName> = emptyList(),
        val releasegroups: List<AcoustIdReleaseGroup> = emptyList(),
    )

    @Serializable
    private data class AcoustIdName(val name: String)

    @Serializable
    private data class AcoustIdReleaseGroup(
        val id: String,
        val title: String? = null,
        val type: String? = null,
        val secondarytypes: List<String> = emptyList(),
        val artists: List<AcoustIdName> = emptyList(),
    ) {
        @Transient
        val rank = when {
            // Some compilations are typed Album; their artist gives them away
            secondarytypes.any {
                it in NOT_THE_SONGS_ALBUM
            } || artists.any {
                it.name == "Various Artists"
            } -> 2

            type == "Album" && secondarytypes.isEmpty() -> 0
            // Singles, EPs, and soundtracks by the artist, like a game's music by its composer
            else -> 1
        }
    }
}
