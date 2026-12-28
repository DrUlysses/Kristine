package dr.ulysses.entities

import dr.ulysses.Logger
import dr.ulysses.api.internal.*
import dr.ulysses.models.MainViewModel
import dr.ulysses.network.NetworkManager
import dr.ulysses.ui.elements.count
import dr.ulysses.ui.elements.songs
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Syncs this device with the connected Kristine server, one way or both: copies the songs and playlists missing on
 * one side, and sorts each side's unsorted songs with the other side's sorted copies, found by name or sound.
 */
object Sync {
    /**
     * [pulls] changes this device, [pushes] the server.
     */
    enum class Direction(
        val label: String,
        val pulls: Boolean,
        val pushes: Boolean,
    ) {
        FromServer(
            label = "From server",
            pulls = true,
            pushes = false
        ),
        ToServer(
            label = "To server",
            pulls = false,
            pushes = true
        ),
        Both(
            label = "Both",
            pulls = true,
            pushes = true
        );

        /**
         * Whether a choice that changes this device ([pulls]) or the server ([pushes]) can run; leaving is always
         * possible.
         */
        fun allows(
            pulls: Boolean,
            pushes: Boolean,
        ) = !pulls && !pushes || pulls && this.pulls || pushes && this.pushes
    }

    /**
     * What a song sorted on both sides, with different tags, becomes.
     */
    enum class Choice(
        val label: String,
        val pulls: Boolean,
        val pushes: Boolean,
    ) {
        Leave(
            label = "Leave",
            pulls = false,
            pushes = false
        ),
        Server(
            label = "Server's",
            pulls = true,
            pushes = false
        ),
        Mine(
            label = "Mine",
            pulls = false,
            pushes = true
        ),
    }

    /**
     * What a playlist with the same name but different songs on both sides becomes; the side [Direction] doesn't
     * change keeps its playlist.
     */
    enum class PlaylistStrategy(
        val label: String,
        val pulls: Boolean,
        val pushes: Boolean,
    ) {
        Leave(
            label = "Leave",
            pulls = false,
            pushes = false
        ),
        KeepBoth(
            label = "Keep both",
            pulls = true,
            pushes = true
        ),
        AddMissing(
            label = "Add missing songs",
            pulls = true,
            pushes = true
        ),
        UseServer(
            label = "Replace with server's",
            pulls = true,
            pushes = false
        ),
        UseMine(
            label = "Replace with mine",
            pulls = false,
            pushes = true
        ),
    }

    data class Match(
        val own: Song,
        val server: Song,
    )

    /**
     * A playlist on each side, with its songs; null on the side that doesn't have it.
     */
    data class PlaylistPair(
        val name: String,
        val own: Playlist?,
        val server: Playlist?,
    )

