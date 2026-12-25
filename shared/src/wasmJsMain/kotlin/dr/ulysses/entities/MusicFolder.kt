package dr.ulysses.entities

import dr.ulysses.Logger
import dr.ulysses.SUPPORTED_EXTENSIONS
import dr.ulysses.entities.MusicFolder.root
import dr.ulysses.models.MainViewModel
import dr.ulysses.network.NetworkManager
import dr.ulysses.player.restoreQueueOnDevice
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.w3c.files.File
import kotlin.math.roundToInt

/**
 * The folder on the user's computer whose songs the web app plays. Chrome and Edge remember it and can change its
 * files; other browsers only read it, and it has to be picked again on each visit. Song paths start with its name:
 * "/Music/Artist/Song.mp3".
 */
object MusicFolder {
    val state: StateFlow<State>
        field = MutableStateFlow(State())

    private val scope = MainScope()
    private val scans = Mutex()

    // The browser's handle of the folder; null where it only gave the files
    private var root: JsAny? = null

    // By path; null while the folder isn't open
    private var files: JsAny? = null

    /**
     * Opens the folder of the last visit if the browser still allows it, and loads the last queue.
     */
    fun start() {
        scope.launch {
            val name = SettingsRepository.get(SettingKey.SongsPath)?.value?.ifBlank {
                null
            }
            root = runCatching {
                keptHandle().await()
            }.onFailure {
                ensureActive()
                Logger.w(it) {
                    "Couldn't look for the music folder of the last visit"
                }
            }.getOrNull()
            state.update {
                it.copy(
                    isKnown = true,
                    name = name
                )
            }
            restoreQueueOnDevice()
            root?.let {
                if (accessTo(it, "read").await().toString() == GRANTED && load()) {
                    MainViewModel.scanLibrary(
                        onServer = false
                    )
                }
            }
        }
    }

    /**
     * Lets the user pick the folder and reads its songs. Like [open], only right after a click.
     */
    fun choose() {
        scope.launch {
            if (pick()) {
                MainViewModel.scanLibrary(
                    onServer = false
                )
            }
        }
    }

    /**
     * Opens the folder known from before: the browser asks for access, or for the folder where it can't keep it.
     */
    suspend fun open(): Boolean {
        if (files != null) {
            return true
        }
        val handle = root
        val opened = if (handle == null) {
            pick()
        } else {
            attempt("Couldn't ask for access") {
                requestAccess(handle, "read").await().toString() == GRANTED
            } == true && load()
        }
        if (opened) {
            MainViewModel.scanLibrary(
                onServer = false
            )
        }
        return opened
    }

    private suspend fun pick(): Boolean {
        val picked = runCatching {
            if (canKeepFolder()) {
                pickFolderHandle()
            } else {
                pickFolderFiles()
            }.await()
        }.onFailure {
            currentCoroutineContext().ensureActive()
            Logger.e(it) {
                "Couldn't pick a folder"
            }
            state.update { state ->
                state.copy(
                    problem = "The browser couldn't open that folder"
                )
            }
        }.getOrNull() ?: return false
        val name = if (canKeepFolder()) {
            nameOf(picked)
        } else {
            pathsOf(picked).toList().firstOrNull()?.toString()?.split('/')?.get(1)
        }
        if (name == null) {
            state.update {
                it.copy(
                    problem = "That folder is empty"
                )
            }
            return false
        }
        // The user wants this folder's songs now, not a server's
        NetworkManager.disconnect()
        if (canKeepFolder()) {
            root = picked
            attempt("Couldn't keep the folder for the next visit") {
                keepHandle(picked).await()
            }
        } else {
            files = picked
        }
        SettingsRepository.upsert(
            Setting(
                key = SettingKey.SongsPath,
                value = name
            )
        )
        state.update {
            it.copy(
                name = name,
                isOpen = files != null,
                problem = null
            )
        }
        return root == null || load()
    }

