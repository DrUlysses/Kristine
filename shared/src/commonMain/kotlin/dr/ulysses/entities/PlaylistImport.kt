package dr.ulysses.entities

import dr.ulysses.Logger
import dr.ulysses.api.external.MetadataSearch

/**
 * Turns each playlist file (.m3u, .m3u8) in [root] into a playlist of this library, named like the file, then
 * deletes the file. A playlist of that name gets the songs it lacks. Songs are matched like a server's: by path,
 * else by file name in the closest folders, else by the "Artist - Title" the file gives them. A file none of whose
 * songs are in the library stays. Returns how many files were imported.
 */
internal suspend fun importPlaylistFiles(root: String): Int {
    val files = playlistFiles(root)
    if (files.isEmpty()) {
        return 0
    }
    val library = SongRepository.getAllSongs()
    val playlists = PlaylistRepository.getAllPlaylists(
        onThisDevice = true
    ).associateBy {
        it.name
    }
    val imported = files.filter { file ->
        val songs = playlistFileSongs(
            file = file,
            library = library
        )
        if (songs.isEmpty()) {
            Logger.w {
                "None of the songs of $file are in the library; it stays"
            }
            return@filter false
        }
        val name = file.substringAfterLast('/').substringBeforeLast('.')
        val existing = playlists[name]
        if (existing == null) {
            PlaylistRepository.save(
                playlist = Playlist(
                    name = name,
                    songs = songs
                ),
                oldName = null,
                onThisDevice = true
            )
        } else {
            val had = PlaylistRepository.getPlaylistSongs(
                playlistName = name,
                onThisDevice = true
            )
            val paths = had.mapTo(HashSet()) {
                it.path
            }
            PlaylistRepository.save(
                playlist = existing.copy(
                    songs = had + songs.filter {
                        it.path !in paths
                    }
                ),
                oldName = name,
                onThisDevice = true
            )
        }
        true
    }
    // All at once, or Android asks for each file
    allowChanges(imported)
    imported.forEach {
        deleteSongFile(it)
    }
    return imported.size
}

/**
 * The songs of [library] that the playlist file [file] lists; empty when it can't be read.
 */
internal suspend fun playlistFileSongs(
    file: String,
    library: List<Song>,
): List<Song> = SongRepository.findMatches(
    songs = playlistEntries(
        file = file,
        text = readTextFile(file) ?: return emptyList()
    ),
    library = library
).filterNotNull().distinctBy {
    it.path
}

/**
 * The songs [text], the content of the playlist file at [file], lists: their paths resolved against the file's
 * folder, and the artist and title of an "#EXTINF:<seconds>,Artist - Title" line before them.
 */
internal fun playlistEntries(
    file: String,
    text: String,
): List<Song> {
    val folder = file.substringBeforeLast('/')
    var info: String? = null
    return text.lineSequence().map {
        it.trim().removePrefix("\uFEFF")
    }.mapNotNull { line ->
        when {
            line.startsWith("#EXTINF:") -> {
                info = line.substringAfter(',', "").trim()
                null
            }

            line.isEmpty() || line.startsWith("#") -> null
            else -> {
                val path = resolvedPath(
                    folder = folder,
                    entry = line
                )
                val segments = path.split('/')
                // Without "#EXTINF" the path names the song: "Artist - Title.mp3", else "Artist/Album/Title.mp3"
                val name = info ?: MetadataSearch.clean(segments.last().substringBeforeLast('.')).let {
                    if (" - " in it) {
                        it
                    } else {
                        "${segments.getOrNull(segments.size - 3).orEmpty()} - $it"
                    }
                }
                info = null
                Song(
                    path = path,
                    title = name.substringAfter(" - ").ifEmpty {
                        segments.last().substringBeforeLast('.')
                    },
                    artist = name.substringBefore(
                        delimiter = " - ",
                        missingDelimiterValue = ""
                    )
                )
            }
        }
    }.toList()
}

/**
 * [entry] of a playlist file in [folder] as an absolute path: relative or absolute, with "/" or "\", or a file URL.
 */
private fun resolvedPath(
    folder: String,
    entry: String,
): String {
    val path = entry.removePrefix("file://").replace('\\', '/')
    val joined = if (path.startsWith("/") || path.getOrNull(1) == ':') {
        path
    } else {
        "$folder/$path"
    }
    // "a/b/../c" is "a/c"
    val parts = ArrayDeque<String>()
    joined.split('/').forEach { part ->
        when (part) {
            "", "." -> Unit
            ".." -> parts.removeLastOrNull()
            else -> parts.addLast(part)
        }
    }
    return parts.joinToString(
        separator = "/",
        prefix = if (joined.startsWith("/")) {
            "/"
        } else {
            ""
        }
    )
}
