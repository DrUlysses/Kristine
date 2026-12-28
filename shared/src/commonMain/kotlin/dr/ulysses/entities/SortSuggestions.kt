package dr.ulysses.entities

import dr.ulysses.api.external.Catalog
import dr.ulysses.api.external.LanguageModel
import dr.ulysses.api.external.json
import dr.ulysses.ui.elements.songs
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable

/**
 * A proposed [Sync.Choice] for a song sorted differently on the two sides, with why.
 */
data class SortSuggestion(
    val choice: Sync.Choice,
    val reason: String,
)

/**
 * Settles songs sorted differently on this device and the server once for both libraries: the title, artist or album
 * more songs of both libraries use wins, a side with an album wins over one without, and the model decides the rest
 * (which release, which spelling). Without a model the server's tags are kept, as the server is the shared one.
 */
object SortSuggestions {
    /**
     * A suggestion for each song of [different], by its path on this device.
     *
     * @param library The sorted songs of both sides
     */
    suspend fun suggest(
        different: List<Sync.Match>,
        library: List<Song>,
    ): Map<String, SortSuggestion> {
        val byRules = different.associateWith {
            byAlbumPresence(it) ?: byCatalog(it) ?: byCount(
                match = it,
                library = library
            )
        }
        val byModel = byModel(
            matches = byRules.filterValues {
                it == null
            }.keys.toList(),
            library = library
        )
        return different.associate { match ->
            match.own.path to (byRules[match] ?: byModel[match] ?: KEEP_SERVER)
        }
    }

    /**
     * The side with an album over the side without, and the album without edition notes over the same with them.
     */
    private fun byAlbumPresence(match: Sync.Match): SortSuggestion? {
        val own = albumOf(match.own)
        val server = albumOf(match.server)
        val sameAlbum = own != null && server != null && own != server &&
                nameKey(albumTitleOf(match.own)!!) == nameKey(albumTitleOf(match.server)!!)
        return when {
            own == null && server != null -> SortSuggestion(
                choice = Sync.Choice.Server,
                reason = "Only the server's has an album"
            )

            own != null && server == null -> SortSuggestion(
                choice = Sync.Choice.Mine,
                reason = "Only this one has an album"
            )

            sameAlbum && server == albumTitleOf(match.server) -> SortSuggestion(
                choice = Sync.Choice.Server,
                reason = "The server's album is written without edition notes"
            )

            sameAlbum && own == albumTitleOf(match.own) -> SortSuggestion(
                choice = Sync.Choice.Mine,
                reason = "This album is written without edition notes"
            )

            else -> null
        }
    }

    /**
     * What Deezer knows: its spelling of the artist, and which album has the song as a studio album rather than an
     * EP, single or compilation. Null for what it doesn't know, as for most rare songs.
     */
    private suspend fun byCatalog(match: Sync.Match): SortSuggestion? = decide(
        tagsOf(match).map { [name, own, server] ->
            when (name) {
                ARTIST -> {
                    val deezer = Catalog.artistName(artistOf(match.server)) ?: Catalog.artistName(artistOf(match.own))
                    when (deezer) {
                        null -> null
                        server -> Sync.Choice.Server
                        own -> Sync.Choice.Mine
                        else -> null
                    }?.let {
                        it to if (it == Sync.Choice.Server) {
                            "Deezer writes the artist as the server does"
                        } else {
                            "Deezer writes the artist as this device does"
                        }
                    }
                }

                ALBUM -> {
                    val ownRank = releaseRank(
                        song = match.own,
                        album = own
                    )
                    val serverRank = releaseRank(
                        song = match.own,
                        album = server
                    )
                    when {
                        serverRank > ownRank -> {
                            Sync.Choice.Server to "On Deezer the server's album ${RANKS[serverRank]}"
                        }

                        ownRank > serverRank -> {
                            Sync.Choice.Mine to "On Deezer this album ${RANKS[ownRank]}"
                        }

                        else -> null
                    }
                }

                else -> null
            }
        }
    )

    /**
     * How well [album] fits [song] on Deezer: 3 a studio album with the song, 2 an EP, 1 a single, 0 a compilation,
     * not on Deezer or without the song.
     */
    private suspend fun releaseRank(
        song: Song,
        album: String,
    ): Int {
        val release = runCatching {
            Catalog.album(
                artist = artistOf(song),
                title = album
            )
        }.onFailure {
            currentCoroutineContext().ensureActive()
        }.getOrNull() ?: return 0
        val hasSong = runCatching {
            Catalog.tracks(release).any {
                Catalog.sameName(
                    a = it.title,
                    b = song.title
                )
            }
        }.onFailure {
            currentCoroutineContext().ensureActive()
        }.getOrDefault(false)
        return when {
            !hasSong -> 0
            release.type == "album" -> 3
            release.type == "ep" -> 2
            release.type == "single" -> 1
            else -> 0
        }
    }

