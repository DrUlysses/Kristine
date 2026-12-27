package dr.ulysses.entities

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOne
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dr.ulysses.Logger
import dr.ulysses.api.external.MetadataSearch
import dr.ulysses.api.internal.*
import dr.ulysses.database.Database
import dr.ulysses.database.SharedDatabase
import dr.ulysses.database.SongQueries
import dr.ulysses.entities.base.Searchable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import kotlin.math.abs
import dr.ulysses.database.Song as SongRow

/**
 * Song entity, used for internal representation of songs.
 *
 * @param path URL if remote, path if local. Primary key
 * @param duration Duration of the song in seconds
 */
@Serializable
data class Song(
    val path: String,
    val title: String,
    val album: String? = null,
    val artist: String,
    val artwork: ByteArray? = null,
    val duration: Int? = null,
    val state: State = State.Downloaded,
    val playlists: List<Playlist> = emptyList(),
) : Searchable {
    /**
     * The file's name without its folder and extension.
     */
    @Transient
    val fileName = path.substringAfterLast('/').substringBeforeLast('.')

    @Serializable
    enum class State {
        Downloaded,
        Sorted,
        Unsorted,
        NotDownloaded;

        companion object {
            fun fromString(value: String?) = entries.find {
                it.name == value
            } ?: Downloaded
        }
    }

    // Identity is the metadata, not the artwork bytes or the state
    override fun equals(other: Any?): Boolean =
        other is Song &&
                path == other.path &&
                title == other.title &&
                album == other.album &&
                artist == other.artist

    override fun hashCode(): Int {
        var result = path.hashCode()
        result = 31 * result + title.hashCode()
        result = 31 * result + album.hashCode()
        result = 31 * result + artist.hashCode()
        return result
    }
}

object SongRepository : KoinComponent {
    private val sharedDatabase: SharedDatabase by inject()

    // How much the length of a lost entry and its copy under another title may differ
    private const val MAX_COPY_GAP_SECONDS = 2

    private val IN_BRACKETS = Regex("""[(\[][^)\]]*[)\]]""")

