package dr.ulysses.api.external

import io.ktor.utils.io.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

private val GREETING_TIMEOUT = 10.seconds

/**
 * The bytes from and to an MPD server.
 */
internal class MpdConnection(
    val input: ByteReadChannel,
    val send: suspend (ByteArray) -> Unit,
    val close: () -> Unit,
)

/**
 * Connects to the MPD server at [address]:[port]; a browser does it through a Kristine server.
 */
internal expect suspend fun connectToMpd(
    address: String,
    port: Int,
): MpdConnection

/**
 * One connection to an MPD server, speaking its line protocol.
 */
internal class MpdSocket(
    private val connection: MpdConnection,
) {
    private val input = connection.input

    /**
     * Reads the server's greeting and returns it; something else on that port may never say a word.
     */
    suspend fun greet(): String {
        val greeting = withTimeoutOrNull(GREETING_TIMEOUT) {
            input.readLine()
        }
        if (greeting?.startsWith("OK MPD") != true) {
            throw MpdException("Not an MPD server: ${greeting ?: "it says nothing"}")
        }
        return greeting
    }

    /**
     * Sends [line] and returns the answer's key/value pairs; an `ACK` answer throws [MpdException].
     */
    // Off the caller's thread: a library is thousands of lines, each read resuming the reader, which on the UI
    // thread waits for the next frame every time. Not cancellable once sent: an answer left half read would be
    // taken for the next command's, e.g. when scrolling cancels the artwork of songs leaving the screen
    suspend fun command(line: String): List<Pair<String, String>> =
        withContext(NonCancellable + Dispatchers.Default) {
            send(line).first
        }

    /**
     * Waits for the changes of the `idle` command [line]; unlike [command] it can be canceled, which closes this
     * connection anyway.
     */
    suspend fun idle(line: String): List<Pair<String, String>> =
        withContext(Dispatchers.Default) {
            send(line).first
        }

    /**
     * Like [command], for a command that answers with one chunk of binary data (`albumart`, `readpicture`).
     */
    suspend fun binary(line: String): Pair<List<Pair<String, String>>, ByteArray> =
        withContext(NonCancellable + Dispatchers.Default) {
            send(line)
        }

    fun close() = connection.close()

    // The answer's key/value pairs, and the chunk of binary data of albumart and readpicture
    private suspend fun send(line: String): Pair<List<Pair<String, String>>, ByteArray> {
        connection.send("$line\n".encodeToByteArray())
        val pairs = mutableListOf<Pair<String, String>>()
        var bytes = ByteArray(0)
        while (true) {
            val answer = nextLine()
            when {
                answer == "OK" -> return pairs to bytes
                answer.startsWith("ACK") -> throw MpdException(answer)
                answer.startsWith("binary: ") -> {
                    bytes = input.readByteArray(answer.removePrefix("binary: ").toInt())
                    // The data ends with a newline of its own
                    input.readLine()
                }

                else -> pairs += pair(answer)
            }
        }
    }

    private suspend fun nextLine() = input.readLine() ?: throw MpdException("The server closed the connection")

    private fun pair(line: String) = line.substringBefore(": ") to line.substringAfter(
        delimiter = ": ",
        missingDelimiterValue = ""
    )
}

/**
 * Opens a connection to the MPD server at [address]:[port] and reads its greeting.
 */
internal suspend fun openMpdSocket(
    address: String,
    port: Int,
): MpdSocket {
    val mpdSocket = MpdSocket(
        connectToMpd(
            address = address,
            port = port
        )
    )
    try {
        mpdSocket.greet()
    } catch (e: Exception) {
        mpdSocket.close()
        throw e
    }
    return mpdSocket
}

/**
 * The server refused a command, e.g. a wrong password or an unknown song.
 */
internal class MpdException(message: String) : Exception(message) {
    /**
     * A wrong password (3), or something that needs a password or another one (4).
     */
    val isDenied = message.startsWith("ACK [3@") || message.startsWith("ACK [4@")
}
