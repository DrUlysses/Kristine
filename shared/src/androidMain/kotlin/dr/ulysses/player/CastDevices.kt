package dr.ulysses.player

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import dr.ulysses.Logger
import dr.ulysses.entities.Setting
import dr.ulysses.entities.SettingKey
import dr.ulysses.entities.SettingsRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.Json
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.seconds

private const val CAST_SERVICE = "_googlecast._tcp"
private const val PROBE_TIMEOUT_MS = 2000
private const val RESOLVE_TRIES = 3
private val RESOLVE_TIMEOUT = 5.seconds

/**
 * The Cast devices that announce themselves on the network, for as long as it's collected: an announcement often comes
 * late or gets lost between two access points. The last used one is there at once if it answers.
 */
internal fun castDevices(context: Context): Flow<List<CastDevice>> = callbackFlow {
    val nsd = context.getSystemService(NsdManager::class.java)
    val announced = Channel<NsdServiceInfo>(Channel.UNLIMITED)
    val devices = LinkedHashMap<String, CastDevice>()
    val ids = HashMap<String, String>()
    fun show() {
        trySend(devices.values.sortedBy {
            it.name.lowercase()
        })
    }
    launch {
        val last = lastCastDevice() ?: return@launch
        if (answers(last) && last.id !in devices) {
            devices[last.id] = last
            show()
        }
    }
    launch {
        // One after the other: before Android 14 a second lookup at the same time fails
        for (service in announced) {
            val device = resolve(
                nsd = nsd,
                service = service
            ) ?: continue
            ids[service.serviceName] = device.id
            devices[device.id] = device
            show()
        }
    }
    val listener = object : NsdManager.DiscoveryListener {
        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            announced.trySend(serviceInfo)
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo) {
            launch {
                if (devices.remove(ids[serviceInfo.serviceName]) != null) {
                    show()
                }
            }
        }

        override fun onStartDiscoveryFailed(
            serviceType: String,
            errorCode: Int,
        ) {
            Logger.w {
                "Searching for Cast devices failed: $errorCode"
            }
        }

        override fun onDiscoveryStarted(serviceType: String) {}

        override fun onDiscoveryStopped(serviceType: String) {}

        override fun onStopDiscoveryFailed(
            serviceType: String,
            errorCode: Int,
        ) {
        }
    }
    nsd.discoverServices(
        CAST_SERVICE,
        NsdManager.PROTOCOL_DNS_SD,
        listener
    )
    awaitClose {
        val _ = runCatching {
            nsd.stopServiceDiscovery(listener)
        }
    }
}.flowOn(Dispatchers.Main)

private suspend fun resolve(
    nsd: NsdManager,
    service: NsdServiceInfo,
): CastDevice? {
    repeat(RESOLVE_TRIES) {
        val found = withTimeoutOrNull(RESOLVE_TIMEOUT) {
            suspendCancellableCoroutine { result ->
                // shortcut: deprecated, but the only call all supported versions have; replace once minSdk is 34
                @Suppress("DEPRECATION")
                nsd.resolveService(
                    service,
                    object : NsdManager.ResolveListener {
                        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                            if (result.isActive) {
                                result.resume(serviceInfo)
                            }
                        }

                        override fun onResolveFailed(
                            serviceInfo: NsdServiceInfo,
                            errorCode: Int,
                        ) {
                            if (result.isActive) {
                                result.resume(null)
                            }
                        }
                    }
                )
            }
        }
        found?.toCastDevice()?.let {
            return it
        }
        delay(1.seconds)
    }
    return null
}

private fun NsdServiceInfo.toCastDevice(): CastDevice? {
    val addresses = if (Build.VERSION.SDK_INT >= 34) {
        hostAddresses
    } else {
        @Suppress("DEPRECATION")
        listOfNotNull(host)
    }
    val address = addresses.firstOrNull {
        it is Inet4Address
    } ?: addresses.firstOrNull() ?: return null

    fun attribute(key: String) = attributes[key]?.decodeToString()?.ifBlank {
        null
    }
    return CastDevice(
        id = attribute("id") ?: serviceName,
        name = attribute("fn") ?: serviceName,
        host = address.hostAddress ?: return null,
        port = port
    )
}

private suspend fun answers(device: CastDevice) = withContext(Dispatchers.IO) {
    runCatching {
        Socket().use {
            it.connect(
                InetSocketAddress(device.host, device.port),
                PROBE_TIMEOUT_MS
            )
        }
    }.isSuccess
}

private suspend fun lastCastDevice(): CastDevice? = SettingsRepository.get(SettingKey.LastCastDevice)?.value?.let {
    runCatching {
        Json.decodeFromString<CastDevice>(it)
    }.getOrNull()
}

internal suspend fun rememberCastDevice(device: CastDevice) = SettingsRepository.upsert(
    Setting(
        key = SettingKey.LastCastDevice,
        value = Json.encodeToString(device)
    )
)
