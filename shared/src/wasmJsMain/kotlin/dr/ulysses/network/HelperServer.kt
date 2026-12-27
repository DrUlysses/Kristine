package dr.ulysses.network

import io.ktor.client.*
import io.ktor.client.engine.js.*
import io.ktor.client.plugins.websocket.*
import io.ktor.client.request.*
import io.ktor.http.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * The server [HelperServer] is; null when the web app was never connected to one.
 */
internal fun List<RecentServer>.helper(): RecentServer? = firstOrNull {
    it.type == ServerType.Kristine
}

/**
 * The Kristine server that does what a browser can't: talk to MPD and to YouTube. It's the one last connected to, also
 * while the web app shows its own library or MPD's.
 */
internal object HelperServer {
    private val client = HttpClient(Js) {
        install(WebSockets)
    }

    /**
     * Runs [talk] on the server's WebSocket at [route]; throws when there is no such server, or it can't be reached.
     */
    suspend fun <T> connect(
        route: String,
        parameters: Map<String, String> = emptyMap(),
        talk: suspend DefaultClientWebSocketSession.() -> T,
    ): T {
        val server = checkNotNull(NetworkManager.recentServers.value.helper()) {
            "A browser needs a Kristine server for this. Connect to one first"
        }
        val address = "${server.address}:${server.port}"
        val key = ServerKeys.get(address) ?: error(
            whyRefused(
                address = address,
                key = null
            )
        )
        var isOpen = false
        var result: Result<T>? = null
        try {
            client.wss(
                host = server.address,
                port = server.port,
                path = route,
                request = {
                    parameters.forEach { (name, value) ->
                        parameter(
                            key = name,
                            value = value
                        )
                    }
                    socketProtocols(key)
                }
            ) {
                isOpen = true
                result = Result.success(talk())
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (isOpen) {
                throw e
            }
            error(
                whyRefused(
                    address = address,
                    key = key
                )
            )
        }
        return checkNotNull(result) {
            "The connection to $address ended"
        }.getOrThrow()
    }

    // A page isn't told why a WebSocket doesn't open
    private suspend fun whyRefused(
        address: String,
        key: String?,
    ): String {
        val answer = runCatching {
            client.get("https://$address$DEVICE_ROUTE") {
                key?.let(::bearerAuth)
            }.status
        }.onFailure {
            currentCoroutineContext().ensureActive()
        }.getOrNull()
        return when (answer) {
            null -> "The Kristine server $address can't be reached"
            HttpStatusCode.Unauthorized -> "The Kristine server $address doesn't know this browser anymore. " +
                    "Connect to it again"

            else -> "The Kristine server $address is too old for this. Update it"
        }
    }
}
