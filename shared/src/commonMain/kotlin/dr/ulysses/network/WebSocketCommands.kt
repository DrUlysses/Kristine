package dr.ulysses.network

import dr.ulysses.entities.Song
import dr.ulysses.player.RepeatMode
import kotlinx.serialization.Serializable

/** Client → server messages. The serializer tags each message with its class, so no type field is needed. */
@Serializable
sealed interface WebSocketCommand

/**
 * @param index Where [song] is in the server's queue, when it isn't the first copy of the song there
 */
@Serializable
data class PlaySongCommand(
    val song: Song,
    val index: Int? = null,
) : WebSocketCommand

/** Replaces the server's queue and plays the song at [currentSongIndex]. */
@Serializable
data class SetPlaylistCommand(
    val songs: List<Song>,
    val currentSongIndex: Int,
) : WebSocketCommand

/**
 * Moves the song at [from] in the server's queue to [to]; ignored when that song isn't the one at [path] anymore.
 */
@Serializable
data class MoveInQueueCommand(
    val from: Int,
    val to: Int,
    val path: String,
) : WebSocketCommand

/**
 * Takes the song at [path] out of the server's queue: the copy closest to [index], as the queue may have changed since.
 */
@Serializable
data class RemoveFromQueueCommand(
    val index: Int,
    val path: String,
) : WebSocketCommand

@Serializable
data object PauseCommand : WebSocketCommand

/** Sets the volume, 0 to 1. */
@Serializable
data class SetVolumeCommand(val volume: Float) : WebSocketCommand

/** Moves the current song to [position] seconds. */
@Serializable
data class SeekCommand(val position: Int) : WebSocketCommand

/** Shuffles the songs after the current one, or brings back their order. */
@Serializable
data class ShuffleCommand(val shuffle: Boolean) : WebSocketCommand

/** Switches radio on or off; see [dr.ulysses.player.Player.setRadio]. */
@Serializable
data class RadioCommand(val on: Boolean) : WebSocketCommand

@Serializable
data class RepeatCommand(val mode: RepeatMode) : WebSocketCommand

@Serializable
data object ResumeCommand : WebSocketCommand

@Serializable
data object NextCommand : WebSocketCommand

@Serializable
data object PreviousCommand : WebSocketCommand

/**
 * The client plays the server's songs itself: the server goes silent while any client does, and keeps its queue.
 */
@Serializable
data class PlayHereCommand(val enabled: Boolean) : WebSocketCommand

/**
 * Asks for the exact position, answered with a [PositionUpdate] to this client only. [sentAtMs] is the client's own
 * clock, sent back unchanged so the client can time the round trip.
 */
@Serializable
data class PositionCommand(val sentAtMs: Long) : WebSocketCommand

/**
 * Approves the device of request [requestId] when it shows [number], refuses it when null.
 */
@Serializable
data class AnswerApprovalCommand(
    val requestId: String,
    val number: Int?,
) : WebSocketCommand