    /**
     * Brings the library in line with a scan without creating duplicates. A known song always keeps its
     * edits, artwork, state and playlists:
     * - its file is gone: it takes the path of the scanned file with the same name and the most matching
     *   parent folders. If that file already has an entry, the entry only makes way when the scan itself
     *   created it (Downloaded, in no playlist); otherwise both stay for the user to resolve.
     * - no unique match: it becomes [Song.State.NotDownloaded]
     * - its file is back: NotDownloaded becomes Downloaded
     * New files are added, except the ones the user removed from the library.
     */
    suspend fun syncWithScan(found: List<Song>) = sharedDatabase { db ->
        val songs = db.songQueries
        val removed = db.removedPathQueries.selectAll().awaitAsList().toHashSet()
        val scanned = found.filter {
            it.path !in removed
        }
        songs.transaction {
            val stored = songs.selectPathStates().awaitAsList().associate {
                it.path to Song.State.fromString(it.state)
            }
            val scannedPaths = scanned.mapTo(HashSet()) {
                it.path
            }
            val scannedByName = scanned.groupBy(
                keySelector = {
                    fileName(it.path)
                },
                valueTransform = {
                    it.path
                }
            )
            val claimed = HashSet<String>()
            // Entries with a file, by their own tags: also files the scan skips, like ones whose length the system
            // can't read. Loaded at the first lost entry
            var present: List<Song>? = null

            suspend fun present() = present ?: songs.selectNames().awaitAsList().filter {
                it.path in scannedPaths || fileExists(it.path)
            }.map {
                Song(
                    path = it.path,
                    title = it.title,
                    artist = it.artist,
                    duration = it.duration?.toInt()
                )
            }.also {
                present = it
            }

            suspend fun makesWay(path: String) = stored[path] == Song.State.Downloaded &&
                    db.playlistSongQueries.countBySong(path).awaitAsOne() == 0L

            val scannedByLowercase = scannedPaths.associateBy {
                it.lowercase()
            }
            for ((path, state) in stored) {
                // Where names ignore case, MediaStore may know the file only in another spelling (after a case-only
                // move) and denies the app this one: the entry takes the scan's spelling
                val respelled = scannedByLowercase[path.lowercase()]?.takeIf {
                    path !in scannedPaths &&
                            it !in claimed &&
                            (it !in stored || makesWay(it))
                }
                if (respelled == null && (path in scannedPaths || fileExists(path))) {
                    if (state == Song.State.NotDownloaded) {
                        songs.updateState(
                            state = Song.State.Downloaded.name,
                            path = path
                        )
                    }
                    continue
                }
                val target = respelled ?: closestPath(
                    path = path,
                    candidates = scannedByName[fileName(path)].orEmpty()
                )?.takeIf {
                    it !in claimed && (it !in stored || makesWay(it))
                }
                if (target == null) {
                    // Filed under another name (sorting renames), its present copy takes its place and its playlists
                    val copy = songs.getOrNull(path).awaitAsOneOrNull()?.let {
                        copyOf(
                            lost = it.toSong(),
                            present = present()
                        )
                    }
                    if (copy != null) {
                        db.playlistSongQueries.moveSong(
                            newPath = copy.path,
                            oldPath = path
                        )
                        db.songTagQueries.moveSong(
                            newPath = copy.path,
                            oldPath = path
                        )
                        songs.deleteByPath(path)
                        continue
                    }
                    if (state != Song.State.NotDownloaded) {
                        songs.updateState(
                            state = Song.State.NotDownloaded.name,
                            path = path
                        )
                    }
                    continue
                }
                claimed += target
                if (target in stored) {
                    songs.deleteByPath(target)
                }
                songs.updatePath(
                    newPath = target,
                    oldPath = path
                )
                if (state == Song.State.NotDownloaded) {
                    songs.updateState(
                        state = Song.State.Downloaded.name,
                        path = target
                    )
                }
            }
            // Where names ignore case (Android, Windows, macOS), paths differing only in case are one file: MediaStore
            // keeps a renamed file's old spelling, so the entry a scan made under it goes and isn't made again
            // shortcut: on Linux, two real files differing only in case count as one; check the files if that matters
            val current = songs.selectPathStates().awaitAsList().associate {
                it.path to Song.State.fromString(it.state)
            }
            current.keys.groupBy {
                it.lowercase()
            }.values.filter {
                it.size > 1
            }.forEach { paths ->
                val scanMade = paths.filter {
                    current[it] == Song.State.Downloaded &&
                            db.playlistSongQueries.countBySong(it).awaitAsOne() == 0L
                }
                // One entry always stays
                scanMade.take(
                    if (scanMade.size == paths.size) {
                        paths.size - 1
                    } else {
                        scanMade.size
                    }
                ).forEach {
                    songs.deleteByPath(it)
                }
            }
            val known = current.keys.mapTo(HashSet()) {
                it.lowercase()
            }
            // Known and remapped paths are skipped by the OR IGNORE
            scanned.filter {
                it.path in current || it.path.lowercase() !in known
            }.forEach {
                songs.insertOrIgnore(it)
            }
        }
    }

    /**
     * Takes [song] out of the library: with [deleteFile] its file too, else the file stays and scans skip it.
     * Its playlists lose it. False when the file can't be deleted; nothing changes then.
     */
    suspend fun remove(
        song: Song,
        deleteFile: Boolean,
    ): Boolean {
        if (isRemote) {
            return LibraryClient.removeSong(
                RemoveRequest(
                    song = song,
                    deleteFile = deleteFile
                )
            )
        }
        if (deleteFile) {
            allowChanges(listOf(song.path))
            // A file already gone is fine: only its entry is left to remove
            if (fileExists(song.path) && !deleteSongFile(song.path)) {
                return false
            }
        }
        sharedDatabase { db ->
            db.songQueries.transaction {
                if (!deleteFile) {
                    db.removedPathQueries.insert(song.path)
                }
                db.songQueries.deleteByPath(song.path)
            }
        }
        return true
    }

