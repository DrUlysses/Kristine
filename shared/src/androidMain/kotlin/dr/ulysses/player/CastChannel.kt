package dr.ulysses.player

import android.annotation.SuppressLint
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlin.time.Duration.Companion.seconds

internal const val CAST_RECEIVER = "receiver-0"
internal const val CAST_CONNECTION_NAMESPACE = "urn:x-cast:com.google.cast.tp.connection"
internal const val CAST_RECEIVER_NAMESPACE = "urn:x-cast:com.google.cast.receiver"
internal const val CAST_MEDIA_NAMESPACE = "urn:x-cast:com.google.cast.media"

private const val HEARTBEAT_NAMESPACE = "urn:x-cast:com.google.cast.tp.heartbeat"
private const val SENDER = "sender-0"
private const val CONNECT_TIMEOUT_MS = 5000

// The device answers each heartbeat, so silence this long means it's gone
private val HEARTBEAT_INTERVAL = 5.seconds
private const val READ_TIMEOUT_MS = 12_000

// The protocol allows 64 KB
private const val MAX_MESSAGE_BYTES = 1024 * 1024

private const val VARINT = 0
private const val FIXED64 = 1
private const val BYTES = 2
private const val FIXED32 = 5

internal data class CastMessage(
    val source: String,
    val namespace: String,
    val payload: JsonObject,
)

/**
 * A connection to a Google Cast device, which speaks length-prefixed protobuf messages with JSON in them over TLS.
 * Spoken directly, as Google's own library needs Play services.
 */
internal class CastChannel private constructor(private val socket: Socket) {
    /**
     * This phone's address as the device sees it.
     */
    val localAddress: InetAddress = socket.localAddress

    /**
     * The device's own address.
     */
    val deviceAddress: InetAddress = socket.inetAddress

    private val outgoing = Channel<ByteArray>(Channel.UNLIMITED)

    fun send(
        namespace: String,
        payload: JsonObject,
        to: String = CAST_RECEIVER,
    ) {
        outgoing.trySend(
            encode(
                namespace = namespace,
                payload = payload.toString(),
                to = to
            )
        )
    }

    /**
     * Ends the connection once everything sent is out.
     */
    fun close() {
        outgoing.close()
    }

    /**
     * Gives each message to [onMessage], on the caller's thread, until the connection ends.
     */
    suspend fun run(onMessage: (CastMessage) -> Unit) = coroutineScope {
        val incoming = Channel<CastMessage>(Channel.UNLIMITED)
        val connection = launch(Dispatchers.IO) {
            launch {
                try {
                    val output = socket.getOutputStream()
                    for (message in outgoing) {
                        output.write(message)
                        output.flush()
                    }
                } catch (_: IOException) {
                    // The reader sees the end too
                } finally {
                    socket.close()
                }
            }
            launch {
                while (true) {
                    send(
                        namespace = HEARTBEAT_NAMESPACE,
                        payload = type("PING")
                    )
                    delay(HEARTBEAT_INTERVAL)
                }
            }
            try {
                val input = DataInputStream(socket.getInputStream())
                while (true) {
                    val message = read(input) ?: continue
                    if (message.namespace != HEARTBEAT_NAMESPACE) {
                        incoming.send(message)
                    } else if (message.payload.string("type") == "PING") {
                        send(
                            namespace = HEARTBEAT_NAMESPACE,
                            payload = type("PONG"),
                            to = message.source
                        )
                    }
                }
            } catch (_: IOException) {
                // Lost, silent for too long, or closed here
            } finally {
                incoming.close()
                socket.close()
                coroutineContext.cancelChildren()
            }
        }
        try {
            for (message in incoming) {
                onMessage(message)
            }
        } finally {
            // A blocking read only ends with its socket
            withContext(NonCancellable + Dispatchers.IO) {
                socket.close()
            }
            connection.cancel()
        }
    }

    // Null for a message without JSON
    private fun read(input: DataInputStream): CastMessage? {
        val size = input.readInt()
        if (size !in 0..MAX_MESSAGE_BYTES) {
            throw IOException("A message of $size bytes")
        }
        val fields = ProtobufFields(
            ByteArray(size).also(input::readFully)
        )
        val payload = fields[6]?.let {
            runCatching {
                Json.parseToJsonElement(it).jsonObject
            }.getOrNull()
        } ?: return null
        return CastMessage(
            source = fields[2].orEmpty(),
            namespace = fields[4].orEmpty(),
            payload = payload
        )
    }

