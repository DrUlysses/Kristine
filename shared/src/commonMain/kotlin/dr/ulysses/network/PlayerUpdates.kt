package dr.ulysses.network

import dr.ulysses.entities.Song
import dr.ulysses.player.RepeatMode
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/** Server → client messages. */
@Serializable
sealed interface PlayerUpdate

/**
 * The server's queue around its current song, in the order current, next, previous, and whether it plays. [queue] is
 * the whole queue; a Kristine server leaves it out while this client has it already, and an older one always does.
 * [position] is the current song's position in seconds when the update was sent, [volume] the server's volume from 0
 * to 1 (null where it has none to set). [shuffle], [repeatMode] and [radio] are null where the server doesn't tell.
 */
@Serializable
data class QueueWindowUpdate(
    val current: Song?,
    val next: Song?,
    val previous: Song?,
    val isPlaying: Boolean,
    val queue: List<Song>? = null,
    val position: Int? = null,
    val volume: Float? = null,
    val shuffle: Boolean? = null,
    val repeatMode: RepeatMode? = null,
    val radio: Boolean? = null,
    /**
     * Where [current] is in [queue]. Only from MPD; never sent, as older apps refuse messages with unknown fields.
     */
    @Transient
    val currentIndex: Int? = null,
) : PlayerUpdate {
    @Transient
    val songs = listOfNotNull(current, next, previous)
}

/**
 * The devices that wait for approval, for an approved one to answer with [AnswerApprovalCommand].
 */
@Serializable
data class ApprovalRequestsUpdate(val requests: List<ApprovalRequest>) : PlayerUpdate

/**
 * The answer to a [PositionCommand]: the current song's position in milliseconds when it was read.
 */
@Serializable
data class PositionUpdate(
    val sentAtMs: Long,
    val positionMs: Long,
) : PlayerUpdate

/**
 * Sent once to each client: this server takes a [RemoveFromQueueCommand]. Older apps ignore it, older servers don't
 * send it.
 */
@Serializable
data object CanRemoveFromQueueUpdate : PlayerUpdate