    data class State(
        /**
         * What runs now, with its progress; null when nothing does.
         */
        val step: String? = null,
        val done: Int = 0,
        val total: Int = 0,
        val direction: Direction = Direction.FromServer,
        val copySongs: Boolean = true,
        val sortSongs: Boolean = true,
        /**
         * This device's unsorted songs with the server's sorted copies.
         */
        val sortHere: List<Match> = emptyList(),
        /**
         * The server's unsorted songs with this device's sorted copies.
         */
        val sortThere: List<Match> = emptyList(),
        val missingHere: List<Song> = emptyList(),
        val missingThere: List<Song> = emptyList(),
        /**
         * Sorted on both sides, with different title, artist or album.
         */
        val different: List<Match> = emptyList(),
        /**
         * A proposed choice for songs of [different], by their path here.
         */
        val suggestions: Map<String, SortSuggestion> = emptyMap(),
        /**
         * Missing on one side, or with different songs.
         */
        val playlists: List<PlaylistPair> = emptyList(),
        val isCompared: Boolean = false,
        /**
         * What the last sync did, or why it couldn't.
         */
        val result: String? = null,
    ) {
        /**
         * How much the chosen direction and switches can do.
         */
        val todo = different.size + playlists.count {
            it.own == null && direction.pulls ||
                    it.server == null && direction.pushes ||
                    it.own != null && it.server != null
        } + listOf(
            sortHere.takeIf {
                sortSongs && direction.pulls
            },
            sortThere.takeIf {
                sortSongs && direction.pushes
            },
            missingHere.takeIf {
                copySongs && direction.pulls
            },
            missingThere.takeIf {
                copySongs && direction.pushes
            },
        ).sumOf {
            it.orEmpty().size
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val state: StateFlow<State>
        field = MutableStateFlow(State())
    private val writing = Mutex()

    // The files being downloaded: two songs may aim at one, and written together both would pass its check
    private val claimedFiles = HashSet<String>()
    private var job: Job? = null

    // Why the last song that failed did, for the summary
    private var copyFailure: String? = null
    private const val PARALLEL_COPIES = 3

    fun setDirection(direction: Direction) = state.update {
        it.copy(
            direction = direction
        )
    }

    fun setCopySongs(copy: Boolean) = state.update {
        it.copy(
            copySongs = copy
        )
    }

    fun setSortSongs(sort: Boolean) = state.update {
        it.copy(
            sortSongs = sort
        )
    }

    /**
     * Finds what each side can take from the other, also right after connecting; the fingerprints of songs whose names
     * match nothing are compared too.
     */
    fun compare() {
        if (!begin("Reading both libraries")) {
            return
        }
        // E.g. Firefox only reads the music folder
        if (!canChangeFiles.value) {
            setDirection(Direction.ToServer)
        }
        job = scope.launch {
            compareNow()
        }
    }

    /**
     * Proposes a choice for each song sorted differently, settled for both libraries (see [SortSuggestions]).
     */
    fun suggest() {
        if (!begin("Suggesting choices")) {
            return
        }
        job = scope.launch {
            runCatching {
                val own = SongRepository.ownSongs()
                val server = LibraryClient.request<Unit, List<Song>>(
                    route = LibraryRoutes.SONGS,
                    body = Unit
                )
                val suggestions = SortSuggestions.suggest(
                    different = state.value.different,
                    library = (own + server).filter {
                        it.state == Song.State.Sorted
                    }
                )
                state.update {
                    it.copy(
                        step = null,
                        suggestions = suggestions
                    )
                }
            }.onFailure { error ->
                currentCoroutineContext().ensureActive()
                Logger.e(error) {
                    "Suggesting choices failed"
                }
                state.update {
                    it.copy(
                        step = null,
                        result = "Couldn't suggest: ${error.message}"
                    )
                }
            }
        }
    }

    /**
     * Forgets the comparison, as the connection ended.
     */
    fun reset() {
        job?.cancel()
        state.update {
            State(
                direction = it.direction,
                copySongs = it.copySongs,
                sortSongs = it.sortSongs
            )
        }
    }

    /**
     * Runs what the direction and switches allow: sorts the matched songs on both sides, copies [download] here and
     * [upload] to the server, resolves the differing songs by [choices] (by this device's path) and playlists by
     * [strategies] (by name), and copies the playlists named in [copyPlaylists]. Compares again afterward.
     */
    fun sync(
        download: List<Song>,
        upload: List<Song>,
        choices: Map<String, Choice>,
        strategies: Map<String, PlaylistStrategy>,
        copyPlaylists: Set<String>,
    ) {
        val current = state.value
        if (!begin("Preparing")) {
            return
        }
        val direction = current.direction
        val chosen = current.different.groupBy {
            choices[it.own.path]?.takeIf { choice ->
                direction.allows(
                    pulls = choice.pulls,
                    pushes = choice.pushes
                )
            } ?: Choice.Leave
        }
        val sortHere = current.sortHere.takeIf {
            current.sortSongs && direction.pulls
        }.orEmpty() + chosen[Choice.Server].orEmpty()
        val sortThere = current.sortThere.takeIf {
            current.sortSongs && direction.pushes
        }.orEmpty() + chosen[Choice.Mine].orEmpty()
        val downloads = download.takeIf {
            current.copySongs && direction.pulls
        }.orEmpty()
        val uploads = upload.takeIf {
            current.copySongs && direction.pushes
        }.orEmpty()
        val playlists = current.playlists.mapNotNull { pair ->
            val strategy = if (pair.own == null || pair.server == null) {
                PlaylistStrategy.KeepBoth.takeIf {
                    pair.name in copyPlaylists
                }
            } else {
                strategies[pair.name]?.takeIf {
                    it != PlaylistStrategy.Leave
                }
            }
            strategy?.let {
                pair to it
            }
        }
        job = scope.launch {
            val result = runCatching {
                if (direction.pulls) {
                    allowChanges(sortHere.map {
                        it.own.path
                    })
                }
                val sortedHere = each(
                    step = "Sorting here",
                    items = sortHere,
                    action = ::sortHere
                )
                val sortedThere = each(
                    step = "Sorting on the server",
                    items = sortThere
                ) {
                    sortThere(it)
                    true
                }
                copyFailure = null
                val root = musicFolder()
                // A few at a time: one request at a time leaves the network idle between small files. Not more, as
                // each song is held in memory until written
                val downloaded = each(
                    step = "Downloading",
                    items = downloads,
                    parallel = PARALLEL_COPIES
                ) {
                    root != null && downloadHere(
                        song = it,
                        root = root
                    )
                }
                val uploaded = each(
                    step = "Sending",
                    items = uploads,
                    parallel = PARALLEL_COPIES,
                    action = ::uploadThere
                )
                val skipped = syncPlaylists(
                    playlists = playlists,
                    direction = direction
                )
                syncTags(direction)
                summary(
                    sortedHere = sortedHere,
                    sortedThere = sortedThere,
                    downloaded = downloaded to downloads.size,
                    uploaded = uploaded to uploads.size,
                    playlists = playlists.size,
                    skipped = skipped
                )
            }.onFailure {
                currentCoroutineContext().ensureActive()
                Logger.e(it) {
                    "Sync stopped"
                }
            }.getOrElse {
                "Sync stopped: ${it.message}"
            }
            state.update {
                it.copy(
                    result = result
                )
            }
            if (NetworkManager.isConnected.value) {
                progress(
                    step = "Reading both libraries",
                    total = 0
                )
                compareNow()
            } else {
                state.update {
                    it.copy(
                        step = null,
                        isCompared = false
                    )
                }
            }
        }
    }

    /**
     * Marks [step] as running; false when something runs already, so a second tap starts nothing.
     */
    private fun begin(step: String): Boolean {
        var began = false
        state.update {
            began = it.step == null
            if (began) {
                it.copy(
                    step = step,
                    done = 0,
                    total = 0
                )
            } else {
                it
            }
        }
        return began
    }

    private suspend fun compareNow() {
        runCatching {
            val own = SongRepository.ownSongs().filter {
                it.state != Song.State.NotDownloaded
            }
            // Not LibraryClient.allSongs(): an empty library on a failed call would look like nothing to do
            val server = LibraryClient.request<Unit, List<Song>>(
                route = LibraryRoutes.SONGS,
                body = Unit
            ).filter {
                it.state != Song.State.NotDownloaded
            }
            val [ownSorted, ownUnsorted] = own.partition {
                it.state == Song.State.Sorted
            }
            val [serverSorted, serverUnsorted] = server.partition {
                it.state == Song.State.Sorted
            }
            val sortHere = sortMatches(
                unsorted = ownUnsorted,
                sorted = serverSorted
            ) {
                serverSameSound(it)
            }.map { [unsorted, sorted] ->
                Match(
                    own = unsorted,
                    server = sorted
                )
            }
            val sortThere = sortMatches(
                unsorted = serverUnsorted,
                sorted = ownSorted
            ) {
                ownSameSound(
                    songs = it,
                    sorted = ownSorted
                )
            }.map { [unsorted, sorted] ->
                Match(
                    own = sorted,
                    server = unsorted
                )
            }
            // A song paired for sorting has its copy on the other side, found by sound
            val sortedHere = (sortHere + sortThere).mapTo(HashSet()) {
                it.server.path
            }
            val sortedThere = (sortHere + sortThere).mapTo(HashSet()) {
                it.own.path
            }
            val missingHere = unmatched(
                songs = server.filter {
                    it.path !in sortedHere
                },
                library = own
            ) {
                ownSameSound(
                    songs = it,
                    sorted = own
                )
            }
            val missingThere = unmatched(
                songs = own.filter {
                    it.path !in sortedThere
                },
                library = server
            ) {
                serverSameSound(it)
            }
            val different = ownSorted.zip(
                SongRepository.findMatches(
                    songs = ownSorted,
                    library = serverSorted
                )
            ).mapNotNull { [song, match] ->
                match?.takeIf {
                    !isTaggedAlike(
                        a = it,
                        b = song
                    )
                }?.let {
                    Match(
                        own = song,
                        server = it
                    )
                }
            }
            val playlists = comparePlaylists(own)
            currentCoroutineContext().ensureActive()
            state.update {
                it.copy(
                    step = null,
                    sortHere = sortHere,
                    sortThere = sortThere,
                    missingHere = missingHere,
                    missingThere = missingThere,
                    different = different,
                    suggestions = emptyMap(),
                    playlists = playlists,
                    isCompared = true
                )
            }
        }.onFailure {
            currentCoroutineContext().ensureActive()
            Logger.e(it) {
                "Comparing with the server failed"
            }
            state.update { state ->
                state.copy(
                    step = null,
                    isCompared = false,
                    result = "Couldn't compare with the server: ${it.message}"
                )
            }
        }
    }

    private fun isTaggedAlike(
        a: Song,
        b: Song,
    ) = looksSame(
        a = a.title,
        b = b.title
    ) && looksSame(
        a = a.artist,
        b = b.artist
    ) && looksSame(
        a = a.album,
        b = b.album
    )

    /**
     * Each of [unsorted] with its copy among [sorted], by name, else by [bySound]; one copy sorts only one song.
     */
    private suspend fun sortMatches(
        unsorted: List<Song>,
        sorted: List<Song>,
        bySound: suspend (List<Song>) -> Map<String, Song>,
    ): List<Pair<Song, Song>> {
        val byName = unsorted.zip(
            SongRepository.findMatches(
                songs = unsorted,
                library = sorted
            )
        )
        val sound = bySound(byName.filter {
            it.second == null
        }.map {
            it.first
        })
        return byName.mapNotNull { [song, match] ->
            (match ?: sound[song.path])?.let {
                song to it
            }
        }.distinctBy {
            it.second.path
        }
    }

    /**
     * Those of [songs] with no copy in [library], by name, nor by [bySound].
     */
    private suspend fun unmatched(
        songs: List<Song>,
        library: List<Song>,
        bySound: suspend (List<Song>) -> Map<String, Song>,
    ): List<Song> {
        val byName = songs.zip(
            SongRepository.findMatches(
                songs = songs,
                library = library
            )
        ).filter {
            it.second == null
        }.map {
            it.first
        }
        val sound = bySound(byName)
        return byName.filter {
            it.path !in sound
        }
    }

    /**
     * The playlists missing on one side or with different songs, each with its songs.
     */
    private suspend fun comparePlaylists(own: List<Song>): List<PlaylistPair> {
        val ownPlaylists = PlaylistRepository.getAllPlaylists(
            onThisDevice = true
        ).associateBy {
            it.name
        }
        val serverPlaylists = LibraryClient.request<Unit, List<Playlist>>(
            route = LibraryRoutes.PLAYLISTS,
            body = Unit
        ).associateBy {
            it.name
        }
        return (ownPlaylists.keys + serverPlaylists.keys).sorted().mapNotNull { name ->
            val ownPlaylist = ownPlaylists[name]?.copy(
                songs = PlaylistRepository.getPlaylistSongs(
                    playlistName = name,
                    onThisDevice = true
                )
            )
            val serverPlaylist = serverPlaylists[name]?.copy(
                songs = LibraryClient.request(
                    route = LibraryRoutes.PLAYLIST_SONGS,
                    body = name
                )
            )
            val isSame = ownPlaylist != null && serverPlaylist != null && SongRepository.findMatches(
                songs = serverPlaylist.songs,
                library = own
            ).map {
                it?.path
            } == ownPlaylist.songs.map {
                it.path
            }
            PlaylistPair(
                name = name,
                own = ownPlaylist,
                server = serverPlaylist
            ).takeUnless {
                isSame
            }
        }
    }

    /**
     * Runs [action] on each of [items], [parallel] at a time, as [step]; returns how many succeeded. Stops the whole
     * sync when the connection ends.
     */
    private suspend fun <T> each(
        step: String,
        items: List<T>,
        parallel: Int = 1,
        action: suspend (T) -> Boolean,
    ): Int {
        progress(
            step = step,
            total = items.size
        )
        return items.mapParallel(
            parallel = parallel,
            onDone = ::progressDone
        ) { item ->
            check(NetworkManager.isConnected.value) {
                "The connection to the server ended"
            }
            runCatching {
                action(item)
            }.onFailure {
                currentCoroutineContext().ensureActive()
                if (it is UnsupportedOperationException) {
                    throw it
                }
                copyFailure = it.message
                Logger.e(it) {
                    "$step failed for $item"
                }
            }.getOrDefault(false)
        }.count {
            it
        }
    }

    private fun summary(
        sortedHere: Int,
        sortedThere: Int,
        downloaded: Pair<Int, Int>,
        uploaded: Pair<Int, Int>,
        playlists: Int,
        skipped: Int,
    ) = buildList {
        add("Sorted ${songs(sortedHere)} here and ${songs(sortedThere)} on the server")
        add("downloaded ${songs(downloaded.first)}, sent ${songs(uploaded.first)}")
        if (playlists > 0) {
            add(
                "updated ${
                    count(
                        number = playlists,
                        one = "playlist",
                        many = "playlists"
                    )
                }"
            )
        }
        val failed = downloaded.second - downloaded.first + uploaded.second - uploaded.first
        if (failed > 0) {
            val reason = copyFailure?.removeSuffix(".") ?: "a file of that name is there already"
            add("${songs(failed)} couldn't be copied: $reason")
        }
        if (skipped > 0) {
            add("${songs(skipped)} of the playlists aren't on the receiving side and were left out")
        }
    }.joinToString(
        separator = ", ",
        postfix = "."
    )

    private fun progress(
        step: String,
        total: Int,
    ) = state.update {
        it.copy(
            step = step,
            done = 0,
            total = total
        )
    }

    private fun progressDone(done: Int) = state.update {
        it.copy(
            done = done
        )
    }

    /**
     * The server's sorted song for each of [songs] that sounds the same, by path; songs that can't be decoded are
     * left out.
     */
    private suspend fun serverSameSound(songs: List<Song>): Map<String, Song> {
        progress(
            step = "Comparing the sound of",
            total = songs.size
        )
        // Each print decodes two minutes of audio; a few at a time keep the machine responsive
        val prints = songs.mapParallel(
            parallel = PARALLEL_FINGERPRINTS,
            onDone = ::progressDone
        ) { song ->
            SongFingerprints.of(song.path)?.let {
                song.path to it
            }
        }.filterNotNull()
        // A few at a time: each request carries the prints, about 8 KB per song
        return prints.chunked(20).flatMap { chunk ->
            chunk.map {
                it.first
            }.zip(
                LibraryClient.sameSound(chunk.map {
                    it.second
                })
            )
        }.mapNotNull { [path, match] ->
            match?.let {
                path to it
            }
        }.toMap()
    }

    /**
     * This device's song among [sorted] for each of the server's [songs] that sounds the same, by the server's path.
     */
    // shortcut: one request per server song, and the server computes missing prints; add a batch route if servers
    // have many unsorted songs
    private suspend fun ownSameSound(
        songs: List<Song>,
        sorted: List<Song>,
    ): Map<String, Song> {
        // E.g. a new phone: the server would compute the prints of its whole library for nothing
        if (sorted.isEmpty()) {
            return emptyMap()
        }
        SongFingerprints.fillInFor(
            songs = songs,
            library = sorted
        ) { done, total ->
            state.update {
                it.copy(
                    step = "Comparing the sound of",
                    done = done,
                    total = total
                )
            }
        }
        progress(
            step = "Comparing the sound of the server's",
            total = songs.size
        )
        val stored = SongRepository.fingerprints()
        return songs.mapParallel(
            parallel = PARALLEL_FINGERPRINTS,
            onDone = ::progressDone
        ) { song ->
            LibraryClient.rawFingerprint(song.path)?.let { print ->
                SongFingerprints.sameSound(
                    print = print,
                    songs = sorted,
                    stored = stored
                )
            }?.let {
                song.path to it
            }
        }.filterNotNull().toMap()
    }

    /**
     * The server's title, artist, album and cover for [Match.own], filed like a manual save.
     */
    private suspend fun sortHere(match: Match): Boolean {
        val server = LibraryClient.songByPath(match.server.path) ?: match.server
        return MainViewModel.saveSong(
            song = match.own.copy(
                title = server.title,
                artist = server.artist,
                album = server.album,
                // Null keeps this device's own cover
                artwork = server.artwork
            ),
            onThisDevice = true,
            wasAsked = true
        ) != null
    }

    /**
     * This device's title, artist, album and cover for [Match.server], filed there like a manual save.
     */
    private suspend fun sortThere(match: Match) {
        LibraryClient.request<SaveRequest, Song>(
            route = LibraryRoutes.SONG_SAVE,
            body = SaveRequest(
                song = match.server.copy(
                    title = match.own.title,
                    artist = match.own.artist,
                    album = match.own.album,
                    // Null keeps the server's own cover
                    artwork = SongRepository.getArtwork(match.own.path)
                ),
                sort = true
            )
        )
    }

    /**
     * The server's file where a sorted song belongs, or at the top of [root] when the server hasn't sorted it.
     */
    private suspend fun downloadHere(
        song: Song,
        root: String,
    ): Boolean {
        val extension = song.path.substringAfterLast('.')
        val file = if (song.state == Song.State.Sorted) {
            target(
                root = root,
                song = song.copy(
                    path = "song.$extension"
                )
            )
        } else {
            "${root.trimEnd('/')}/${song.fileName}.$extension"
        }
        val claimed = writing.withLock {
            claimedFiles.add(file)
        }
        if (!claimed) {
            return false
        }
        val written = try {
            NetworkManager.downloadSong(song.path) {
                writeSongFile(
                    file = file,
                    content = it
                )
            }
        } finally {
            withContext(NonCancellable) {
                writing.withLock {
                    claimedFiles.remove(file)
                }
            }
        }
        val path = written ?: return false
        val server = LibraryClient.songByPath(song.path) ?: song
        SongRepository.upsert(
            server.copy(
                path = path
            )
        )
        return true
    }

    /**
     * This device's [song] in the server's library with its tags; a sorted one is filed there like a manual save.
     */
    private suspend fun uploadThere(song: Song): Boolean {
        val body = songFileBody(song.path) ?: return false
        val path = NetworkManager.uploadSong(
            song = song,
            body = body
        ) ?: return false
        if (song.state == Song.State.Sorted) {
            sortThere(
                Match(
                    own = song,
                    server = song.copy(
                        path = path,
                        state = Song.State.Unsorted
                    )
                )
            )
        }
        return true
    }

    /**
     * For each song sorted on both sides, the user's own tag edits go to the side [direction] changes, and a side
     * without tags here takes the server's. The server tags its own songs, so the AI's words aren't sent there.
     */
    private suspend fun syncTags(direction: Direction) {
        progress(
            step = "Syncing tags",
            total = 0
        )
        val ownSorted = SongRepository.ownSongs().filter {
            it.state == Song.State.Sorted
        }
        val serverSorted = LibraryClient.request<Unit, List<Song>>(
            route = LibraryRoutes.SONGS,
            body = Unit
        ).filter {
            it.state == Song.State.Sorted
        }
        val ownTags = TagRepository.ownAll()
        val serverTags = LibraryClient.request<Unit, Map<String, List<SongTag>>>(
            route = LibraryRoutes.TAGS_ALL,
            body = Unit
        )
        val pairs = ownSorted.zip(
            SongRepository.findMatches(
                songs = ownSorted,
                library = serverSorted
            )
        )
        pairs.forEach { [own, server] ->
            server ?: return@forEach
            check(NetworkManager.isConnected.value) {
                "The connection to the server ended"
            }
            val here = ownTags[own.path].orEmpty()
            val there = serverTags[server.path].orEmpty()
            if (direction.pulls) {
                there.filter { tag ->
                    tag.isUser && here.none {
                        it.isUser && it.word == tag.word
                    }
                }.forEach {
                    TagRepository.ownEdit(
                        TagEdit(
                            path = own.path,
                            word = it.word,
                            add = !it.isRemoved
                        )
                    )
                }
                if (here.isEmpty()) {
                    TagRepository.addAi(
                        path = own.path,
                        words = there.filter {
                            !it.isUser
                        }.map {
                            it.word
                        }
                    )
                }
            }
            if (direction.pushes) {
                here.filter { tag ->
                    tag.isUser && there.none {
                        it.isUser && it.word == tag.word
                    }
                }.forEach {
                    LibraryClient.editTag(
                        TagEdit(
                            path = server.path,
                            word = it.word,
                            add = !it.isRemoved
                        )
                    )
                }
            }
        }
    }

    /**
     * Applies each pair's strategy on the sides [direction] changes, with both libraries read anew so the songs
     * copied just now count; returns how many songs were left out as the receiving side doesn't have them.
     */
    private suspend fun syncPlaylists(
        playlists: List<Pair<PlaylistPair, PlaylistStrategy>>,
        direction: Direction,
    ): Int {
        if (playlists.isEmpty()) {
            return 0
        }
        progress(
            step = "Saving playlists",
            total = playlists.size
        )
        val ownLibrary = SongRepository.ownSongs()
        val serverLibrary = LibraryClient.request<Unit, List<Song>>(
            route = LibraryRoutes.SONGS,
            body = Unit
        )
        val ownNames = PlaylistRepository.getAllPlaylists(
            onThisDevice = true
        ).mapTo(HashSet()) {
            it.name
        }
        val serverNames = LibraryClient.request<Unit, List<Playlist>>(
            route = LibraryRoutes.PLAYLISTS,
            body = Unit
        ).mapTo(HashSet()) {
            it.name
        }
        var skipped = 0
        playlists.forEachIndexed { index, [pair, strategy] ->
            check(NetworkManager.isConnected.value) {
                "The connection to the server ended"
            }
            // Read anew: the sorts before moved songs, and the playlists followed them
            val own = pair.own?.copy(
                songs = PlaylistRepository.getPlaylistSongs(
                    playlistName = pair.name,
                    onThisDevice = true
                )
            )
            val server = pair.server?.copy(
                songs = LibraryClient.request(
                    route = LibraryRoutes.PLAYLIST_SONGS,
                    body = pair.name
                )
            )
            if (server != null && (own == null || strategy.pulls) && direction.pulls) {
                val copies = SongRepository.findMatches(
                    songs = server.songs,
                    library = ownLibrary
                )
                skipped += copies.count {
                    it == null
                }
                merged(
                    receiving = own,
                    giving = server.copy(
                        songs = copies.filterNotNull()
                    ),
                    strategy = strategy,
                    copyName = freeName(
                        name = "${pair.name} (server)",
                        taken = ownNames
                    )
                )?.let { [playlist, oldName] ->
                    PlaylistRepository.save(
                        playlist = playlist,
                        oldName = oldName,
                        onThisDevice = true
                    )
                }
            }
            if (own != null && (server == null || strategy.pushes) && direction.pushes) {
                val copies = SongRepository.findMatches(
                    songs = own.songs,
                    library = serverLibrary
                )
                skipped += copies.count {
                    it == null
                }
                merged(
                    receiving = server,
                    giving = own.copy(
                        songs = copies.filterNotNull()
                    ),
                    strategy = strategy,
                    copyName = freeName(
                        name = "${pair.name} (client)",
                        taken = serverNames
                    )
                )?.let { [playlist, oldName] ->
                    LibraryClient.savePlaylist(
                        PlaylistSaveRequest(
                            playlist = playlist,
                            oldName = oldName
                        )
                    )
                }
            }
            progressDone(index + 1)
        }
        return skipped
    }

    /**
     * The playlist [strategy] makes of [receiving] and [giving], whose songs are already the receiving side's, with
     * the name it replaces; null to leave it. A playlist the receiving side lacks is copied as it is.
     */
    private fun merged(
        receiving: Playlist?,
        giving: Playlist,
        strategy: PlaylistStrategy,
        copyName: String,
    ): Pair<Playlist, String?>? = when {
        receiving == null -> giving to null
        strategy == PlaylistStrategy.KeepBoth -> giving.copy(
            name = copyName
        ) to null

        strategy == PlaylistStrategy.AddMissing -> receiving.copy(
            songs = (receiving.songs + giving.songs).distinctBy {
                it.path
            }
        ) to receiving.name

        strategy == PlaylistStrategy.Leave -> null
        else -> giving to receiving.name
    }

    /**
     * [name], or with a number when [taken] has it already: "Name (server) 2".
     */
    private fun freeName(
        name: String,
        taken: Set<String>,
    ) = generateSequence(1) {
        it + 1
    }.map {
        if (it == 1) {
            name
        } else {
            "$name $it"
        }
    }.first {
        it !in taken
    }
}
