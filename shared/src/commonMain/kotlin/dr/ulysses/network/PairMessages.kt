package dr.ulysses.network

import kotlinx.serialization.Serializable

/**
 * What a device without a key sends on [PAIR_ROUTE]. The first message is a [PairHello].
 */
@Serializable
sealed interface PairCommand

@Serializable
data class PairHello(val name: String) : PairCommand

/**
 * No approved device is at hand: the server writes a code to its log.
 */
@Serializable
data object AskForCodeCommand : PairCommand

@Serializable
data class EnterCodeCommand(val code: String) : PairCommand

/**
 * The server's answers on [PAIR_ROUTE].
 */
@Serializable
sealed interface PairUpdate

/**
 * The device shows [number], which has to be tapped on an approved one; [hasApprover] is false when none is
 * connected, so only the code from the log helps.
 */
@Serializable
data class PairChallenge(
    val number: Int,
    val hasApprover: Boolean,
) : PairUpdate

@Serializable
data object WrongCodeUpdate : PairUpdate

/**
 * The device keeps [key] and sends it with everything from now on.
 */
@Serializable
data class PairApproved(val key: String) : PairUpdate

@Serializable
data class PairRefused(val reason: String) : PairUpdate

/**
 * A device waiting for approval, as the approved ones see it. The server alone knows which of [numbers] is right.
 */
@Serializable
data class ApprovalRequest(
    val id: String,
    val name: String,
    val address: String,
    val numbers: List<Int>,
)

/**
 * [approvedAt] is in milliseconds since 1970; [isThis] marks the device that asked for the list.
 */
@Serializable
data class ApprovedDevice(
    val id: String,
    val name: String,
    val approvedAt: Long,
    val isThis: Boolean = false,
)
