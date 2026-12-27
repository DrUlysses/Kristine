package dr.ulysses.entities

import dr.ulysses.Logger
import dr.ulysses.api.external.Catalog
import dr.ulysses.api.external.CatalogAlbum
import dr.ulysses.api.external.MetadataSearch
import dr.ulysses.api.internal.*
import dr.ulysses.models.MainViewModel
import dr.ulysses.ui.views.onSongSave
import io.ktor.http.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

/**
 * Whether songs can be downloaded into this device's library: always in the apps; in the browser when it may write to
 * the music folder and knows a Kristine server, which runs yt-dlp for it.
 */
expect val canDownloadSongs: StateFlow<Boolean>

/**
 * Downloads the audio of the first YouTube result for [query] into the music folder, named [fileName] plus the
 * format's extension, and returns the new file's path. Fails, never touching the music folder's files, when a file
 * of that name exists there in any format. [onProgress] gets yt-dlp's progress lines as they come.
 */
expect suspend fun downloadAudio(
    query: String,
    fileName: String,
    onProgress: (String) -> Unit = {},
): String

/**
 * The percent and speed of a yt-dlp progress line like "[download]  45.3% of 3.45MiB at 1.23MiB/s ETA 00:02", or
 * null for any other line.
 */
internal fun downloadProgressOf(line: String): Pair<Int, String?>? {
    val match = DOWNLOAD_PROGRESS.find(line) ?: return null
    return match.groupValues[1].toDouble().toInt() to match.groupValues[2].ifEmpty {
        null
    }
}

private val DOWNLOAD_PROGRESS = Regex("""\[download]\s+(\d+(?:\.\d+)?)%(?:.*?\bat\s+(\S+/s))?""")

/**
 * A video of a YouTube link: its page, its name, "Channel - Title", the title of the playlist the link names, empty
 * for a single video, and its length in seconds.
 */
@Serializable
data class YouTubeVideo(
    val url: String,
    val name: String,
    val playlist: String,
    val duration: Int?,
)

/**
 * The YouTube video at [link], or every video of the playlist there, without downloading them.
 */
expect suspend fun youTubeVideos(link: String): List<YouTubeVideo>

/**
 * The sound print of the YouTube video at [link], as [dr.ulysses.api.external.rawFingerprint]; its audio is only
 * downloaded for that, never into the music folder.
 */
expect suspend fun youTubeFingerprint(link: String): IntArray?

/**
 * Gets the file of a song whose file is missing ([Song.State.NotDownloaded]) with yt-dlp.
 */
object SongDownloader {
    @Serializable
    sealed interface Status {
        @Serializable
        data object Running : Status

        @Serializable
        data class Failed(val reason: String) : Status
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val localStatus = MutableStateFlow(emptyMap<String, Status>())

    /**
     * The download running on this device: the song, which of how many (a playlist's), and how far it is.
     */
    data class Progress(
        val name: String,
        val number: Int = 1,
        val total: Int = 1,
        val percent: Int? = null,
        val speed: String? = null,
    ) {
        // "2 of 10 · Song name · 45% · 1.2MiB/s"
        val text = listOfNotNull(
            "$number of $total".takeIf {
                total > 1
            },
            name,
            percent?.let {
                "$it%"
            },
            speed
        ).joinToString(" · ")
    }

    /**
     * The latest download started on this device, null while none runs; a server's downloads aren't in it.
     */
    val progress: StateFlow<Progress?>
        field = MutableStateFlow<Progress?>(null)

    /**
     * Runs [download] as [start] in [progress], with yt-dlp's progress lines filling in percent and speed.
     */
    private suspend fun <T> tracked(
        start: Progress,
        download: suspend (onProgress: (String) -> Unit) -> T,
    ): T {
        progress.value = start
        try {
            return download { line ->
                downloadProgressOf(line)?.let { (percent, speed) ->
                    progress.update {
                        it?.copy(
                            percent = percent,
                            speed = speed ?: it.speed
                        )
                    }
                }
            }
        } finally {
            // Another download may have started meanwhile; it keeps the place
            progress.compareAndSet(
                expect = progress.value?.takeIf {
                    it.name == start.name && it.number == start.number
                },
                update = null
            )
        }
    }

    /**
     * By the path of the song, or by [linkKey] for a download from a link; what isn't listed never ran or succeeded.
     */
    val status: StateFlow<Map<String, Status>> = LibraryTasks.localOrRemote(
        local = localStatus,
        remote = LibraryTasks.downloads
    )

    private val YOUTUBE_HOSTS = setOf(
        "youtube.com",
        "music.youtube.com",
        "youtu.be"
    )

    private val UNSAFE_IN_FILE_NAME = Regex("""[/\\:*?"<>|%]""")

