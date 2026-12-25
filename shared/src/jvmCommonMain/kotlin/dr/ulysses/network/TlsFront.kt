package dr.ulysses.network

import dr.ulysses.Logger
import kotlinx.coroutines.*
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/**
 * Accepts TLS connections on [port] on every interface and relays the decrypted bytes to the plain server
 * listening on loopback at [backendPort].
 *
 * Ktor's CIO server can't serve TLS, and Netty, which can, needs Android 8; the platform's TLS server socket
 * works on every Android version.
 */
// shortcut: javax.net.ssl and java.net sockets, because no Kotlin library serves TLS on Android below 8
internal class TlsFront(
    keyStore: KeyStore,
    password: CharArray,
    port: Int,
    private val backendPort: Int,
) {
    private val serverSocket: ServerSocket = SSLContext.getInstance("TLS").apply {
        val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(
                keyStore,
                password
            )
        }.keyManagers
        init(
            keyManagers,
            null,
            null
        )
    }.serverSocketFactory.createServerSocket(port)

    /** The port actually listened on; differs from the requested one when that was 0. */
    val port: Int = serverSocket.localPort

    // Each connection holds two threads while it's open, and a browser opens several: on Dispatchers.IO itself, a few
    // clients took all 64 threads and the whole app stood still
    private val relays = Dispatchers.IO.limitedParallelism(MAX_RELAY_THREADS)

    // The plain server sees every client on loopback; its connections' ports tell which client is behind them
    private val clients = ConcurrentHashMap<Int, String>()

    /** The address of the client whose relayed connection leaves from [backendClientPort]. */
    fun clientAddress(backendClientPort: Int): String? = clients[backendClientPort]

    fun start(scope: CoroutineScope): Job = scope.launch(Dispatchers.IO) {
        try {
            while (isActive) {
                val client = serverSocket.accept()
                // Only the router's network may reach the server, never the Internet, not even to ask for approval
                if (!client.inetAddress.isLocalNetwork()) {
                    Logger.w {
                        "Refused a client outside the local network: ${client.inetAddress.hostAddress}"
                    }
                    client.close()
                    continue
                }
                launch(relays) {
                    relay(client)
                }
            }
        } catch (e: Exception) {
            // Closing the socket in stop() ends accept() with an exception
            if (!serverSocket.isClosed) {
                Logger.e(e) {
                    "TLS front stopped"
                }
            }
        }
    }

    fun stop() = serverSocket.close()

    private suspend fun relay(client: Socket) = coroutineScope {
        try {
            client.use {
                val backend = try {
                    // Not getLoopbackAddress(): on Android it is ::1, where the plain server does not listen
                    Socket(
                        "127.0.0.1",
                        backendPort
                    )
                } catch (e: IOException) {
                    Logger.e(e) {
                        "The server behind the TLS front does not answer on port $backendPort"
                    }
                    return@use
                }
                val backendClientPort = backend.localPort
                clients[backendClientPort] = client.inetAddress.hostAddress.orEmpty()
                backend.use {
                    // Blocking copies; whichever side closes first closes both, which ends the other copy
                    val toBackend = launch {
                        val _ = runCatching {
                            client.getInputStream().copyTo(backend.getOutputStream())
                        }
                        backend.close()
                    }
                    val _ = runCatching {
                        backend.getInputStream().copyTo(client.getOutputStream())
                    }
                    clients.remove(backendClientPort)
                    client.close()
                    toBackend.join()
                }
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            // A failed handshake (e.g. a browser that doesn't accept the certificate yet) only drops this client
            Logger.d(e) {
                "TLS connection dropped"
            }
        }
    }

    private companion object {
        const val MAX_RELAY_THREADS = 512
    }
}

/**
 * Whether the address is on the local network: loopback, link-local, private IPv4 (10/8, 172.16/12, 192.168/16)
 * or unique-local IPv6 (fc00::/7). Java already turns IPv4-mapped IPv6 addresses into IPv4 ones.
 */
internal fun InetAddress.isLocalNetwork(): Boolean = isLoopbackAddress ||
        isLinkLocalAddress ||
        isSiteLocalAddress ||
        (this is Inet6Address && (address[0].toInt() and 0xFE) == 0xFC)
