package dr.ulysses.api.external

import dr.ulysses.Logger
import dr.ulysses.api.internal.LibraryRoutes
import dr.ulysses.api.internal.PlaylistSaveRequest
import dr.ulysses.entities.Playlist
import dr.ulysses.entities.Song
import dr.ulysses.entities.containsText
import dr.ulysses.network.*
import dr.ulysses.player.RepeatMode
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds

/**
 * Kristine as a client of an MPD server, like `mpc`: it plays and browses MPD's library and follows MPD's one queue,
 * which every client of the server shares. Songs are MPD's, by their path in MPD's music folder.
 */
internal class MpdClient(
    /**
     * A command needs a password, or one that allows more.
     */
    private val onDenied: () -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // One command at a time on the command connection; the other connection only waits for changes
    private val lock = Mutex()
    private val removals = Mutex()
    private var commands: MpdSocket? = null

    private var library: List<Song>? = null
    private var queue: List<Song> = emptyList()

    // MPD's id of each song in [queue]: it stays when another client moves the song meanwhile
    private var queueIds: List<String> = emptyList()
    private var playState = "stop"
    private var onPosition: (PositionUpdate) -> Unit = {}

    /**
     * Connects and reports MPD's queue with [onWindow] whenever it changes, and its position with [onPosition] when
     * asked, until the connection ends or the caller is canceled.
     */
    suspend fun connect(
        address: String,
        port: Int,
        password: String?,
        onConnected: () -> Unit,
        onWindow: (QueueWindowUpdate) -> Unit,
        onPosition: (PositionUpdate) -> Unit,
    ) {
        this.onPosition = onPosition
        val commandSocket = openMpdSocket(
            address = address,
            port = port
        )
        val idleSocket = try {
            openMpdSocket(
                address = address,
                port = port
            )
        } catch (e: Exception) {
            commandSocket.close()
            throw e
        }
        try {
            if (!password.isNullOrEmpty()) {
                commandSocket.command("password ${quote(password)}")
                idleSocket.command("password ${quote(password)}")
            }
            // Pictures in a few large chunks instead of many 8 KiB ones; servers before 0.22.4 don't know it
            runCatching {
                commandSocket.command("binarylimit 1048576")
            }.onFailure {
                currentCoroutineContext().ensureActive()
            }
            commands = commandSocket
            library = null
            readQueue()
            onConnected()
            onWindow(window())
            coroutineScope {
                // MPD closes a connection unused for its connection_timeout, 60 s by default; one waiting in idle it spares
                launch {
                    while (true) {
                        delay(30.seconds)
                        command("ping")
                    }
                }
                while (true) {
                    val changed =
                        idleSocket.idle("idle player playlist database mixer options").mapTo(HashSet()) {
                            it.second
                        }
                    if ("database" in changed) {
                        library = null
                    }
                    if ("playlist" in changed) {
                        readQueue()
                    }
                    onWindow(window())
                }
            }
        } finally {
            commands = null
            commandSocket.close()
            idleSocket.close()
        }
    }

    fun send(command: WebSocketCommand) {
        scope.launch {
            try {
                play(command)
            } catch (e: Exception) {
                ensureActive()
                Logger.e(e) {
                    "MPD: ${command::class.simpleName} failed"
                }
                if (e is MpdException && e.isDenied) {
                    onDenied()
                }
            }
        }
    }

    private suspend fun play(command: WebSocketCommand) {
        when (command) {
            // A new queue replaces MPD's, also what other clients queued
            is SetPlaylistCommand -> commandList(
                buildList {
                    add("clear")
                    command.songs.mapTo(this) {
                        "add ${quote(it.path)}"
                    }
                    add("play ${command.currentSongIndex}")
                }
            )

            is PlaySongCommand -> {
                // The queue may have changed since the tap: then the copy closest to the tapped place
                val position = queue.indices.filter {
                    queue[it].path == command.song.path
                }.minByOrNull {
                    abs(it - (command.index ?: 0))
                }
                if (position != null) {
                    command("playid ${queueIds[position]}")
                } else {
                    commandList(
                        listOf(
                            "add ${quote(command.song.path)}",
                            "play ${queue.size}"
                        )
                    )
                }
            }

            // Another client may have changed the queue meanwhile
            is MoveInQueueCommand -> {
                val song = songs(command("playlistinfo ${command.from}")).singleOrNull()
                if (song?.path == command.path) {
                    command("move ${command.from} ${command.to}")
                }
            }

            is RemoveFromQueueCommand -> {
                // One after the other, so quick removals of a song's copies each find the ones still there
                removals.withLock {
                    val copies = command("playlistfind file ${quote(command.path)}")
                    val positions = copies.filter {
                        it.first == "Pos"
                    }
                    val ids = copies.filter {
                        it.first == "Id"
                    }
                    val closest = positions.indices.minByOrNull {
                        abs(positions[it].second.toInt() - command.index)
                    }
                    if (closest != null) {
                        command("deleteid ${ids[closest].second}")
                    }
                }
            }

            PauseCommand -> command("pause 1")
            is SeekCommand -> command("seekcur ${command.position}")
            is SetVolumeCommand -> command("setvol ${(command.volume * 100).roundToInt()}")
            is ShuffleCommand -> command("random ${if (command.shuffle) 1 else 0}")
            // MPD repeats one song with repeat and single both on
            is RepeatCommand -> commandList(
                listOf(
                    "repeat ${if (command.mode == RepeatMode.None) 0 else 1}",
                    "single ${if (command.mode == RepeatMode.One) 1 else 0}"
                )
            )

            ResumeCommand -> command(
                if (playState == "stop") {
                    "play"
                } else {
                    "pause 0"
                }
            )

            NextCommand -> command("next")
            PreviousCommand -> command("previous")
            // MPD only plays on its own outputs
            is PlayHereCommand -> Unit
            is AnswerApprovalCommand -> Unit
            // MPD has no tags to pick by
            is RadioCommand -> Unit
            is PositionCommand -> command("status").toMap()["elapsed"]?.toDoubleOrNull()?.let {
                onPosition(
                    PositionUpdate(
                        sentAtMs = command.sentAtMs,
                        positionMs = (it * 1000).toLong()
                    )
                )
            }
        }
    }

    /**
     * Answers the [LibraryRoutes] MPD can serve, from its library and stored playlists; the others fail, so their
     * calls return nothing.
     */
    suspend fun answer(
        route: String,
        body: String,
    ): String = when (route) {
        LibraryRoutes.SONGS -> Json.encodeToString(library())

        LibraryRoutes.SONG_BY_PATH -> {
            val path = Json.decodeFromString<String>(body)
            Json.encodeToString(library().find {
                it.path == path
            })
        }

        LibraryRoutes.SONGS_SEARCH -> {
            val query = Json.decodeFromString<String>(body)
            Json.encodeToString(
                library().filter { (val title, val album, val artist) ->
                    listOfNotNull(title, artist, album).any {
                        it.containsText(query)
                    }
                }
            )
        }

        LibraryRoutes.PLAYLISTS -> Json.encodeToString(playlists())

        LibraryRoutes.PLAYLISTS_SEARCH -> {
            val query = Json.decodeFromString<String>(body)
            Json.encodeToString(
                playlists().filter {
                    it.name.containsText(query)
                }
            )
        }

        LibraryRoutes.PLAYLIST_SONGS -> {
            val name = Json.decodeFromString<String>(body)
            Json.encodeToString(songs(command("listplaylistinfo ${quote(name)}")))
        }

        // A stored playlist on MPD, which its other clients can play too; MPD keeps no artwork
        LibraryRoutes.PLAYLIST_SAVE -> {
            val request = Json.decodeFromString<PlaylistSaveRequest>(body)
            val name = request.playlist.name
            // playlistadd would add to the other playlist of that name
            if (
                name != request.oldName &&
                playlists().any {
                    it.name == name
                }
            ) {
                throw MpdException("A playlist named $name exists")
            }
            // MPD can't make an empty playlist: it gets any song, which is taken out again
            val songs = request.playlist.songs.ifEmpty {
                library().take(1).ifEmpty {
                    throw MpdException("Without songs in its library MPD can't store an empty playlist")
                }
            }
            commandList(
                buildList {
                    request.oldName?.let {
                        add("rm ${quote(it)}")
                    }
                    songs.mapTo(this) {
                        "playlistadd ${quote(name)} ${quote(it.path)}"
                    }
                    if (request.playlist.songs.isEmpty()) {
                        add("playlistclear ${quote(name)}")
                    }
                }
            )
            Json.encodeToString(Unit)
        }

        LibraryRoutes.PLAYLIST_DELETE -> {
            command("rm ${quote(Json.decodeFromString<String>(body))}")
            Json.encodeToString(Unit)
        }

        else -> throw MpdException("MPD can't answer $route")
    }

    /**
     * The song's embedded picture, else the cover file in its folder; null when it has neither.
     */
    suspend fun artwork(path: String): ByteArray? = picture(
        command = "readpicture",
        path = path
    ) ?: picture(
        command = "albumart",
        path = path
    )

    private suspend fun picture(
        command: String,
        path: String,
    ): ByteArray? {
        var data = ByteArray(0)
        do {
            val [pairs, bytes] = try {
                lock.withLock {
                    connected().binary("$command ${quote(path)} ${data.size}")
                }
            } catch (_: MpdException) {
                // No such picture
                return null
            }
            val size = pairs.toMap()["size"]?.toIntOrNull() ?: return null
            if (bytes.isEmpty()) {
                return null
            }
            data += bytes
        } while (data.size < size)
        return data
    }

    private suspend fun readQueue() {
        val pairs = mutableListOf<Pair<String, String>>()
        // In parts: MPD closes the connection on an answer over 8 MB, by default. A change in between is reported by idle
        do {
            val start = pairs.count {
                it.first == "Id"
            }
            val part = try {
                command("playlistinfo $start:${start + 2000}")
            } catch (e: MpdException) {
                if (start == 0) {
                    throw e
                }
                // The queue got shorter in between
                emptyList()
            }
            pairs += part
        } while (part.isNotEmpty())
        val songs = songs(pairs)
        queueIds = pairs.filter {
            it.first == "Id"
        }.map {
            it.second
        }
        queue = songs
    }

    private suspend fun window(): QueueWindowUpdate {
        val status = command("status").toMap()
        playState = status["state"] ?: "stop"
        val position = status["song"]?.toIntOrNull()
        return QueueWindowUpdate(
            current = position?.let(queue::getOrNull),
            next = status["nextsong"]?.toIntOrNull()?.let(queue::getOrNull),
            previous = position?.let {
                queue.getOrNull(it - 1)
            },
            isPlaying = playState == "play",
            queue = queue,
            currentIndex = position,
            position = status["elapsed"]?.toDoubleOrNull()?.toInt(),
            // -1 where MPD has no mixer to set
            volume = status["volume"]?.toIntOrNull()?.takeIf {
                it >= 0
            }?.let {
                it / 100f
            },
            shuffle = status["random"] == "1",
            repeatMode = when {
                status["repeat"] != "1" -> RepeatMode.None
                status["single"] == "1" -> RepeatMode.One
                else -> RepeatMode.All
            }
        )
    }

    private suspend fun library() = library ?: songs(command("listallinfo")).also {
        library = it
    }

    private suspend fun playlists() =
        command("listplaylists").filter {
            it.first == "playlist"
        }.map {
            Playlist(name = it.second)
        }

    private suspend fun command(line: String) = lock.withLock {
        connected().command(line)
    }

    // MPD runs [lines] in order and stops at the first failing one. It closes the connection on a list over 2 MB, by
    // default, and on an empty line. 200 lines stay below that with the longest paths (4 KB, twice that when quoted).
    // Not cancellable between the parts: a playlist would be left half saved
    private suspend fun commandList(lines: List<String>) = withContext(NonCancellable) {
        lock.withLock {
            for (part in lines.chunked(200)) {
                connected().command(
                    part.joinToString(
                        separator = "\n",
                        prefix = "command_list_begin\n",
                        postfix = "\ncommand_list_end"
                    )
                )
            }
        }
    }

    private fun connected() = commands ?: throw MpdException("Not connected")

    /**
     * The songs of an answer: each starts with its `file`; the first value of a tag counts, e.g. of several artists.
     */
    private fun songs(pairs: List<Pair<String, String>>): List<Song> {
        val songs = mutableListOf<Song>()
        var tags = mutableMapOf<String, String>()
        fun add() {
            tags["file"]?.let { file ->
                songs += Song(
                    path = file,
                    title = tags["Title"] ?: file.substringAfterLast('/').substringBeforeLast('.'),
                    artist = tags["Artist"] ?: tags["AlbumArtist"] ?: "Unknown artist",
                    album = tags["Album"],
                    duration = tags["Time"]?.toIntOrNull() ?: tags["duration"]?.toDoubleOrNull()?.toInt()
                )
            }
        }
        for ([key, value] in pairs) {
            // Folders and playlists in a listing end the song before them too
            if (key == "file" || key == "directory" || key == "playlist") {
                add()
                tags = mutableMapOf()
            }
            if (key !in tags) {
                tags[key] = value
            }
        }
        add()
        return songs
    }

    // A line break, e.g. pasted with a password, would end the command early
    private fun quote(argument: String) =
        "\"" + argument.replace("\\", "\\\\").replace("\"", "\\\"").filterNot {
            it == '\n' || it == '\r'
        } + "\""
}
