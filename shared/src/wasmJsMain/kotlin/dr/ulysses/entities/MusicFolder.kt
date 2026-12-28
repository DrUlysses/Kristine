package dr.ulysses.entities

import dr.ulysses.Logger
import dr.ulysses.SUPPORTED_EXTENSIONS
import dr.ulysses.entities.MusicFolder.root
import dr.ulysses.models.MainViewModel
import dr.ulysses.network.NetworkManager
import dr.ulysses.player.restoreQueueOnDevice
import io.ktor.utils.io.*
import kotlinx.browser.window
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.w3c.files.File
import kotlin.math.roundToInt

/**
 * The folder whose songs the web app plays, on the user's computer or on a WebDAV server such as Nextcloud. Chrome and
 * Edge remember one on the computer and can change its files; other browsers only read it, and it has to be picked again
 * on each visit. Song paths start with its name: "/Music/Artist/Song.mp3".
 */
object MusicFolder {
    val state: StateFlow<State>
        field = MutableStateFlow(State())

    private val scope = MainScope()
    private val scans = Mutex()

    // The browser's handle of the folder, or webDavFolder; null where the browser only gave the files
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
                keptHandle().await()?.let { kept ->
                    if (isWebDavLogin(kept)) {
                        startWebDavWorker()
                        webDavFolder(kept)
                    } else {
                        kept
                    }
                }
            }.onFailure {
                ensureActive()
                Logger.w(it) {
                    "Couldn't look for the music folder of the last visit"
                }
            }.getOrNull()
            state.update {
                it.copy(
                    isKnown = true,
                    name = name,
                    login = root?.let(::webDavLoginOf)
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
     * Opens the folder known from before: the browser asks for access, or for the folder where it can't keep it. A
     * newly picked one disconnects from the server, unless it [staysConnected].
     */
    suspend fun open(staysConnected: Boolean = false): Boolean {
        if (files != null) {
            return true
        }
        val handle = root
        val opened = if (handle == null) {
            pick(staysConnected)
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

    private suspend fun pick(staysConnected: Boolean = false): Boolean {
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
        if (!canKeepFolder()) {
            files = picked
        }
        return use(
            handle = picked.takeIf {
                canKeepFolder()
            },
            name = name,
            staysConnected = staysConnected
        )
    }

    /**
     * Uses a folder on a WebDAV server from now on; returns what's wrong if that isn't possible, else null.
     */
    suspend fun connect(
        address: String,
        user: String,
        password: String,
        folder: String,
    ): String? {
        if (address.trim().startsWith("http://") && window.location.protocol == "https:") {
            return "The address must start with https://, or the browser blocks it."
        }
        val handle = runCatching {
            connectToWebDav(
                address = address.trim(),
                user = user.trim(),
                password = password.trim(),
                folder = folder.trim()
            )
        }.getOrElse {
            currentCoroutineContext().ensureActive()
            Logger.w(it) {
                "Couldn't open the WebDAV folder"
            }
            return webDavProblem(
                error = it,
                address = address
            )
        }
        startWebDavWorker()
        val isOpen = use(
            handle = handle,
            name = nameOf(handle)
        )
        if (isOpen) {
            MainViewModel.scanLibrary(
                onServer = false
            )
        }
        return null
    }

    /**
     * @param handle Null where the browser only gave the files
     */
    private suspend fun use(
        handle: JsAny?,
        name: String,
        staysConnected: Boolean = false,
    ): Boolean {
        // The user wants this folder's songs now, not a server's
        if (!staysConnected) {
            NetworkManager.disconnect()
        }
        root = handle
        attempt("Couldn't keep the folder for the next visit") {
            keepHandle(handle).await()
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
                login = handle?.let(::webDavLoginOf),
                isOpen = files != null,
                canWrite = false,
                problem = null
            )
        }
        return handle == null || load()
    }

    /**
     * Lists the files of [root]; false when the folder can't be read.
     */
    private suspend fun load(): Boolean {
        val handle = root ?: return files != null
        var problem: String? = null
        files = runCatching {
            filesIn(handle).await()
        }.onFailure {
            currentCoroutineContext().ensureActive()
            Logger.w(it) {
                "Couldn't read the music folder"
            }
            problem = webDavLoginOf(handle)?.let { login ->
                webDavProblem(
                    error = it,
                    address = login.address
                )
            } ?: GONE
        }.getOrNull()
        state.update {
            it.copy(
                isOpen = files != null,
                canWrite = files != null,
                problem = problem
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
        }.sortedBy {
            it !in known
        }
        val isOnServer = state.value.login != null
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
                // Reading many songs from a server takes minutes; after a reload it goes on from here
                if (isOnServer && index % 25 == 24 && known.size < found.size) {
                    SongRepository.syncWithScan(found + (known - paths.toSet()).values)
                }
            }
            forgetOtherFolders(library)
            SongRepository.syncWithScan(found)
            // New songs missing as the server went away; the next scan reads them
            if (found.size < paths.size && isOnServer) {
                isStillThere()
            }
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
        withAudio(peekAt(files, path) ?: fileAt(files, path).await()) { audio ->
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
     * Where a song on a server can be played from while it loads; null when [file] has to load it first.
     */
    fun streamAddress(path: String): String? = files?.let {
        streamAddress(
            files = it,
            path = path
        )
    }

    /**
     * Whether the folder is still there after a file couldn't be read; if not, the user is told.
     */
    suspend fun isStillThere(): Boolean {
        val there = (root?.let(::isThere) ?: files?.let(::isAnyReadable))?.await()?.toBoolean() == true
        if (!there && state.value.login != null) {
            // Finds out what's wrong, unless the server is back
            return load()
        }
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
    ): T? {
        val file = files?.let {
            peekAt(
                files = it,
                path = path
            )
        } ?: file(path) ?: return null
        return attempt("Couldn't read the tags of $path") {
            withAudio(
                file = file,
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
     * Writes [content], a buffer or a stream, to the file at [path], new or not; throws when that isn't possible, or
     * when a file is there that wasn't when the folder was read.
     */
    suspend fun write(
        path: String,
        content: JsAny,
    ) {
        val file = openAt(
            root = checkNotNull(root),
            files = checkNotNull(files),
            path = path,
            mayReplace = path in this
        ).await()
        fill(
            file = checkNotNull(file) {
                "$path is taken"
            },
            content = content
        ).await()
    }

    /**
     * Writes the new file at [path] as [content] comes in; false when a file is there already. Throws when it can't be
     * written, or fewer bytes came than promised, and leaves no file then.
     */
    suspend fun add(
        path: String,
        content: SongContent,
    ): Boolean {
        // Every other file would fail the same way
        if (!mayChange()) {
            throw UnsupportedOperationException("The browser wasn't allowed to change the music folder. Try again")
        }
        val file = explained {
            openAt(
                root = checkNotNull(root),
                files = checkNotNull(files),
                path = path,
                mayReplace = false
            ).await()
        } ?: return false
        val buffer = ByteArray(BUFFER_BYTES)
        var written = 0L
        try {
            while (true) {
                val count = content.channel.readAvailable(buffer)
                if (count < 0) {
                    break
                }
                appendTo(
                    file = file,
                    bytes = buffer.copyOf(count).toJs()
                ).await()
                written += count
            }
            check(content.length == null || written == content.length) {
                "Got $written of ${content.length} bytes"
            }
            explained {
                finish(file).await()
            }
        } catch (e: Throwable) {
            withContext(NonCancellable) {
                giveUp(file).await()
            }
            throw e
        }
        return true
    }

    /**
     * [write], with what's wrong in the user's words when a server doesn't take the file.
     */
    private suspend fun <T> explained(write: suspend () -> T): T = runCatching {
        write()
    }.getOrElse {
        currentCoroutineContext().ensureActive()
        val login = state.value.login ?: throw it
        throw IllegalStateException(
            message = webDavProblem(
                error = it,
                address = login.address
            ),
            cause = it
        )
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
     * Browsers can't move a file on the computer: it is copied, and the old one goes once the copy is whole.
     */
    suspend fun move(
        from: String,
        to: String,
    ): Boolean = attempt("Couldn't move $from") {
        val handle = checkNotNull(root)
        check(!isTaken(handle, to).await().toBoolean()) {
            "$to is taken"
        }
        if (webDavLoginOf(handle) != null) {
            moveOnWebDav(
                folder = handle,
                files = checkNotNull(files),
                from = from,
                to = to
            ).await()
            return@attempt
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
        check(delete(from))
    } != null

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
     * @param login Of the WebDAV server it is on; null for one on the computer
     * @param isOpen Its songs can be played now
     * @param canWrite Its files can be changed, once the user allows it
     * @param progress How many of how many files a scan has read; null while none runs
     * @param songs How many songs the last scan found
     * @param isKept The library lasts beyond this visit
     */
    data class State(
        val isKnown: Boolean = false,
        val name: String? = null,
        val login: WebDavLogin? = null,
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
    private const val BUFFER_BYTES = 256 * 1024
}
