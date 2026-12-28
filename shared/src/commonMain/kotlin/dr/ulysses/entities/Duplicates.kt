package dr.ulysses.entities

import app.cash.sqldelight.async.coroutines.awaitAsList
import dr.ulysses.Logger
import dr.ulysses.api.external.MetadataCandidate
import dr.ulysses.api.external.MetadataSearch
import dr.ulysses.api.internal.LibraryClient
import dr.ulysses.api.internal.LibraryTasks
import dr.ulysses.api.internal.isRemote
import dr.ulysses.database.SharedDatabase
import dr.ulysses.ui.views.formatTime
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import kotlin.math.abs
import kotlin.math.roundToInt

/** Deletes the song file at [path] from the device; false when that isn't possible or allowed. */
expect suspend fun deleteSongFile(path: String): Boolean

/**
 * Whether [a] and [b] are one file: Android ignores letter case and how accents are stored in file names, so the library
 * can have it twice.
 */
internal expect fun isSameFile(
    a: String,
    b: String,
): Boolean

/**
 * Asks the user once to let the app change the song files of [paths] that other apps created, which Android 11+
 * requires; files the user refuses then fail to change. Files refused before are asked for only when [again].
 */
expect suspend fun allowChanges(
    paths: List<String>,
    again: Boolean = true,
)

/**
 * Copies that sound the same; [best] is the one with the most complete tags and the cleanest file name.
 * [match] is what an online catalog says [best] is; only looked up where a group has several recordings.
 */
@Serializable
data class Recording(
    val copies: List<Song>,
    val match: MetadataCandidate? = null,
) {
    @Transient
    val best: Song = bestOf(copies)
}

/** The copy with the most complete tags and the cleanest file name. */
private fun bestOf(copies: List<Song>): Song = copies.maxBy(::completeness)

// Kept for the app session, so another visit doesn't ask the catalogs again
private val matches = HashMap<String, MetadataCandidate?>()

/**
 * One song in the library more than once, split into [recordings]: a live version is not a copy of the studio one.
 * Its recordings are the same artist and title by an online catalog, or by their tags where it doesn't know them.
 */
@Serializable
data class DuplicateGroup(val recordings: List<Recording>) {
    @Transient
    val songs = recordings.flatMap {
        it.copies
    }
}

/** The recording to keep, and why it's suggested. */
data class Suggestion(
    val recording: Recording,
    val reason: String,
)

/**
 * The last search for duplicates, which runs on while its screen is closed.
 */
object DuplicateSearch {
    data class State(
        /**
         * What the search does now; null when it doesn't run.
         */
        val step: String? = null,
        val done: Int = 0,
        val total: Int = 0,
        /**
         * Groups of one recording first: their copies are all the same, so there is nothing to choose.
         */
        val groups: List<DuplicateGroup>? = null,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val state: StateFlow<State>
        field = MutableStateFlow(State())

    /**
     * Searches again, unless a search runs already.
     */
    fun start() {
        if (state.value.step != null) {
            return
        }
        state.value = State(
            step = "Comparing the sound of"
        )
        scope.launch {
            val groups = runCatching {
                findDuplicates { step, done, total ->
                    state.value = State(
                        step = step,
                        done = done,
                        total = total
                    )
                }
            }.onFailure {
                currentCoroutineContext().ensureActive()
                Logger.e(it) {
                    "Searching for duplicates failed"
                }
            }.getOrDefault(emptyList())
            state.value = State(
                groups = groups.sortedBy {
                    it.recordings.size > 1
                }
            )
        }
    }
}

/**
 * Groups of at least two songs in the library that are the same song. Candidates share a file name or tags; their
 * sound splits them into recordings, and where those differ, an online catalog decides whether they're one song:
 * two different "01. Intro.mp3" are not.
 */
suspend fun findDuplicates(onProgress: (step: String, done: Int, total: Int) -> Unit): List<DuplicateGroup> {
    if (isRemote) {
        return LibraryTasks.findDuplicates(onProgress)
    }
    val songs = SongRepository.getAllSongs().filter {
        it.state != Song.State.NotDownloaded
    }
    val candidates = sameNameOrTags(songs)
    val toCompare = candidates.flatten()
    // Each print decodes two minutes of audio; a few at a time keep the machine responsive
    val prints = toCompare.mapParallel(
        parallel = PARALLEL_FINGERPRINTS,
        onDone = { done ->
            onProgress("Comparing the sound of", done, toCompare.size)
        }
    ) { song ->
        song.path to withContext(Dispatchers.Default) {
            // The stored print when there is one: a later search decodes nothing again
            SongFingerprints.of(song.path)
        }
    }.toMap()
    val bySound = candidates.map { group ->
        // A song that only shares its album and length and sounds different is another track: no catalog lookup
        sameSound(
            group = group,
            prints = prints
        ).filter { copies ->
            copies.size > 1 || sharesName(
                song = copies.single(),
                group = group
            )
        }
    }

    // Copies that sound the same are one song for sure; only different recordings need the catalog
    val toLookUp = bySound.filter {
        it.size > 1
    }.flatten().map(::bestOf).filter {
        it.path !in matches
    }
    // Few at a time: the catalogs limit how often they may be asked
    toLookUp.mapParallel(
        parallel = PARALLEL_LOOKUPS,
        onDone = { done ->
            onProgress("Looking up online", done, toLookUp.size)
        }
    ) { song ->
        song.path to identify(song)
    }.forEach { [path, match] ->
        matches[path] = match
    }
    val keptTogether = KeptTogether.pairs()
    return bySound.flatMap { copiesBySound ->
        val recordings = copiesBySound.map { copies ->
            Recording(
                copies = copies,
                match = matches[bestOf(copies).path]
            )
        }
        if (recordings.size == 1) {
            listOf(DuplicateGroup(recordings))
        } else {
            // One song by the catalog, or by identical tags: a version the tags don't tell apart (a remix, a deluxe
            // edition's take) is shown with the other, for the user to pick
            groupedBySharedKey(
                items = recordings,
                keys = {
                    listOf(
                        identity(it),
                        tagIdentity(it)
                    )
                }
            ).map(::DuplicateGroup)
        }
    }.filter {
        it.songs.size > 1 && it.hasSomethingToResolve(
            keptTogether = keptTogether
        )
    }
}

/**
 * Identical copies are always resolved; different recordings only while two of them weren't kept together before.
 */
private fun DuplicateGroup.hasSomethingToResolve(keptTogether: Set<Pair<String, String>>): Boolean {
    if (
        recordings.any {
            it.copies.size > 1
        }
    ) {
        return true
    }
    val paths = recordings.map {
        it.best.path
    }
    return paths.indices.any { i ->
        (i + 1..paths.lastIndex).any { j ->
            KeptTogether.pair(
                a = paths[i],
                b = paths[j]
            ) !in keptTogether
        }
    }
}

/** Songs the user kept although they looked like duplicates: they aren't offered for resolving again. */
object KeptTogether : KoinComponent {
    private val sharedDatabase: SharedDatabase by inject()