    /**
     * Takes those of [found], songs only a scan put here, that are in no playlist out of the library.
     */
    suspend fun forgetUnused(found: List<Song>) {
        sharedDatabase { db ->
            db.songQueries.transaction {
                val used = db.playlistSongQueries.selectNamesAndPaths().awaitAsList().mapTo(HashSet()) {
                    it.song_path
                }
                found.filter {
                    it.path !in used
                }.forEach {
                    db.songQueries.deleteByPath(it.path)
                }
            }
        }
    }

    /**
     * Keeps scans from adding the file at [path], e.g. the original of a song filed as a copy.
     */
    suspend fun ignorePath(path: String) {
        sharedDatabase { db ->
            db.removedPathQueries.insert(path)
        }
    }

    /** Points the entry at [oldPath] to the new file at [newPath], e.g. after downloading it. */
    suspend fun relink(
        oldPath: String,
        newPath: String,
    ) = sharedDatabase { db ->
        val songs = db.songQueries
        songs.transaction {
            // A scan during the download may already have added the new file as its own entry
            if (newPath != oldPath) {
                songs.deleteByPath(newPath)
            }
            songs.updatePath(
                newPath = newPath,
                oldPath = oldPath
            )
            songs.updateState(
                state = Song.State.Downloaded.name,
                path = newPath
            )
        }
    }

    /** The entry follows its file to [newPath]; playlists follow through ON UPDATE CASCADE. */
    suspend fun move(
        oldPath: String,
        newPath: String,
    ) = sharedDatabase { db ->
        db.songQueries.transaction {
            // A scan may have found the moved file first: the song's own entry, with its edits and playlists, wins
            db.songQueries.deleteByPath(newPath)
            db.songQueries.updatePath(
                newPath = newPath,
                oldPath = oldPath
            )
        }
    }

    /** Removes the entry at [oldPath], a copy of the song at [keepPath], which takes its place in playlists. */
    suspend fun mergeInto(
        oldPath: String,
        keepPath: String,
    ) = sharedDatabase { db ->
        db.songQueries.transaction {
            db.playlistSongQueries.moveSong(
                newPath = keepPath,
                oldPath = oldPath
            )
            db.songTagQueries.moveSong(
                newPath = keepPath,
                oldPath = oldPath
            )
            db.songQueries.deleteByPath(oldPath)
        }
    }

    /**
     * The present song a lost entry stands for: by the same artist, with every word of its title, or of about its
     * length with a title word in common ("Song (feat. Guest)", "Part 3: Song"); the closest length wins.
     */
    private fun copyOf(
        lost: Song,
        present: List<Song>,
    ): Song? {
        val words = titleWords(lost.title)
        if (words.isEmpty()) {
            return null
        }
        val artist = nameKey(artistOf(lost))

        fun gap(song: Song) = if (song.duration != null && lost.duration != null) {
            abs(song.duration - lost.duration)
        } else {
            null
        }

        return present.filter { song ->
            val other = titleWords(song.title)
            nameKey(artistOf(song)) == artist &&
                    (
                            other.containsAll(words) ||
                                    (
                                            (gap(song) ?: Int.MAX_VALUE) <= MAX_COPY_GAP_SECONDS &&
                                                    words.any {
                                                        it.length > 2 && it in other
                                                    }
                                            )
                            )
        }.minByOrNull {
            gap(it) ?: Int.MAX_VALUE
        }
    }

    // Brackets hold versions and guests, which a copy may name differently
    private fun titleWords(title: String) = MetadataSearch.normalize(
        MetadataSearch.clean(title).replace(
            regex = IN_BRACKETS,
            replacement = " "
        )
    ).split(' ').filterTo(HashSet()) {
        it.isNotEmpty()
    }

    private fun fileName(path: String) = path.substringAfterLast('/')

    // Equal across apostrophe styles and notes like "(Remastered)"; a title that is only noise or a number is kept, and
    // one of symbols only, like "░ ▒ ▓ █", as it is: its empty key would match every other such title
    private fun titleAndArtist(song: Song) = nameKey(MetadataSearch.clean(song.title)).ifEmpty {
        nameKey(song.title).ifEmpty {
            song.title
        }
    } to nameKey(song.artist)