    /**
     * Lists the files of [root]; false when the folder can't be read.
     */
    private suspend fun load(): Boolean {
        val handle = root ?: return files != null
        files = attempt("Couldn't read the music folder") {
            filesIn(handle).await()
        }
        state.update {
            it.copy(
                isOpen = files != null,
                canWrite = files != null,
                problem = if (files == null) {
                    GONE
                } else {
                    null
                }
            )
        }
        return files != null
    }

    /**
     * Brings the library in line with the folder: new files are read, known ones keep what the library has.
     */
    suspend fun scan() = scans.withLock {
        if (!load()) {
            return@withLock
        }
        val scanned = files ?: return@withLock
        val library = SongRepository.ownSongs()
        val known = library.associateBy {
            it.path
        }
        val paths = pathsOf(scanned).toList().map {
            it.toString()
        }.filter {
            it.substringAfterLast('.').lowercase() in SUPPORTED_EXTENSIONS
        }
        val found = mutableListOf<Song>()
        try {
            paths.chunked(FILES_AT_ONCE).forEachIndexed { index, chunk ->
                state.update {
                    it.copy(
                        progress = index * FILES_AT_ONCE to paths.size
                    )
                }
                found += coroutineScope {
                    chunk.map { path ->
                        async {
                            known[path] ?: readSong(
                                files = scanned,
                                path = path
                            )
                        }
                    }.awaitAll()
                }.filterNotNull()
                // Another folder was picked meanwhile; its own scan follows
                if (files !== scanned) {
                    return@withLock
                }
            }
            forgetOtherFolders(library)
            SongRepository.syncWithScan(found)
        } finally {
            state.update {
                it.copy(
                    progress = null,
                    songs = found.size
                )
            }
        }
    }

    // Unreadable files are skipped, not fatal for the whole scan
    private suspend fun readSong(
        files: JsAny,
        path: String,
    ): Song? = attempt("Skipped $path") {
        withAudio(fileAt(files, path).await()) { audio ->
            Song(
                path = path,
                title = tagOf(audio, "title").orEmpty().ifBlank {
                    path.substringAfterLast('/').substringBeforeLast('.')
                },
                artist = tagOf(audio, "artist").orEmpty().ifBlank {
                    "Unknown artist"
                },
                album = tagOf(audio, "album").orEmpty().ifBlank {
                    "Unknown album"
                },
                duration = durationOf(audio).roundToInt()
            )
        }
    }

    /**
     * Drops the songs a scan of another folder found, unless the user did something with them: picking the wrong
     * folder first would leave all its songs in the library as missing.
     */
    private suspend fun forgetOtherFolders(library: List<Song>) {
        val prefix = "/${state.value.name}/"
        val others = library.filter {
            !it.path.startsWith(prefix) && it.state == Song.State.Downloaded
        }
        if (others.isNotEmpty()) {
            SongRepository.forgetUnused(others)
        }
    }

    operator fun contains(path: String): Boolean = files?.let {
        hasPath(
            files = it,
            path = path
        )
    } == true

    /**
     * The files' paths; empty while the folder isn't open.
     */
    fun paths(): List<String> = files?.let(::pathsOf)?.toList().orEmpty().map {
        it.toString()
    }

    /**
     * The file at [path]; null when it can't be read (anymore).
     */
    suspend fun file(path: String): File? {
        val opened = files ?: return null
        if (path !in this) {
            return null
        }
        return attempt("Couldn't read $path") {
            fileAt(opened, path).await()
        }
    }

    /**
     * Whether the folder is still there after a file couldn't be read; if not, the user is told.
     */
    suspend fun isStillThere(): Boolean {
        val there = (root?.let(::isThere) ?: files?.let(::isAnyReadable))?.await()?.toBoolean() == true
        if (!there) {
            files = null
            state.update {
                it.copy(
                    isOpen = false,
                    canWrite = false,
                    problem = GONE
                )
            }
        }
        return there
    }

    /**
     * What [read] gets from the audio file at [path]; null when it can't be read.
     */
    internal suspend fun <T> read(
        path: String,
        read: (AudioFile) -> T?,
    ): T? = file(path)?.let {
        attempt("Couldn't read the tags of $path") {
            withAudio(
                file = it,
                use = read
            )
        }
    }

