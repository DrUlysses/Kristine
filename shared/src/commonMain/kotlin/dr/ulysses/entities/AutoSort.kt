package dr.ulysses.entities

import dr.ulysses.Logger
import dr.ulysses.api.external.MetadataCandidate
import dr.ulysses.api.external.MetadataSearch
import dr.ulysses.api.external.MetadataSearch.guesses
import dr.ulysses.api.internal.*
import dr.ulysses.models.MainViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlin.math.abs

/**
 * An unsorted song and the catalog match it can take without a manual look; one found by looking further
 * ([isFurther]) needs that look unless the sound matched.
 */
@Serializable
data class Proposal(
    val song: Song,
    val match: MetadataCandidate,
    val isFurther: Boolean = false,
) {
    // A function: a stored value would have to pass the serializer
    fun isSure() = !isFurther || match.soundMatch != null
}

/**
 * Looks up every unsorted song in the background, keeping the ones whose best match is close enough to sort in bulk.
 * It keeps running while the user sorts other songs by hand.
 */
object AutoSort {
    @Serializable
    data class State(
        val checked: Int = 0,
        val total: Int = 0,
        /**
         * Every looked up song that got a match, however close.
         */
        val matches: List<Proposal> = emptyList(),
        val isRunning: Boolean = false,
        /**
         * Songs sorted and to sort while sorting; null otherwise.
         */
        val sorting: Pair<Int, Int>? = null,
        /**
         * Songs done and to look further for while that runs; null otherwise.
         */
        val further: Pair<Int, Int>? = null,
    ) {
        val proposals
            get() = matches.filter {
                it.isFurther ||
                        isConfident(
                            song = it.song,
                            match = it.match
                        )
            }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val localState = MutableStateFlow(State())

    /**
     * This device's, or the connected server's.
     */
    val state: StateFlow<State> = LibraryTasks.localOrRemote(
        local = localState,
        remote = LibraryTasks.autoSort
    )
    private var job: Job? = null

    // A matching title and artist (1.0) whose length isn't off, or AcoustID knowing the sound (1.5 × its confidence)
    private const val CONFIDENT_SCORE = 1.1

    private val IN_BRACKETS = Regex("""[(\[][^)\]]*[)\]]""")

    private val ARTIST_SEPARATOR = Regex(
        pattern = """,\s*|\s+(?:&|and|x|feat\.?|ft\.?|featuring)\s+""",
        option = RegexOption.IGNORE_CASE
    )

    private val ACCENTS = listOf("aàáâãäå", "eèéêë", "iìíîï", "oòóôõöø", "uùúûü", "nñ", "cç")
        .flatMap { letters ->
            letters.drop(1).map {
                it to letters.first()
            }
        }.toMap()

    /**
     * Looks up the unsorted songs, unless a lookup is running; songs sorted since drop out of the proposals.
     * A server also searches [clientLibrary], the sorted songs of the client that started it.
     */
    fun start(clientLibrary: List<Song> = emptyList()) {
        if (isRemote) {
            scope.launch {
                LibraryTasks.send(StartAutoSortCommand(SongRepository.ownSortedSongs()))
            }
            return
        }
        if (job?.isActive == true) {
            return
        }
        job = scope.launch {
            val sorted = SongRepository.ownSortedSongs()
            val songs = songsToSort(sorted)
            val paths = songs.mapTo(HashSet()) {
                it.path
            }
            val known = localState.value.matches.filter {
                it.song.path in paths
            }
            val knownPaths = known.mapTo(HashSet()) {
                it.song.path
            }
            val toCheck = songs.filter {
                it.path !in knownPaths
            }
            val library = MetadataSearch.candidates(
                // A song without an album would find itself
                songs = sorted.filter {
                    albumToKeep(it) != null
                },
                source = "Library"
            ) + MetadataSearch.candidates(
                songs = clientLibrary,
                source = "Client library"
            )
            localState.value = State(
                checked = known.size,
                total = songs.size,
                matches = known,
                isRunning = true
            )
            // Deezer allows 50 requests in 5 s and AcoustID 3 a second; each song asks both a few times
            val limit = Semaphore(3)
            toCheck.map { song ->
                launch {
                    limit.withPermit {
                        val match = runCatching {
                            val found = MetadataSearch.find(
                                song = song,
                                library = library
                            )
                            // The best match it can sort, e.g. the song after its instrumental
                            found.firstOrNull {
                                isConfident(
                                    song = song,
                                    match = it
                                )
                            } ?: found.firstOrNull()
                        }.onFailure {
                            currentCoroutineContext().ensureActive()
                            Logger.d(it) {
                                "Auto-sort lookup failed for ${song.path}"
                            }
                        }.getOrNull()
                        localState.update {
                            it.copy(
                                checked = it.checked + 1,
                                matches = if (match == null) {
                                    it.matches
                                } else {
                                    it.matches + Proposal(
                                        song = song,
                                        match = match
                                    )
                                }
                            )
                        }
                    }
                }
            }.joinAll()
            localState.update {
                it.copy(
                    isRunning = false
                )
            }
        }
    }

    /**
     * The unsorted songs, and the sorted ones without a real album: those only get the album, and its cover.
     */
    private suspend fun songsToSort(sorted: List<Song>) =
        SongRepository.getByNotState(Song.State.Sorted).filter {
            it.state != Song.State.NotDownloaded
        } + sorted.filter {
            albumToKeep(it) == null
        }

    /**
     * Searches the songs without a proposal one by one with [RareSongs], a minute or so each, and adds what it finds
     * to the proposals; unless a lookup is running.
     */
    fun lookFurther() {
        if (isRemote) {
            LibraryTasks.send(LookFurtherCommand(true))
            return
        }
        if (job?.isActive == true) {
            return
        }
        job = scope.launch {
            val state = localState.value
            val proposed = state.proposals.mapTo(HashSet()) {
                it.song.path
            }
            val matches = state.matches.associateBy {
                it.song.path
            }
            val songs = songsToSort(SongRepository.ownSortedSongs()).filter {
                it.path !in proposed
            }
            try {
                songs.forEachIndexed { index, song ->
                    localState.update {
                        it.copy(
                            further = index to songs.size
                        )
                    }
                    val found = runCatching {
                        RareSongs.find(
                            song = song,
                            known = listOfNotNull(matches[song.path]?.match)
                        )
                    }.onFailure {
                        currentCoroutineContext().ensureActive()
                        Logger.w(it) {
                            "Looking further for ${song.path} failed"
                        }
                    }.getOrNull() ?: return@forEachIndexed
                    localState.update { state ->
                        state.copy(
                            matches = state.matches.filter {
                                it.song.path != song.path
                            } + Proposal(
                                song = song,
                                match = found,
                                isFurther = true
                            )
                        )
                    }
                }
            } finally {
                localState.update {
                    it.copy(
                        further = null
                    )
                }
            }
        }
    }

    /**
     * Ends [lookFurther]; what it found stays.
     */
    fun stopLookingFurther() {
        if (isRemote) {
            LibraryTasks.send(LookFurtherCommand(false))
        } else if (localState.value.further != null) {
            job?.cancel()
        }
    }

    /**
     * Gives each song its match's title and artist, keeps the album (without edition notes) and cover its tags name
     * (the catalog often picks a compilation instead), then files it like a manual save. Runs on when the screen is
     * left.
     */
    fun sort(proposals: List<Proposal>) {
        if (isRemote) {
            LibraryTasks.send(SortProposalsCommand(proposals.map {
                it.song.path
            }))
            return
        }
        if (localState.value.sorting != null) {
            return
        }
        localState.update {
            it.copy(
                sorting = 0 to proposals.size
            )
        }
        scope.launch {
            val library = SongRepository.getAllSongs()
            val known = library.mapTo(HashSet()) {
                it.path
            }
            allowChanges(proposals.map {
                it.song.path
            })
            proposals.forEachIndexed { index, (val song, val match) ->
                var isSaved = true
                // A song deleted since its lookup, e.g. as a duplicate, must not come back as an entry without a file
                if (song.path in known) {
                    val ownAlbum = albumToKeep(song)
                    // A sorted song only gets its album: its title and artist were chosen already
                    val isSorted = song.state == Song.State.Sorted
                    runCatching {
                        val ownArtwork = ownAlbum?.let {
                            SongRepository.getArtwork(song.path)
                        }
                        val artwork = ownArtwork ?: match.artworkUrl?.takeIf {
                            isSameSong(
                                song = song,
                                match = match
                            )
                        }?.let { url ->
                            runCatching {
                                MetadataSearch.downloadArtwork(url)
                            }.onFailure {
                                currentCoroutineContext().ensureActive()
                            }.getOrNull()
                        }
                        isSaved = MainViewModel.saveSong(
                            song = inLibrarySpelling(
                                song = song.copy(
                                    title = if (isSorted) {
                                        song.title
                                    } else {
                                        match.title
                                    },
                                    artist = if (isSorted) {
                                        song.artist
                                    } else {
                                        match.artist
                                    },
                                    album = ownAlbum ?: match.album,
                                    artwork = artwork
                                ),
                                library = library
                            ),
                            wasAsked = true
                        ) != null
                    }.onFailure {
                        currentCoroutineContext().ensureActive()
                        Logger.e(it) {
                            "Auto-sorting ${song.path} failed"
                        }
                    }
                }
                localState.update { state ->
                    state.copy(
                        // One whose file couldn't be changed can be tried again
                        matches = state.matches.filter {
                            it.song.path != song.path || !isSaved
                        },
                        sorting = index + 1 to proposals.size
                    )
                }
            }
            localState.update {
                it.copy(
                    sorting = null
                )
            }
            MainViewModel.loadSongs()
        }
    }

    /**
     * Close enough to sort without a look: a high [MetadataCandidate.score], an album, the same version (no live,
     * acoustic or remix where the file has none, and the other way round), an artist that shares a word with the
     * file's, a title that shares one too, and no credited artist the file doesn't name, unless the sound found the
     * recording and its title is the file's.
     */
    private fun isConfident(
        song: Song,
        match: MetadataCandidate,
    ): Boolean {
        if (match.score < CONFIDENT_SCORE) {
            return false
        }
        // Filed without an album, the song would sit loose in its artist's folder: a look finds it one
        if (
            albumToKeep(song) == null &&
            albumToKeep(
                song.copy(
                    album = match.album
                )
            ) == null
        ) {
            return false
        }
        if (
            !isSameVersion(
                song = song,
                match = match
            )
        ) {
            return false
        }
        val ownArtist = words(song.artist)
        if (ownArtist.isEmpty() || MetadataSearch.knownArtist(song) == null) {
            // Nothing to compare: the sound or the file name found it
            return true
        }
        val credits = match.artist.split(ARTIST_SEPARATOR)
        // The title too: "Title (Artist remix)" by someone else is still the artist's
        val matchWords = words("${match.artist} ${match.title}")
        val isUploadOfArtist = isUploadOf(
            uploader = song.artist,
            artist = credits.first()
        )
        if (
            !isUploadOfArtist &&
            ownArtist.none {
                it.length > 1 && it in matchWords
            }
        ) {
            return false
        }
        val ownWords = words("${song.fileName} ${song.title} ${song.artist} ${song.album.orEmpty()}")
        // AcoustID links one sound to several recordings, some wrongly: a title unlike the file's is another song
        val matchTitle = words(match.title.replace(IN_BRACKETS, " "))
        if (
            matchTitle.none {
                it in ownWords
            }
        ) {
            return false
        }
        // The same sound and title by the file's artist first: guests the file leaves out, as uploads often do, are
        // still this recording; someone else first is a cover
        if (
            match.soundMatch != null &&
            ownWords.containsAll(matchTitle) &&
            (
                    isUploadOfArtist ||
                            words(credits.first()).any {
                                it.length > 1 && it in ownArtist
                            }
                    )
        ) {
            return true
        }
        // Every credited artist named by the file: "Artist, Guest" is often a remix with the guest
        return credits.all { credited ->
            words(credited).any {
                it.length > 1 && it in ownWords
            }
        }
    }

    /**
     * No live, acoustic or remix version where the file has none, and the other way round.
     */
    internal fun isSameVersion(
        song: Song,
        match: MetadataCandidate,
    ): Boolean {
        // The file's artist counts too: an uploader named after a version keyword marks that version
        val ownVersions = versions(bracketed(song.fileName) + bracketed(song.title) + " " + song.artist)
        // Catalogs also write the version after a dash: "Title - Radio Edit"
        val matchVersions = versions(bracketed(match.title) + " " + match.title.substringAfter(" - ", ""))
        return ownVersions == matchVersions
    }

    /**
     * Clearly the same song, so its cover can be taken without a look: the sound matched, or the file's tags or name
     * have the same title, one of the same artists and about the same length. Half the words in common, enough to
     * offer a match, is also another song by a band with a similar name.
     */
    internal fun isSameSong(
        song: Song,
        match: MetadataCandidate,
    ): Boolean {
        if (match.soundMatch != null) {
            return true
        }
        val length = song.duration ?: 0
        val matchLength = match.durationSeconds ?: 0
        if (length > 0 && matchLength > 0 && abs(length - matchLength) > MetadataSearch.MAX_SAME_LENGTH_GAP) {
            return false
        }
        val title = titleKey(match.title)
        val artists = artistKeys(match.artist)
        return song.guesses().any { guess ->
            titleKey(guess.title) == title && artistKeys(guess.artist).any {
                it in artists
            }
        }
    }

    /**
     * Clearly another song than [song], so its cover is wrong there. Not the opposite of [isSameSong]: another version,
     * spelling, length or album edition, or an uploader named after the artist, may still have the right cover.
     */
    internal fun isAnotherSong(
        song: Song,
        match: MetadataCandidate,
    ): Boolean {
        val guesses = song.guesses()
        val title = titleKey(match.title.replace(IN_BRACKETS, " "))
        val isSameTitle = guesses.any {
            titleKey(it.title.replace(IN_BRACKETS, " ")) == title
        }
        val artists = artistKeys(match.artist)
        val isSameArtist = guesses.any { guess ->
            artistKeys(guess.artist).any {
                it in artists
            }
        }
        return if (isSameArtist) {
            val length = song.duration ?: 0
            val matchLength = match.durationSeconds ?: 0
            // The same length too: a title spelled differently, like "Going" and "Goin'"
            val isSameLength = length > 0 && abs(length - matchLength) <= MetadataSearch.MAX_SAME_LENGTH_GAP
            !isSameTitle && !isSameLength && MetadataSearch.similarity(
                a = albumToKeep(song),
                b = match.album
            ) < MetadataSearch.MIN_TITLE_SIMILARITY
        } else {
            !isSameTitle || !isUploadOf(
                uploader = song.artist,
                artist = match.artist.split(ARTIST_SEPARATOR).first()
            )
        }
    }

    private fun titleKey(title: String) = spellingKey(MetadataSearch.clean(plainTitle(title)))

    private fun artistKeys(artist: String) = artist.split(ARTIST_SEPARATOR).map {
        spellingKey(it.trim().lowercase().removePrefix("the "))
    }.filterTo(HashSet()) {
        it.isNotEmpty()
    }

    /**
     * [nameKey] without accents; a name of symbols only, like "░ ▒ ▓ █", is its own.
     */
    private fun spellingKey(name: String) = nameKey(
        composed(name).lowercase().map {
            ACCENTS[it] ?: it
        }.joinToString("")
    ).ifEmpty {
        name.trim()
    }

    /**
     * The song's album unless it's the "Music" folder an import wrote into the tag: sorting keeps it.
     */
    fun albumToKeep(song: Song) = albumOf(song)?.takeUnless {
        it.equals(
            other = "Music",
            ignoreCase = true
        )
    }

    /**
     * An uploader named after the artist, like "ArtistMusic" or "artistlive"; "$" reads "s", as in stylized names.
     */
    private fun isUploadOf(
        uploader: String,
        artist: String,
    ): Boolean {
        val squashed = squash(artist)
        // Shorter names turn up inside unrelated ones
        return squashed.length >= 4 && squashed in squash(uploader)
    }

    private fun squash(text: String) = composed(text).lowercase()
        .replace('$', 's')
        .filter(Char::isLetterOrDigit)

    // Only words in brackets name a version: "Live" in a title is just a word
    private fun bracketed(text: String) = IN_BRACKETS.findAll(text).joinToString(" ") {
        it.value
    }

    private fun versions(text: String) = words(text).map {
        if (it == "remix") {
            "mix"
        } else {
            it
        }
    }.filterTo(HashSet()) {
        it in VERSION_WORDS
    }

    /**
     * Lower case words without accents or dots, so "Mötley" is "motley" and "A.B.C." is "abc".
     */
    private fun words(text: String) = composed(text).lowercase()
        .filter {
            it != '.' && it != '\'' && it != '’'
        }.map {
            ACCENTS[it] ?: it.takeIf(Char::isLetterOrDigit) ?: ' '
        }.joinToString("")
        .split(' ')
        .filterTo(HashSet()) {
            it.isNotEmpty()
        }
}