    /**
     * The side whose artist or album more songs of both libraries use.
     */
    private fun byCount(
        match: Sync.Match,
        library: List<Song>,
    ): SortSuggestion? = decide(
        tagsOf(match).map { [name, own, server] ->
            val uses = when (name) {
                ARTIST -> { value: String ->
                    library.count {
                        it.artist == value
                    }
                }

                ALBUM -> { value: String ->
                    library.count {
                        it.album == value && nameKey(artistOf(it)) == nameKey(artistOf(match.own))
                    }
                }

                // Every title is its song's own: counting can't decide
                else -> return@map null
            }
            val ownUses = uses(own)
            val serverUses = uses(server)
            val reason = "The ${name.lowercase()} here is used by ${songs(ownUses)}, " +
                    "the server's by ${songs(serverUses)}"
            when {
                ownUses > serverUses -> Sync.Choice.Mine to reason
                serverUses > ownUses -> Sync.Choice.Server to reason
                else -> null
            }
        }
    )

    /**
     * The side the decided tags agree on, with their reasons; null when none is decided or they disagree.
     */
    private fun decide(tags: List<Pair<Sync.Choice, String>?>): SortSuggestion? {
        val decided = tags.filterNotNull()
        val choice = decided.map {
            it.first
        }.distinct().singleOrNull() ?: return null
        return SortSuggestion(
            choice = choice,
            reason = decided.joinToString("; ") {
                it.second
            }
        )
    }


    /**
     * The model's pick for each of [matches], asked once per way the tags differ; empty without a model.
     */
    private suspend fun byModel(
        matches: List<Sync.Match>,
        library: List<Song>,
    ): Map<Sync.Match, SortSuggestion> {
        val groups = matches.groupBy(::tagsOf).toList()
        return groups.chunked(BATCH).flatMap { batch ->
            val prompt = batch.mapIndexed { index, [tags, songs] ->
                val song = songs.first()
                Question(
                    id = index,
                    songs = songs.size,
                    title = song.own.title,
                    artist = song.own.artist,
                    differences = tags.map { [name, own, server] ->
                        "$name: this device \"$own\", server \"$server\""
                    },
                    // How the rest of both libraries writes this artist, so the answer fits them
                    artistAlbums = library.filter {
                        nameKey(artistOf(it)) == nameKey(artistOf(song.own))
                    }.mapNotNull(::albumOf).distinct().take(MAX_ALBUMS)
                )
            }
            val answers = LanguageModel.askJson<Answers>(
                system = SYSTEM,
                prompt = json.encodeToString(prompt)
            )?.answers.orEmpty()
            answers.flatMap { answer ->
                val [_, songs] = batch.getOrNull(answer.id) ?: return@flatMap emptyList()
                val choice = when (answer.choice.lowercase()) {
                    "server" -> Sync.Choice.Server
                    "device" -> Sync.Choice.Mine
                    else -> return@flatMap emptyList()
                }
                songs.map {
                    it to SortSuggestion(
                        choice = choice,
                        reason = answer.reason
                    )
                }
            }
        }.toMap()
    }

    /**
     * The tags that differ in [match]: the name, this device's and the server's.
     */
    fun tagsOf(match: Sync.Match) = listOf(
        Triple(TITLE, match.own.title, match.server.title),
        Triple(ARTIST, match.own.artist, match.server.artist),
        Triple(ALBUM, match.own.album.orEmpty(), match.server.album.orEmpty())
    ).filterNot {
        looksSame(
            a = it.second,
            b = it.third
        )
    }

    @Serializable
    private data class Question(
        val id: Int,
        val songs: Int,
        val title: String,
        val artist: String,
        val differences: List<String>,
        val artistAlbums: List<String>,
    )

    @Serializable
    private data class Answers(
        val answers: List<Answer>,
    )

    @Serializable
    private data class Answer(
        val id: Int,
        // One answer without them must not cost the others of its request
        val choice: String = "",
        val reason: String = "The AI's choice",
    )

    private val KEEP_SERVER = SortSuggestion(
        choice = Sync.Choice.Server,
        reason = "No clear winner: the server's tags are kept"
    )

    private val RANKS = listOf(
        "",
        "is a single with the song",
        "is an EP with the song",
        "is the studio album with the song"
    )

    private const val TITLE = "Title"
    const val ARTIST = "Artist"
    private const val ALBUM = "Album"

    // Questions per request: small enough for a 16k context with the albums listed
    private const val BATCH = 25
    private const val MAX_ALBUMS = 15

    private const val SYSTEM = """
        You keep a music library consistent. Each question is one song (or several songs that differ the same way)
        whose tags differ between this device and the server. Pick the side whose tags are right:
        - the official spelling of the artist and title, as the artist writes it (letter case, "The", spacing, accents);
        - the album: the artist's original studio album that has the song beats a single, EP, compilation, soundtrack
          or a different edition; an album without edition notes like "(CD Single)" or "(Deluxe)" beats one with them;
        - the main artist is the one the song is released under; guests belong in the title as "(feat. Name)";
        - when both are equally right, pick the one that fits how the artist's other albums are written (artistAlbums).
        Answer as {"answers": [{"id": <id>, "choice": "server" or "device", "reason": "<at most 12 words>"}]},
        one answer per question.
    """.trimIndent()
}