    /**
     * This library's copy of a song from another device: the same path, else the same file name by the same artist in
     * the most similar folders (as in [syncWithScan]), else the only song with the same title and artist.
     */
    suspend fun findMatch(song: Song): Song? = findMatches(listOf(song)).single()

    /** [findMatch] for many songs at once, e.g. a whole queue, reading [library] (this one when null) only once. */
    suspend fun findMatches(
        songs: List<Song>,
        library: List<Song>? = null,
    ): List<Song?> {
        val available = (library ?: ownSongs()).filter {
            it.state != Song.State.NotDownloaded
        }
        val byPath = available.associateBy {
            it.path
        }
        val byFileName = available.groupBy {
            fileName(it.path)
        }
        val byTitleAndArtist = available.groupBy {
            titleAndArtist(it)
        }
        return songs.map { song ->
            // A common file name like "Intro.mp3" alone isn't the same song: another artist's isn't a copy
            byPath[song.path] ?: byFileName[fileName(song.path)]?.filter {
                nameKey(it.artist) == nameKey(song.artist)
            }?.ifEmpty {
                null
            }?.let { sameName ->
                closestPath(
                    path = song.path,
                    candidates = sameName.map {
                        it.path
                    }
                )?.let { path ->
                    sameName.first {
                        it.path == path
                    }
                }
            } ?: byTitleAndArtist[titleAndArtist(song)]?.singleOrNull()
        }
    }

    /** The candidate sharing the most trailing path segments with [path], or null on a tie. */
    private fun closestPath(
        path: String,
        candidates: List<String>,
    ): String? {
        val segments = path.split('/').asReversed()
        val scored = candidates.map { candidate ->
            candidate to candidate.split('/').asReversed().zip(segments).takeWhile { (a, b) ->
                a == b
            }.size
        }
        val best = scored.maxOfOrNull {
            it.second
        } ?: return null
        return scored.singleOrNull {
            it.second == best
        }?.first
    }

    /**
     * Stores [song]; without artwork, a stored one stays.
     */
    suspend fun upsert(song: Song) = sharedDatabase { db ->
        db.songQueries.transaction {
            db.songQueries.insertOrIgnore(song)
            db.songQueries.update(song)
        }
    }

    @Serializable
    data class Progress(
        val processed: Int = 0,
        val total: Int = 0,
        val changed: Int = 0,
        val isComplete: Boolean = false,
        /**
         * Songs that couldn't be looked up or changed.
         */
        val failed: Int = 0,
    )

    fun removeNonExistingSongs(): Flow<Progress> {
        if (isRemote) {
            return LibraryTasks.maintenance(RemoveMissingSongsCommand)
        }
        return forEachSong(
            songs = {
                // An unmounted drive would otherwise take the whole library with it
                if (musicFolder() == null) {
                    emptyList()
                } else {
                    ownSongs()
                }
            }
        ) { db, song ->
            val missing = isLocalFile(song.path) && !fileExists(song.path)
            if (missing) {
                db.songQueries.deleteByPath(song.path)
            }
            missing
        }
    }

    fun updateSongDurations(): Flow<Progress> {
        if (isRemote) {
            return LibraryTasks.maintenance(UpdateDurationsCommand)
        }
        return forEachSong(::ownSongs) { db, (val path, val duration1 = duration) ->
            if ((duration1 ?: 0) != 0 || !isLocalFile(path) || !fileExists(path)) {
                return@forEachSong false
            }
            val duration = getDurationFromMetadata(path) ?: return@forEachSong false
            db.songQueries.updateDuration(
                duration = duration.toLong(),
                path = path
            )
            true
        }
    }

    // Not flow {}: the database runs its block in another context, where that one may not emit
    private fun forEachSong(
        songs: suspend () -> List<Song>,
        action: suspend (Database, Song) -> Boolean,
    ): Flow<Progress> = channelFlow {
        val songs = songs()
        sharedDatabase { db ->
            var changed = 0
            send(
                Progress(
                    total = songs.size
                )
            )
            songs.forEachIndexed { index, song ->
                if (action(db, song)) {
                    changed++
                }
                send(
                    Progress(
                        processed = index + 1,
                        total = songs.size,
                        changed = changed
                    )
                )
            }
            send(
                Progress(
                    processed = songs.size,
                    total = songs.size,
                    changed = changed,
                    isComplete = true
                )
            )
        }
    }.flowOn(Dispatchers.Default)

