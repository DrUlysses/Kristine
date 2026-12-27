package dr.ulysses.player

import android.media.MediaMetadataRetriever
import dr.ulysses.entities.SongRepository
import dr.ulysses.entities.artworkFromFile
import dr.ulysses.entities.localFilePath
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.cio.*
import io.ktor.server.engine.*
import io.ktor.server.http.content.*
import io.ktor.server.plugins.*
import io.ktor.server.plugins.partialcontent.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetAddress
import kotlin.uuid.Uuid

/**
 * Hands a Cast device the current song and its cover over plain HTTP, as it refuses Kristine's own certificate. Only
 * [device] gets anything, only by an address nobody can guess, and only what plays. The library's server isn't
 * involved.
 */
internal class CastFiles(private val device: InetAddress) {
    private class Offer(
        val number: Int,
        val song: File,
        val cover: ByteArray?,
    )

    private val token = Uuid.random().toHexString()

    // The song before too: the device may still be reading it
    @Volatile
    private var offers = emptyList<Offer>()

    /**
     * Whether the device ever got through to this phone.
     */
    @Volatile
    var isReached = false
        private set

    private val server = embeddedServer(
        factory = CIO,
        port = 0
    ) {
        // The device seeks by asking for a part of the file
        install(PartialContent)
        routing {
            get("/$token/{number}/song") {
                val offer = offer() ?: return@get call.respond(HttpStatusCode.NotFound)
                if (!offer.song.isFile) {
                    return@get call.respond(HttpStatusCode.NotFound)
                }
                call.respond(
                    LocalFileContent(
                        file = offer.song,
                        contentType = ContentType.parse(castMimeType(offer.song.path))
                    )
                )
            }
            get("/$token/{number}/cover") {
                val cover = offer()?.cover ?: return@get call.respond(HttpStatusCode.NotFound)
                call.respondBytes(
                    bytes = cover,
                    contentType = coverType(cover)
                )
            }
        }
    }

    private fun RoutingContext.offer(): Offer? {
        if (InetAddress.getByName(call.request.origin.remoteAddress) != device) {
            return null
        }
        isReached = true
        // The device's player is a web page of another origin
        call.response.header(
            name = HttpHeaders.AccessControlAllowOrigin,
            value = "*"
        )
        val number = call.parameters["number"]?.toIntOrNull()
        return offers.find {
            it.number == number
        }
    }

    suspend fun start() {
        withContext(Dispatchers.IO) {
            server.start()
        }
    }

    suspend fun stop() = withContext(Dispatchers.IO) {
        server.stop(
            gracePeriodMillis = 0,
            timeoutMillis = 0
        )
    }

    /**
     * Offers the song at [path] and returns the address of its folder for a device that reaches this phone at [host].
     */
    suspend fun offer(
        path: String,
        cover: ByteArray?,
        host: InetAddress,
    ): String {
        val number = (offers.lastOrNull()?.number ?: 0) + 1
        offers = offers.takeLast(1) + Offer(
            number = number,
            song = File(localFilePath(path)),
            cover = cover
        )
        return URLBuilder(
            protocol = URLProtocol.HTTP,
            host = host.hostAddress.orEmpty().substringBefore('%'),
            port = server.engine.resolvedConnectors().first().port,
            pathSegments = listOf(token, number.toString())
        ).buildString()
    }
}

/**
 * The cover of the song at [path]: the file's own in full size, as a TV shows it large, else the one the app shows.
 */
internal suspend fun castCover(path: String): ByteArray? = withContext(Dispatchers.IO) {
    runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(localFilePath(path))
            retriever.embeddedPicture
        } finally {
            retriever.release()
        }
    }.getOrNull()
} ?: SongRepository.getArtwork(path) ?: artworkFromFile(path)

// Android knows neither all of them nor the names Cast devices expect
internal fun castMimeType(path: String) = when (path.substringAfterLast('.').lowercase()) {
    "mp3" -> "audio/mpeg"
    "flac" -> "audio/flac"
    "wav" -> "audio/wav"
    "ogg", "opus" -> "audio/ogg"
    "m4a" -> "audio/mp4"
    "aac" -> "audio/aac"
    else -> "audio/x-ms-wma"
}

private fun coverType(cover: ByteArray) = when (cover.firstOrNull()) {
    0x89.toByte() -> ContentType.Image.PNG
    'R'.code.toByte() -> ContentType("image", "webp")
    'G'.code.toByte() -> ContentType.Image.GIF
    else -> ContentType.Image.JPEG
}
