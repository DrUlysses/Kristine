package dr.ulysses.entities

/**
 * yt-dlp's `--print` template that [youTubeVideosOf] reads: the video's id, its playlist's title (empty for a single
 * video) and "Channel - Title", split by tabs.
 */
internal const val VIDEO_LINE = "%(id)s\t%(playlist_title|)s\t%(channel,uploader|)s - %(title)s"

/**
 * The videos in yt-dlp's [output] of [VIDEO_LINE]s; other lines, like errors, are skipped.
 */
internal fun youTubeVideosOf(output: String): List<YouTubeVideo> = output.lines().mapNotNull { line ->
    val parts = line.split(
        '\t',
        limit = 3
    )
    if (parts.size != 3 || parts[0].isBlank()) {
        return@mapNotNull null
    }
    YouTubeVideo(
        url = "https://www.youtube.com/watch?v=${parts[0]}",
        name = parts[2].trim(),
        playlist = parts[1].trim()
    )
}