    suspend fun getAllSongs(): List<Song> {
        if (isRemote) {
            return LibraryClient.allSongs()
        }
        return ownSongs()
    }

    /**
     * This device's sorted songs without artwork, also while connected to a server: a source for sorting others.
     */
    suspend fun ownSortedSongs(): List<Song> = ownSongs().filter {
        it.state == Song.State.Sorted
    }

    /**
     * This device's songs without artwork, also while connected to a server.
     */
    suspend fun ownSongs(): List<Song> = sharedDatabase { db ->
        db.songQueries.selectAllSongs(::listedSong).awaitAsList()
    }

    suspend fun fingerprint(path: String): IntArray? = sharedDatabase { db ->
        db.songQueries.selectFingerprint(path).awaitAsOneOrNull()?.fingerprint?.let(::printOf)
    }

    suspend fun saveFingerprint(
        path: String,
        fingerprint: IntArray,
    ) = sharedDatabase { db ->
        db.songQueries.updateFingerprint(
            fingerprint = bytesOf(fingerprint),
            path = path
        )
    }

    /**
     * What [saveRhythm] kept for the song at [path].
     */
    suspend fun rhythm(path: String): Rhythm? = sharedDatabase { db ->
        db.songQueries.selectRhythm(path).awaitAsOneOrNull()?.rhythm
    }?.let(Json::decodeFromString)

    suspend fun saveRhythm(
        path: String,
        rhythm: Rhythm,
    ) = sharedDatabase { db ->
        db.songQueries.updateRhythm(
            rhythm = Json.encodeToString(rhythm),
            path = path
        )
    }

    suspend fun pathsWithoutFingerprint(): List<String> = sharedDatabase { db ->
        db.songQueries.selectPathsWithoutFingerprint().awaitAsList()
    }

    suspend fun fingerprints(): Map<String, IntArray> = sharedDatabase { db ->
        db.songQueries.selectFingerprints().awaitAsList().associate { row ->
            row.fingerprint.let {
                row.path to printOf(it)
            }
        }
    }

    /**
     * The song's stored cover, else the one in its file (scans leave it there), else the catalog's; a cover found is
     * stored for next time.
     */
    suspend fun getArtwork(path: String): ByteArray? {
        val row = sharedDatabase { db ->
            db.songQueries.getOrNull(path).awaitAsOneOrNull()
        } ?: return null
        row.artwork?.let {
            return it
        }
        // shortcut: a song no catalog knows is looked up again each session; store a "none" mark if that gets slow
        val found = artworkFromFile(path) ?: runCatching {
            MetadataSearch.cover(row.toSong())
        }.onFailure {
            currentCoroutineContext().ensureActive()
            Logger.d(it) {
                "No catalog cover for $path"
            }
        }.getOrNull() ?: return null
        saveArtwork(
            path = path,
            artwork = found
        )
        return found
    }

    /**
     * The cover stored for this device's song at [path], without looking for one elsewhere.
     */
    suspend fun storedArtwork(path: String): ByteArray? = sharedDatabase { db ->
        db.songQueries.selectArtwork(path).awaitAsOneOrNull()?.artwork
    }

    /**
     * Stores [artwork] for this device's song at [path], or that there is none.
     */
    suspend fun saveArtwork(
        path: String,
        artwork: ByteArray?,
    ) {
        sharedDatabase { db ->
            db.songQueries.updateArtwork(
                artwork = artwork,
                path = path
            )
        }
    }

