package dr.ulysses.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

/**
 * A Google Cast device on the local network: a TV, a speaker or a group of them.
 */
@Serializable
data class CastDevice(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
)

/**
 * @param device Where this device's songs play instead of here, or will once connected
 * @param error Why casting last failed or ended by itself
 */
data class CastState(
    val device: CastDevice? = null,
    val isConnecting: Boolean = false,
    val error: String? = null,
)

/**
 * Plays this device's queue on a Google Cast device.
 */
interface Caster {
    /**
     * The devices found so far; searches for as long as it's collected.
     */
    val devices: Flow<List<CastDevice>>

    /**
     * Moves playback to [device], or back here, paused, with null.
     */
    fun castTo(device: CastDevice?)
}

object Casting {
    /**
     * Null where casting isn't possible; Android's playback service sets it while it runs.
     */
    var caster by mutableStateOf<Caster?>(null)

    var state by mutableStateOf(CastState())
}
