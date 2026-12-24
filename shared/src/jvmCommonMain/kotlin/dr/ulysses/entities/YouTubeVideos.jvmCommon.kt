package dr.ulysses.entities

/**
 * yt-dlp's `--print` template that [youTubeVideosOf] reads: the video's id, its length in seconds (empty when
 * unknown), its playlist's title (empty for a single video) and "Channel - Title", split by tabs.
 */
internal const val VIDEO_LINE = "%(id)s\t%(duration|)s\t%(playlist_title|)s\t%(channel,uploader|)s - %(title)s"

/**
 * The videos in yt-dlp's [output] of [VIDEO_LINE]s; other lines, like errors, are skipped.
 */
internal fun youTubeVideosOf(output: String): List<YouTubeVideo> = output.lines().mapNotNull { line ->
    val parts = line.split(
        '\t',
        limit = 4
    )
    if (parts.size != 4 || parts[0].isBlank()) {
        return@mapNotNull null
    }
    YouTubeVideo(
        url = "https://www.youtube.com/watch?v=${parts[0]}",
        name = parts[3].trim(),
        playlist = parts[2].trim(),
        duration = parts[1].toDoubleOrNull()?.toInt()
    )
}