    companion object {
        suspend fun open(device: CastDevice): CastChannel = withContext(Dispatchers.IO) {
            val socket = trustingAll().socketFactory.createSocket()
            try {
                socket.connect(
                    InetSocketAddress(device.host, device.port),
                    CONNECT_TIMEOUT_MS
                )
                socket.soTimeout = READ_TIMEOUT_MS
                socket.tcpNoDelay = true
                ensureActive()
            } catch (e: Exception) {
                socket.close()
                throw e
            }
            CastChannel(socket)
        }

        // Cast devices make their own certificates, which no authority signs
        private fun trustingAll() = SSLContext.getInstance("TLS").apply {
            init(
                null,
                arrayOf(
                    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
                    object : X509TrustManager {
                        override fun checkClientTrusted(
                            chain: Array<X509Certificate>,
                            authType: String,
                        ) {
                        }

                        override fun checkServerTrusted(
                            chain: Array<X509Certificate>,
                            authType: String,
                        ) {
                        }

                        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                    }
                ),
                null
            )
        }
    }
}

internal fun type(name: String) = buildJsonObject {
    put("type", name)
}

// CastMessage of Chromium's cast_channel.proto: 1 version, 2 source, 3 destination, 4 namespace, 5 payload type (0 is
// text), 6 text
private fun encode(
    namespace: String,
    payload: String,
    to: String,
): ByteArray {
    val message = ByteArrayOutputStream().apply {
        writeNumber(
            field = 1,
            value = 0
        )
        writeText(
            field = 2,
            value = SENDER
        )
        writeText(
            field = 3,
            value = to
        )
        writeText(
            field = 4,
            value = namespace
        )
        writeNumber(
            field = 5,
            value = 0
        )
        writeText(
            field = 6,
            value = payload
        )
    }.toByteArray()
    val size = message.size
    return byteArrayOf(
        (size ushr 24).toByte(),
        (size ushr 16).toByte(),
        (size ushr 8).toByte(),
        size.toByte()
    ) + message
}

private fun ByteArrayOutputStream.writeNumber(
    field: Int,
    value: Int,
) {
    writeVarint(field shl 3 or VARINT)
    writeVarint(value)
}

private fun ByteArrayOutputStream.writeText(
    field: Int,
    value: String,
) {
    val bytes = value.encodeToByteArray()
    writeVarint(field shl 3 or BYTES)
    writeVarint(bytes.size)
    write(bytes)
}

private fun ByteArrayOutputStream.writeVarint(value: Int) {
    var rest = value
    while (rest > 0x7F) {
        write(rest and 0x7F or 0x80)
        rest = rest ushr 7
    }
    write(rest)
}

/**
 * The text fields of a protobuf message by their number; other fields are skipped.
 */
private class ProtobufFields(private val bytes: ByteArray) {
    private var position = 0
    private val texts = HashMap<Int, String>()

    init {
        while (position < bytes.size) {
            val tag = varint()
            when (tag and 7) {
                VARINT -> varint()
                FIXED64 -> skip(8)
                FIXED32 -> skip(4)
                BYTES -> {
                    val size = varint()
                    val start = position
                    skip(size)
                    texts[tag ushr 3] = bytes.decodeToString(
                        startIndex = start,
                        endIndex = position
                    )
                }

                else -> throw IOException("Not a Cast message")
            }
        }
    }

    operator fun get(field: Int): String? = texts[field]

    private fun skip(count: Int) {
        if (count < 0 || count > bytes.size - position) {
            throw IOException("A cut-off Cast message")
        }
        position += count
    }

    private fun varint(): Int {
        var result = 0
        var shift = 0
        while (true) {
            val start = position
            skip(1)
            val byte = bytes[start].toInt()
            if (shift < 32) {
                result = result or (byte and 0x7F shl shift)
            }
            shift += 7
            if (byte >= 0) {
                return result
            }
        }
    }
}
