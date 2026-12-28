package dr.ulysses.api.external

import io.ktor.network.selector.*
import io.ktor.network.sockets.*
import io.ktor.utils.io.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO

// One for all connections: each holds a system handle that is never released, and reconnecting opens many
private val selector = SelectorManager(Dispatchers.IO)

internal actual suspend fun connectToMpd(
    address: String,
    port: Int,
): MpdConnection {
    val socket = aSocket(selector).tcp().connect(
        hostname = address,
        port = port
    )
    val output = socket.openWriteChannel(
        autoFlush = true
    )
    return MpdConnection(
        input = socket.openReadChannel(),
        send = {
            output.writeFully(it)
        },
        close = socket::close
    )
}