    /**
     * The songs that match [query], then the other songs of playlists of that name. Compared here, not in SQL: SQLite's
     * LIKE ignores case only for Latin letters.
     */
    suspend fun search(input: String): List<Song> {
        // Phone keyboards add a space after a word
        val query = input.trim()
        if (isRemote) {
            return LibraryClient.searchSongs(query)
        }
        return sharedDatabase { db ->
            val [matching, others] = db.songQueries.selectAllSongs(::listedSong).awaitAsList()
                .partition { (val title, val album, val artist) ->
                    listOfNotNull(title, artist, album).any {
                        it.contains(
                            other = query,
                            ignoreCase = true
                        )
                    }
                }
            val inPlaylists = db.playlistSongQueries.selectNamesAndPaths().awaitAsList().filter {
                it.playlist_name.contains(
                    other = query,
                    ignoreCase = true
                ) || it.song_path.contains(
                    other = query,
                    ignoreCase = true
                )
            }.map {
                it.song_path
            }.toSet()
            matching + others.filter {
                it.path in inPlaylists
            }
        }
    }

    /**
     * The songs not in [notState], without artwork like every list.
     */
    suspend fun getByNotState(notState: Song.State): List<Song> {
        if (isRemote) {
            return LibraryClient.songsByNotState(notState)
        }
        return sharedDatabase { db ->
            db.songQueries.selectByNotState(
                state = notState.name,
                mapper = ::listedSong
            ).awaitAsList()
        }
    }

    suspend fun getByPathOrNull(path: String): Song? {
        if (isRemote) {
            return LibraryClient.songByPath(path)
        }
        return sharedDatabase { db ->
            db.songQueries.getOrNull(path).awaitAsOneOrNull()?.toSong()
        }
    }

    /**
     * A row of the list queries, which leave the artwork out.
     */
    internal fun listedSong(
        path: String,
        title: String,
        artist: String,
        album: String?,
        duration: Long?,
        state: String?,
    ) = Song(
        path = path,
        title = title,
        artist = artist,
        album = album,
        duration = duration?.toInt(),
        state = Song.State.fromString(state),
    )

    private fun SongRow.toSong() = Song(
        path = path,
        title = title,
        artist = artist,
        album = album,
        duration = duration?.toInt(),
        artwork = artwork,
        state = Song.State.fromString(state),
    )

    private suspend fun SongQueries.insertOrIgnore(song: Song) = insertOrIgnore(
        path = song.path,
        title = song.title,
        album = song.album,
        artist = song.artist,
        artwork = song.artwork,
        duration = song.duration?.toLong() ?: 0,
        state = song.state.name,
    )

    private suspend fun SongQueries.update(song: Song) = update(
        path = song.path,
        title = song.title,
        album = song.album,
        artist = song.artist,
        artwork = song.artwork,
        duration = song.duration?.toLong() ?: 0,
        state = song.state.name,
    )

    // Android stores plain paths, desktop stores file:/// URIs; anything else is remote
    private fun isLocalFile(path: String) = path.startsWith("file:") || path.startsWith("/")
}

/**
 * Scans of the music folder: while one runs, a server answers library calls as busy instead of keeping its clients
 * waiting.
 */
object LibraryScan {
    // A count, so that one scan ending doesn't clear another's
    private val running = MutableStateFlow(0)

    val isRunning: Boolean
        get() = running.value > 0

    /**
     * Scans the music folder for new files; see [refreshSongs].
     */
    suspend fun run(): List<Song> {
        running.update {
            it + 1
        }
        return try {
            refreshSongs().also {
                // New sorted songs get their words in the background; a client's scan leaves the server's alone
                if (!isRemote) {
                    Tagger.start()
                }
            }
        } finally {
            running.update {
                it - 1
            }
        }
    }
}

/**
 * Scans the music folder for new files; called through [LibraryScan.run], so the server knows it's busy.
 */
expect suspend fun refreshSongs(): List<Song>
expect fun fileExists(path: String): Boolean

/**
 * The cover embedded in the file at [path], on Android scaled down; null without one.
 */
expect suspend fun artworkFromFile(path: String): ByteArray?

/**
 * The cover embedded in the file at [path] as it is; null without one.
 */
expect suspend fun coverInFile(path: String): ByteArray?

/**
 * Whether [picture] looks the same as [other] and has its size, also when it was encoded again.
 */
expect fun isSamePicture(
    picture: ByteArray,
    other: ByteArray?,
): Boolean

/** Duration in seconds read from the file's metadata, or null if it can't be read. */
expect suspend fun getDurationFromMetadata(path: String): Int?
