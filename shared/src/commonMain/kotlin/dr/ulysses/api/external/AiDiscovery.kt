package dr.ulysses.api.external

import dr.ulysses.network.localIpv4Addresses
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds

/**
 * A model server found on this device or the LAN.
 *
 * @param isLocal Found at localhost: another device can't reach it there
 */
data class AiServer(
    val baseUrl: String,
    val models: List<String>,
    val isLocal: Boolean,
)

/**
 * The model servers on this device and on its /24 networks, at the ports llama.cpp (8080), LM Studio (1234) and
 * Ollama (11434) use. A host counts only when it lists models, so other services on those ports are skipped.
 */
suspend fun findAiServers(): List<AiServer> = coroutineScope {
    val own = localIpv4Addresses()
    val hosts = listOf(LOCALHOST) + own.flatMap { address ->
        val prefix = address.substringBeforeLast('.')
        (1..254).map {
            "$prefix.$it"
        }
    }.distinct().filter {
        // This device answers at localhost already
        it !in own
    }
    val probes = Semaphore(MAX_PROBES)
    hosts.flatMap { host ->
        AI_PORTS.map { port ->
            async {
                probes.withPermit {
                    val baseUrl = "http://$host:$port"
                    withTimeoutOrNull(PROBE_TIMEOUT) {
                        LanguageModel.probe(baseUrl)
                    }?.takeIf {
                        it.isNotEmpty()
                    }?.let {
                        AiServer(
                            baseUrl = baseUrl,
                            models = it,
                            isLocal = host == LOCALHOST
                        )
                    }
                }
            }
        }
    }.awaitAll().filterNotNull()
}

private const val LOCALHOST = "localhost"
private val AI_PORTS = listOf(8080, 1234, 11434)
private const val MAX_PROBES = 64
private val PROBE_TIMEOUT = 500.milliseconds