    // File systems take 255 bytes, a Russian title up to 200 of them; yt-dlp adds endings like ".webm.part"
    private const val MAX_FILE_NAME_BYTES = 230

    internal fun safeFileName(name: String): String {
        val safe = name.replace(
            regex = UNSAFE_IN_FILE_NAME,
            replacement = "_"
        )
        val bytes = safe.encodeToByteArray()
        return if (bytes.size <= MAX_FILE_NAME_BYTES) {
            safe
        } else {
            // A character cut in half reads as U+FFFD
            bytes.decodeToString(
                endIndex = MAX_FILE_NAME_BYTES
            ).trimEnd('\uFFFD', ' ')
        }
    }

    // Two links downloaded into one playlist would otherwise overwrite each other's song
    private val playlistMutex = Mutex()

    /**
     * Runs [download] in the background as [key] in [status], unless that runs already, then reloads the lists.
     */
    private fun launchAs(
        key: String,
        name: String,
        download: suspend () -> Unit,
    ) {
        // Checked and claimed in one step: two taps, or two clients of a server, start one download
        val before = localStatus.getAndUpdate {
            it + (key to Status.Running)
        }
        if (before[key] == Status.Running) {
            return
        }
        scope.launch {
            val result = runCatching {
                // For no file in particular: a browser asks for its folder only shortly after a click
                allowChanges(emptyList())
                download()
            }.onFailure {
                currentCoroutineContext().ensureActive()
                Logger.e(it) {
                    "Downloading $name failed"
                }
            }
            localStatus.update { status ->
                result.fold(
                    onSuccess = {
                        status - key
                    },
                    onFailure = {
                        status + (key to Status.Failed(it.message.orEmpty()))
                    }
                )
            }
            MainViewModel.loadSongs()
        }
    }

    fun download(song: Song) {
        if (isRemote) {
            LibraryTasks.send(DownloadCommand(song))
            return
        }
        // A song that has its file must never be replaced by a download
        if (song.state != Song.State.NotDownloaded) {
            return
        }
        launchAs(
            key = song.path,
            name = "${song.artist} - ${song.title}"
        ) {
            val title = MetadataSearch.clean(song.title)
            // A bare number like a track number says less than the file name
            val query = if (title.isBlank() || title.all(Char::isDigit)) {
                MetadataSearch.clean(song.fileName)
            } else {
                "${MetadataSearch.clean(song.artist)} $title"
            }
            val path = tracked(
                start = Progress(
                    name = song.title
                )
            ) { onProgress ->
                downloadAudio(
                    query = "ytsearch1:$query",
                    // The old file's name, so a later scan recognizes the file; it often says more than a title
                    // like "3"
                    fileName = safeFileName(song.fileName),
                    onProgress = onProgress
                )
            }
            SongRepository.relink(
                oldPath = song.path,
                newPath = path
            )
            // The file gets this entry's metadata, so a later scan keeps the entry as it is
            val _ = onSongSave(
                song.copy(
                    path = path,
                    artwork = SongRepository.getArtwork(path)
                )
            ).getOrThrow()
        }
    }

    /**
     * Identifies a download of a track of [album] in [status].
     */
    fun linkKey(
        album: CatalogAlbum,
        title: String,
    ) = "${album.id}|${Catalog.key(title)}"

    /**
     * Whether yt-dlp may be given [text]: a YouTube page, never an option or a file.
     */
    fun isYouTubeLink(text: String): Boolean {
        val url = parseUrl(text.trim()) ?: return false
        return url.protocol.isSecure() && url.host.removePrefix("www.").removePrefix("m.") in YOUTUBE_HOSTS
    }

    /**
     * Gets a track of [album] that the library lacks from a YouTube [link] the user found, and adds it as a sorted
     * song with the album's tags and cover.
     */
    fun downloadFromLink(
        link: String,
        artist: String,
        album: CatalogAlbum,
        title: String,
    ) {
        if (isRemote) {
            LibraryTasks.send(
                DownloadFromLinkCommand(
                    link = link,
                    artist = artist,
                    album = album,
                    title = title
                )
            )
            return
        }
        if (!isYouTubeLink(link)) {
            return
        }
        launchAs(
            key = linkKey(
                album = album,
                title = title
            ),
            name = "$artist - $title from $link"
        ) {
            val path = tracked(
                start = Progress(
                    name = title
                )
            ) { onProgress ->
                downloadAudio(
                    query = link.trim(),
                    fileName = safeFileName("$artist - $title"),
                    onProgress = onProgress
                )
            }
            val song = inLibrarySpelling(
                song = Song(
                    path = path,
                    title = plainTitle(title),
                    album = album.title,
                    artist = artist,
                    artwork = Catalog.cover(album),
                    duration = getDurationFromMetadata(path),
                    state = Song.State.Sorted
                ),
                library = SongRepository.getAllSongs()
            )
            // Tagged and filed in its Artist / Album folder like any sorted song
            checkNotNull(MainViewModel.saveSong(song)) {
                "The downloaded file can't be tagged"
            }
        }
    }

