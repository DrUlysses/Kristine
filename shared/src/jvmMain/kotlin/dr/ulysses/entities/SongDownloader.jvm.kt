package dr.ulysses.entities

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.io.path.createTempDirectory

actual suspend fun downloadAudio(
    query: String,
    fileName: String,
    onProgress: (String) -> Unit,
): String = withContext(Dispatchers.IO) {
    val folder = File(songsFolder())
    // Usually another copy of the same song, which then already has its own entry
    folder.listFiles()?.find {
        it.nameWithoutExtension == fileName
    }?.let {
        error("${it.name} already exists in $folder")
    }
    withYouTubeAudio(
        query = query,
        fileName = fileName,
        onProgress = onProgress
    ) { downloaded ->
        // copyTo refuses to overwrite, should a file of that name have appeared meanwhile
        val target = downloaded.copyTo(File(folder, downloaded.name))
        "file:///" + target.absolutePath
    }
}

// yt-dlp works in a folder of its own: in the music folder it would take an existing file of the same name for its
// download, and change or delete it
internal actual suspend fun <T> withYouTubeAudio(
    query: String,
    fileName: String,
    onProgress: (String) -> Unit,
    use: suspend (File) -> T,
): T = withContext(Dispatchers.IO) {
    val work = createTempDirectory("kristine-download").toFile()
    try {
        use(
            downloadMp3(
                query = query,
                work = work,
                fileName = fileName,
                onProgress = onProgress
            )
        )
    } finally {
        work.deleteRecursively()
    }
}

/**
 * The mp3 yt-dlp makes of [query] in [work].
 */
private suspend fun downloadMp3(
    query: String,
    work: File,
    fileName: String,
    onProgress: (String) -> Unit,
): File {
    val [exitCode, output] = ytDlp(
        "--extract-audio",
        "--audio-format", "mp3",
        "--no-playlist",
        "--quiet",
        // Progress lines despite --quiet, one per line, for the notification
        "--progress",
        "--newline",
        "--paths", work.absolutePath,
        "--output", "$fileName.%(ext)s",
        // The final file's path, printed once converted; --print alone would only simulate
        "--print", "after_move:filepath",
        "--no-simulate",
        "--embed-thumbnail", // becomes the artwork; needs ffmpeg, like --extract-audio
        "--embed-metadata", // YouTube's title and channel, until the song is sorted
        query,
        onLine = onProgress
    )
    check(exitCode == 0) {
        "yt-dlp failed: $output"
    }
    return File(output.lines().last())
}

actual suspend fun youTubeVideos(link: String): List<YouTubeVideo> = withContext(Dispatchers.IO) {
    val [exitCode, output] = ytDlp(
        "--flat-playlist",
        "--yes-playlist",
        "--print", VIDEO_LINE,
        link
    )
    check(exitCode == 0) {
        "yt-dlp failed: $output"
    }
    youTubeVideosOf(output)
}

/**
 * Runs yt-dlp with [arguments], giving [onLine] each line as it comes; its exit code, and its output with the
 * errors but without progress lines.
 */
// shortcut: java.lang.ProcessBuilder, as Kotlin has no API to run a program on the JVM
private suspend fun ytDlp(
    vararg arguments: String,
    onLine: (String) -> Unit = {},
): Pair<Int, String> = withContext(Dispatchers.IO) {
    val process = ProcessBuilder(
        "yt-dlp",
        // A network with broken IPv6 otherwise hangs on the first request; YouTube serves IPv4 everywhere
        "--force-ipv4",
        "--socket-timeout", "30",
        "--no-warnings",
        *arguments
    ).redirectErrorStream(true).start()
    val output = process.inputStream.bufferedReader().useLines { lines ->
        lines.onEach(onLine).filter {
            downloadProgressOf(it) == null
        }.joinToString("\n")
    }.trim()
    process.waitFor() to output
}
