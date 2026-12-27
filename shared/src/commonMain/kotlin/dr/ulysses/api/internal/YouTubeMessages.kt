package dr.ulysses.api.internal

import dr.ulysses.entities.YouTubeVideo
import kotlinx.serialization.Serializable

/**
 * What a web app asks a Kristine server for on [LibraryRoutes.YOUTUBE_ROUTE], one per connection: a browser can neither
 * run yt-dlp nor read YouTube's pages. The server keeps nothing of it.
 */
@Serializable
internal sealed interface YouTubeRequest

@Serializable
internal data class VideosRequest(val link: String) : YouTubeRequest

/**
 * Answered with [YouTubeProgress], then a [YouTubeFile].
 */
@Serializable
internal data class AudioRequest(val query: String) : YouTubeRequest

@Serializable
internal data class PrintRequest(val link: String) : YouTubeRequest

@Serializable
internal sealed interface YouTubeAnswer

@Serializable
internal data class YouTubeVideos(val videos: List<YouTubeVideo>) : YouTubeAnswer

@Serializable
internal data class YouTubePrint(val print: IntArray?) : YouTubeAnswer

/**
 * A line of yt-dlp's.
 */
@Serializable
internal data class YouTubeProgress(val line: String) : YouTubeAnswer

/**
 * An audio file of [size] bytes, which follow as binary messages.
 */
@Serializable
internal data class YouTubeFile(
    val extension: String,
    val size: Long,
) : YouTubeAnswer

@Serializable
internal data class YouTubeFailure(val reason: String) : YouTubeAnswer
