package dr.ulysses.api.external

import io.ktor.client.*
import io.ktor.client.plugins.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal val http = HttpClient {
    // MusicBrainz is often busy and then answers about half of the requests with 503, also within the limit
    install(HttpRequestRetry) {
        maxRetries = 8
        retryIf { _, response ->
            response.status == HttpStatusCode.ServiceUnavailable
        }
        // It also drops connections then
        retryOnExceptionIf(maxRetries = 2) { request, _ ->
            request.url.host == "musicbrainz.org"
        }
        constantDelay(2.seconds.inWholeMilliseconds)
    }
}
internal val json = Json {
    ignoreUnknownKeys = true
    // A null where a list or text belongs, as language models write, is its default
    coerceInputValues = true
}

/**
 * Asks [url] for JSON within the service's rate limit: past it, Deezer answers "Quota limit exceeded" and iTunes 429,
 * which turned songs into "no match" at random during Auto-sort.
 */
internal suspend inline fun <reified T> getJson(
    url: String,
    crossinline block: HttpRequestBuilder.() -> Unit = {},
): T {
    when {
        url.startsWith("https://api.deezer.com/") -> DEEZER_LIMIT.acquire()
        // shortcut: iTunes allows about 20 a minute, too few to wait for in Auto-sort; Deezer and AcoustID cover it
        url.startsWith("https://itunes.apple.com/") -> check(ITUNES_LIMIT.tryAcquire()) {
            "$url: over its limit"
        }

        url.startsWith("https://musicbrainz.org/") -> MUSICBRAINZ_LIMIT.acquire()
        url.startsWith("https://api.discogs.com/") -> DISCOGS_LIMIT.acquire()
    }
    val body = getText(
        HttpRequestBuilder().apply {
            url(url)
            block()
        }
    )
    // Deezer answers its errors with 200
    check(!body.startsWith("{\"error\"")) {
        "$url: $body"
    }
    return json.decodeFromString(body)
}

/**
 * MusicBrainz, Discogs and LRCLIB ask clients to name themselves.
 */
internal fun HttpRequestBuilder.nameClient() = header(
    key = HttpHeaders.UserAgent,
    value = "Kristine music player"
)

/**
 * The answer to [request]; the web app asks Deezer in another way.
 */
internal expect suspend fun getText(request: HttpRequestBuilder): String

internal suspend fun getTextOverHttp(request: HttpRequestBuilder): String {
    val response = http.get(request)
    check(response.status.isSuccess()) {
        "${request.url.buildString()}: ${response.status}"
    }
    return response.bodyAsText()
}

/**
 * At most [count] calls in any [window].
 */
internal class RateLimit(
    private val count: Int,
    private val window: Duration,
) {
    private val mutex = Mutex()
    private val calls = ArrayDeque<TimeMark>()

    /**
     * Waits for a free slot.
     */
    suspend fun acquire() {
        while (!tryAcquire()) {
            delay(window / count)
        }
    }

    /**
     * Takes a slot if one is free.
     */
    suspend fun tryAcquire(): Boolean = mutex.withLock {
        while (
            calls.firstOrNull()?.let {
                it.elapsedNow() >= window
            } == true
        ) {
            calls.removeFirst()
        }
        (calls.size < count).also { isFree ->
            if (isFree) {
                calls.addLast(TimeSource.Monotonic.markNow())
            }
        }
    }
}

// Deezer allows 50 in 5 s; a margin for the clock and other Deezer use of this device
internal val DEEZER_LIMIT = RateLimit(
    count = 40,
    window = 5.seconds
)
internal val ITUNES_LIMIT = RateLimit(
    count = 20,
    window = 60.seconds
)

// MusicBrainz blocks an address that asks more than once a second on average
internal val MUSICBRAINZ_LIMIT = RateLimit(
    count = 1,
    window = 1.2.seconds
)

// Discogs allows 60 a minute with a token
internal val DISCOGS_LIMIT = RateLimit(
    count = 50,
    window = 60.seconds
)
internal val ACOUSTID_LIMIT = RateLimit(
    count = 3,
    window = 1.seconds
)