    /**
     * Asks once whether files may be changed; without it, changes fail.
     */
    suspend fun allowChanges() {
        root?.let {
            attempt("Couldn't ask to change files") {
                requestAccess(it, WRITE).await()
            }
        }
    }

    suspend fun mayChange(): Boolean = root?.let {
        attempt("Couldn't see whether files may be changed") {
            accessTo(it, WRITE).await().toString() == GRANTED
        }
    } == true

    /**
     * Writes [content], a buffer or a stream, to the file at [path], new or not; throws when that isn't possible.
     */
    suspend fun write(
        path: String,
        content: JsAny,
    ) {
        writeAt(
            root = checkNotNull(root),
            files = checkNotNull(files),
            path = path,
            content = content
        ).await()
    }

    /**
     * Changes the tags in the file at [path] with [edit]; throws when that isn't possible.
     */
    internal suspend fun edit(
        path: String,
        edit: (AudioFile) -> Unit,
    ) {
        val file = fileAt(checkNotNull(files), path).await()
        val edited = withAudio(
            file = file,
            whole = true
        ) {
            edit(it)
            it.save()
            it.getFileBuffer()
        }
        write(
            path = path,
            content = edited
        )
    }

    /**
     * Browsers can't move a file of the user's: it is copied, and the old one goes once the copy is whole.
     */
    suspend fun move(
        from: String,
        to: String,
    ): Boolean = attempt("Couldn't move $from") {
        val handle = checkNotNull(root)
        check(!isTaken(handle, to).await().toBoolean()) {
            "$to is taken"
        }
        val file = fileAt(checkNotNull(files), from).await()
        write(
            path = to,
            content = streamOf(file)
        )
        val copy = fileAt(checkNotNull(files), to).await()
        check(sizeOf(copy) == sizeOf(file)) {
            "Only ${sizeOf(copy)} of ${sizeOf(file)} bytes were copied"
        }
        delete(from)
    } == true

    suspend fun delete(path: String): Boolean = attempt("Couldn't delete $path") {
        deleteAt(
            root = checkNotNull(root),
            files = checkNotNull(files),
            path = path
        ).await()
        true
    } == true

    suspend fun emptyFolders(delete: Boolean): Int = root?.let {
        attempt("Couldn't look for empty folders") {
            countEmptyFolders(
                root = it,
                remove = delete
            ).await().toInt()
        }
    } ?: 0

    internal fun onDatabaseOpened(isKept: Boolean) = state.update {
        it.copy(
            isKept = isKept
        )
    }

    private suspend fun <T> withAudio(
        file: File,
        whole: Boolean = false,
        use: (AudioFile) -> T,
    ): T {
        val audio = openAudio(
            file = file,
            whole = whole
        ).await()
        return try {
            use(audio)
        } finally {
            audio.dispose()
        }
    }

    private suspend fun <T> attempt(
        failure: String,
        action: suspend () -> T,
    ): T? = runCatching {
        action()
    }.onFailure {
        currentCoroutineContext().ensureActive()
        Logger.w(it) {
            failure
        }
    }.getOrNull()

    /**
     * @param isKnown Whether there was a folder on an earlier visit is known
     * @param name The folder's name; null while none was ever picked
     * @param isOpen Its songs can be played now
     * @param canWrite Its files can be changed, once the user allows it
     * @param progress How many of how many files a scan has read; null while none runs
     * @param songs How many songs the last scan found
     * @param isKept The library lasts beyond this visit
     */
    data class State(
        val isKnown: Boolean = false,
        val name: String? = null,
        val isOpen: Boolean = false,
        val canWrite: Boolean = false,
        val progress: Pair<Int, Int>? = null,
        val songs: Int? = null,
        val problem: String? = null,
        val isKept: Boolean = true,
    )

    private const val GRANTED = "granted"
    private const val WRITE = "readwrite"
    private const val GONE = "The folder can't be read. Was it moved, renamed or unplugged?"
    private const val FILES_AT_ONCE = 8
}
