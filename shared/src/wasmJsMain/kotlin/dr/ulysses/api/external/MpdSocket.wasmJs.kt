package dr.ulysses.api.external

import dr.ulysses.network.HelperServer
import dr.ulysses.network.MPD_ROUTE
import io.ktor.utils.io.*
import io.ktor.websocket.*
import kotlinx.coroutines.*

// A browser can't open plain TCP connections, which MPD needs: a Kristine server passes the bytes on
internal actual suspend fun connectToMpd(
    address: String,
    port: Int,
): MpdConnection {
    val scope = CoroutineScope(Dispatchers.Default)
    val connection = CompletableDeferred<MpdConnection>()
    scope.launch {
        val input = ByteChannel(
            autoFlush = true
        )
        val result = runCatching {
            HelperServer.connect(
                route = MPD_ROUTE,
                parameters = mapOf(
                    "address" to address,
                    "port" to port.toString()
                )
            ) {
                connection.complete(
                    MpdConnection(
                        input = input,
                        send = {
                            send(it)
                        },
                        close = {
                            scope.cancel()
                        }
                    )
                )
                for (frame in incoming) {
                    input.writeFully(frame.data)
                }
                // The server says why when it couldn't reach MPD
                closeReason.await()?.message?.ifBlank {
                    null
                }?.let {
                    throw MpdException(it)
                }
            }
        }
        // Either nobody waits for the connection anymore, or for its next line
        val failure = result.exceptionOrNull() ?: MpdException("The server closed the connection")
        connection.completeExceptionally(failure)
        input.close(failure)
    }
    return try {
        connection.await()
    } catch (e: Exception) {
        scope.cancel()
        throw e
    }
}