    /**
     * Puts [song] at the end of the playlist [name], made when there's none; a song it has already stays where it is.
     */
    private suspend fun addToPlaylist(
        name: String,
        song: Song,
    ) = playlistMutex.withLock {
        // The song is on this device, also when a server was connected during the download
        val stored = PlaylistRepository.getAllPlaylists(
            onThisDevice = true
        ).find {
            it.name == name
        }
        val songs = if (stored == null) {
            emptyList()
        } else {
            PlaylistRepository.getPlaylistSongs(
                playlistName = name,
                onThisDevice = true
            )
        }
        if (
            songs.any {
                it.path == song.path
            }
        ) {
            return@withLock
        }
        val target = stored ?: Playlist(
            name = name
        )
        PlaylistRepository.save(
            playlist = target.copy(
                songs = songs + song
            ),
            oldName = stored?.name,
            onThisDevice = true
        )
        MainViewModel.loadPlaylists()
    }

    private suspend fun <T> retryOnce(block: suspend () -> T): Result<T> = runCatching {
        block()
    }.onFailure {
        currentCoroutineContext().ensureActive()
    }.recoverCatching {
        block()
    }.onFailure {
        currentCoroutineContext().ensureActive()
    }

    /**
     * Downloads the YouTube video, or every video of the playlist, at [link] as unsorted songs; their status is kept
     * by the link. With [playlist], each song also joins the playlist of that name as it comes, the YouTube
     * playlist's title when it's blank; a song the library has already joins it without a download.
     */
    fun downloadLink(
        link: String,
        playlist: String? = null,
    ) {
        if (isRemote) {
            LibraryTasks.send(
                DownloadLinkCommand(
                    link = link,
                    playlist = playlist
                )
            )
            return
        }
        val key = link.trim()
        if (!isYouTubeLink(key)) {
            return
        }
        launchAs(
            key = key,
            name = "from $key"
        ) {
            val videos = youTubeVideos(key)
            val playlistName = playlist?.ifBlank {
                videos.firstOrNull()?.let {
                    it.playlist.ifBlank {
                        it.name
                    }
                }
            }
            val library = if (playlistName == null) {
                emptyList()
            } else {
                SongRepository.getAllSongs()
            }
            val names = HashSet<String>()
            var lastFailure: String? = null
            // One by one: yt-dlp's own playlist downloads get refused by YouTube on Android
            val downloaded = videos.count { video ->
                val title = video.name.substringAfter(" - ")
                val plainName = video.name.removeSuffix(title) + plainTitle(title)
                // Two videos with one name, "01 - Title" and "02 - Title": the second keeps its own
                val shownName = if (names.add(plainName.lowercase())) {
                    plainName
                } else {
                    video.name
                }
                val name = safeFileName(shownName)
                // Downloaded before: its file still has the name, or its tags the "Channel - Title"
                val known = library.find { song ->
                    song.fileName == name || song.fileName == safeFileName(video.name) ||
                            listOf(shownName, video.name).any {
                                it.equals(
                                    other = "${song.artist} - ${song.title}",
                                    ignoreCase = true
                                )
                            }
                }
                if (known != null && playlistName != null) {
                    addToPlaylist(
                        name = playlistName,
                        song = known
                    )
                    return@count true
                }
                // YouTube refuses a download now and then (403); the second try usually gets it
                retryOnce {
                    tracked(
                        start = Progress(
                            name = name,
                            number = videos.indexOf(video) + 1,
                            total = videos.size
                        )
                    ) { onProgress ->
                        downloadAudio(
                            query = video.url,
                            fileName = name,
                            onProgress = onProgress
                        )
                    }
                }
                    // Removed or private, or a song the library has already
                    .onFailure {
                        lastFailure = it.message
                        Logger.w(it) {
                            "Downloading ${video.url} of $key failed"
                        }
                    }.onSuccess { path ->
                        // "Channel - Title" until the song is sorted
                        val song = Song(
                            path = path,
                            title = name.substringAfter(" - "),
                            artist = name.substringBefore(
                                delimiter = " - ",
                                missingDelimiterValue = ""
                            ),
                            duration = getDurationFromMetadata(path)
                        )
                        SongRepository.upsert(song)
                        playlistName?.let {
                            addToPlaylist(
                                name = it,
                                song = song
                            )
                        }
                    }.isSuccess
            }
            check(downloaded > 0) {
                if (videos.size == 1) {
                    lastFailure.orEmpty()
                } else {
                    "None of the ${videos.size} videos could be downloaded. The last one: $lastFailure"
                }
            }
        }
    }
}