    suspend fun pairs(): Set<Pair<String, String>> = sharedDatabase { db ->
        db.keptTogetherQueries.selectAll().awaitAsList().mapTo(HashSet()) {
            it.path_a to it.path_b
        }
    }

    suspend fun save(paths: List<String>) = sharedDatabase { db ->
        db.keptTogetherQueries.transaction {
            paths.forEachIndexed { i, a ->
                paths.drop(i + 1).forEach { b ->
                    val (first, second) = pair(
                        a = a,
                        b = b
                    )
                    db.keptTogetherQueries.insert(
                        path_a = first,
                        path_b = second
                    )
                }
            }
        }
    }

    /** One order per pair, so a pair is stored and found once. */
    fun pair(
        a: String,
        b: String,
    ) = if (a < b) {
        a to b
    } else {
        b to a
    }
}

/**
 * What a catalog says [song] is: AcoustID's answer by sound when an API key is set, else the best match by name
 * and length on Deezer and iTunes, if it's a good one.
 */
private suspend fun identify(song: Song): MetadataCandidate? {
    val matches = runCatching {
        MetadataSearch.find(song)
    }.onFailure {
        currentCoroutineContext().ensureActive()
    }.getOrDefault(emptyList())
    return matches.firstOrNull {
        it.soundMatch != null
    }
        ?: matches.firstOrNull()?.takeIf {
            it.score >= MIN_MATCH_SCORE
        }
}

/**
 * Artist and title by the catalog, or by the tags where it doesn't know the recording; plus the album tag: these
 * recordings sound different, and on different albums they're versions of the song, like a re-recording.
 */
private fun identity(recording: Recording): String {
    val artist = recording.match?.artist ?: recording.best.artist
    val title = recording.match?.title ?: recording.best.title
    val album = recording.best.album?.takeUnless(::isPlaceholder).orEmpty()
    return "${key(artist)}|${key(title)}|${key(album)}"
}

/**
 * Artist, title and album by the recording's own tags.
 */
private fun tagIdentity(recording: Recording): String {
    val album = recording.best.album?.takeUnless(::isPlaceholder).orEmpty()
    return "tags:${key(recording.best.artist)}|${key(recording.best.title)}|${key(album)}"
}

/** [text] reduced for comparing: no noise like track numbers or "(Official Video)", no case or punctuation. */
private fun key(text: String) = MetadataSearch.normalize(MetadataSearch.clean(text))

/** Tags that say nothing: "Unknown artist", "Unnamed", "Untitled", "Track 3", "3". */
private fun isPlaceholder(text: String): Boolean = PLACEHOLDER.matches(MetadataSearch.normalize(text))

/**
 * Whether [song]'s title names it. A number is a placeholder as a file name, but a real title when the artist is
 * known; sound and album still tell such songs apart.
 */
private fun hasTitle(song: Song): Boolean {
    val title = key(song.title)
    if (title.isEmpty()) {
        return false
    }
    return !isPlaceholder(title) || (title.all(Char::isDigit) && !isPlaceholder(song.artist))
}

private val PLACEHOLDER = Regex("""|unknown.*|unnamed|untitled|no name|track \d*|\d+""")

/**
 * Keeps the best copy of each of [keep] and deletes every other copy in [group], file and entry. Playlists that
 * held a deleted copy get the kept copy of its recording, or of the first kept one. Several kept recordings are
 * remembered, so they aren't offered as duplicates again. Returns the songs whose file couldn't be deleted: their
 * entries stay, or the next scan would bring them back.
 */
suspend fun resolveDuplicates(
    group: DuplicateGroup,
    keep: List<Recording>,
): List<Song> {
    if (isRemote) {
        return LibraryClient.resolveDuplicates(
            group = group,
            keep = keep
        )
    }
    val kept = keep.map {
        it.best
    }
    if (kept.size > 1) {
        KeptTogether.save(kept.map {
            it.path
        })
    }
    val deletions = group.recordings.map { recording ->
        val keeper = recording.best.takeIf {
            recording in keep
        } ?: kept.first()
        keeper to recording.copies.filter {
            it.path != keeper.path
        }
    }
    allowChanges(deletions.flatMap { [_, copies] ->
        copies.map {
            it.path
        }
    })
    return deletions.flatMap { [keeper, copies] ->
        copies.filter { song ->
            val deleted = kept.any {
                isSameFile(
                    a = it.path,
                    b = song.path
                )
            } || deleteSongFile(song.path)
            if (deleted) {
                SongRepository.mergeInto(
                    oldPath = song.path,
                    keepPath = keeper.path
                )
            }
            !deleted
        }
    }
}

/**
 * The recording that matches the song best online (see [Recording.match]). With a single recording, all copies are
 * the same and its best copy stays.
 */
fun suggest(group: DuplicateGroup): Suggestion {
    val single = group.recordings.singleOrNull()
    if (single != null) {
        return Suggestion(
            recording = single,
            reason = "All copies sound the same; this one has the most complete tags"
        )
    }
    val recording = group.recordings.maxBy {
        it.match?.score ?: -1.0
    }
    val match = recording.match
    if (match == null) {
        return Suggestion(
            recording = group.recordings.maxBy {
                completeness(it.best)
            },
            reason = "No match online; this one has the most complete tags"
        )
    }
    val reason = match.soundMatch?.let {
        "AcoustID recognizes its sound as ${match.title} – ${match.artist} (${(it * 100).roundToInt()}%)"
    } ?: (
            "Closest to ${match.source}'s ${match.title} – ${match.artist}" +
                    match.durationSeconds?.let {
                        " (${formatTime(it)})"
                    }.orEmpty()
            )
    return Suggestion(
        recording = recording,
        reason = reason
    )
}

/** How much a copy tells about itself: filled-in tags, being sorted, and a file name without noise like " (1)". */
private fun completeness(song: Song): Int {
    // "Name.part.mp3" is left by a download or upload that broke off: cut short, never the copy to keep
    if (song.fileName.endsWith(".part")) {
        return -1
    }
    // The user checked a sorted song's tags
    val sortedBonus = if (song.state == Song.State.Sorted) {
        2
    } else {
        0
    }
    return sortedBonus + listOf(
        hasTitle(song),
        !isPlaceholder(song.artist),
        !isPlaceholder(song.album.orEmpty()),
        song.duration != null,
        MetadataSearch.clean(song.fileName) == song.fileName.trim(),
    ).count {
        it
    }
}

/** Groups of at least two songs sharing a file name or tags, also through a third song. */
private fun sameNameOrTags(songs: List<Song>): List<List<Song>> = groupedBySharedKey(
    items = songs,
    keys = ::keys
).filter {
    it.size > 1
}

/**
 * [items] grouped so that any two sharing one of their [keys] are together, also through a third item.
 */
private fun <T> groupedBySharedKey(
    items: List<T>,
    keys: (T) -> List<String>,
): List<List<T>> {
    val parent = IntArray(items.size) {
        it
    }

    fun root(index: Int): Int {
        var current = index
        while (parent[current] != current) {
            current = parent[current]
        }
        return current
    }

    val byKey = HashMap<String, Int>()
    items.forEachIndexed { index, item ->
        keys(item).forEach { key ->
            val other = byKey.getOrPut(key) {
                index
            }
            parent[root(index)] = root(other)
        }
    }
    return items.indices.groupBy(::root).values.map { group ->
        group.map {
            items[it]
        }
    }
}

/**
 * The file name without copy markers like " (1)", artist with title, and artist with album and length: any one the
 * same marks a candidate.
 */
private fun keys(song: Song): List<String> = nameKeys(song) + lengthKeys(
    song = song,
    artist = key(song.artist)
)

/**
 * The file name without copy markers like " (1)", and artist with title.
 */
private fun nameKeys(song: Song): List<String> {
    val fileName = key(song.fileName)
    val title = key(song.title)
    val artist = key(song.artist)
    return listOfNotNull(
        "file:$fileName".takeIf {
            !isPlaceholder(fileName)
        },
        // "Unnamed" by "Unknown artist" is no reason to think two songs are one
        "tags:$artist|$title".takeIf {
            hasTitle(song) && !isPlaceholder(artist)
        }
    )
}

/**
 * Whether [song] has a file name or artist with title in common with another song of [group].
 */
private fun sharesName(
    song: Song,
    group: List<Song>,
): Boolean {
    val own = nameKeys(song)
    return group.any { other ->
        other !== song && nameKeys(other).any(own::contains)
    }
}

/**
 * Artist, album and length, also of the next second, so copies a second apart share one: a copy named differently,
 * e.g. with a note like "(remixed)" or another spelling, is still a candidate. Their sound decides.
 */
private fun lengthKeys(
    song: Song,
    artist: String,
): List<String> {
    val album = key(song.album.orEmpty())
    val duration = song.duration
    if (duration == null || isPlaceholder(artist) || isPlaceholder(album)) {
        return emptyList()
    }
    return listOf(
        duration,
        duration + 1
    ).map {
        "length:$artist|$album|$it"
    }
}

/** Splits a group by sound: by fingerprint, or by length where a song has none (e.g. on Android). */
private fun sameSound(
    group: List<Song>,
    prints: Map<String, IntArray?>,
): List<List<Song>> {
    val clusters = mutableListOf<MutableList<Song>>()
    group.forEach { song ->
        val cluster = clusters.find { cluster ->
            soundTheSame(
                a = cluster.first(),
                b = song,
                prints = prints
            )
        }
        if (cluster == null) {
            clusters += mutableListOf(song)
        } else {
            cluster += song
        }
    }
    return clusters
}

private fun soundTheSame(
    a: Song,
    b: Song,
    prints: Map<String, IntArray?>,
): Boolean {
    val printA = prints[a.path]
    val printB = prints[b.path]
    if (printA == null || printB == null) {
        val durationA = a.duration ?: return false
        val durationB = b.duration ?: return false
        // Without sound, the length alone can't tell two tracks of one album apart: the name must agree too
        val sameName = key(a.title) == key(b.title) || key(a.fileName) == key(b.fileName)
        return sameName && abs(durationA - durationB) <= MAX_DURATION_DIFFERENCE
    }
    return similarity(
        a = printA,
        b = printB,
        maxShift = MAX_COPY_SHIFT
    ) >= SAME_RECORDING
}

/**
 * The share of equal bits at the best alignment of the two fingerprints, shifted by up to [maxShift] frames
 * (copies may start a little apart): about 0.5 for unrelated sound, near 1 for the same recording.
 */
internal fun similarity(
    a: IntArray,
    b: IntArray,
    maxShift: Int = MAX_SHIFT,
): Double {
    var best = 0.0
    for (shift in -maxShift..maxShift) {
        var equalBits = 0
        var comparedBits = 0
        for (i in a.indices) {
            val j = i + shift
            if (j !in b.indices) {
                continue
            }
            equalBits += Int.SIZE_BITS - (a[i] xor b[j]).countOneBits()
            comparedBits += Int.SIZE_BITS
        }
        if (comparedBits >= MIN_OVERLAP * Int.SIZE_BITS) {
            best = maxOf(
                a = best,
                b = equalBits.toDouble() / comparedBits
            )
        }
    }
    return best
}

internal const val PARALLEL_FINGERPRINTS = 4
private const val PARALLEL_LOOKUPS = 2
private const val MIN_MATCH_SCORE = 0.6 // a title and artist that mostly agree, see MetadataSearch.score
internal const val SAME_RECORDING = 0.85
private const val MAX_SHIFT = 10

// About 15 seconds: copies from different sources may start with more or less silence. Only for a few copies; a
// print compared with a whole library keeps MAX_SHIFT, as each frame of shift costs a pass over every print
internal const val MAX_COPY_SHIFT = 120
private const val MIN_OVERLAP = 50 // frames, about 6 seconds
internal const val MAX_DURATION_DIFFERENCE = 2 // seconds
