package dr.ulysses.ui.elements

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dr.ulysses.entities.Song
import dr.ulysses.player.Player

/**
 * Plays [songs] from the first, or pauses and resumes them while one of them is the player's song.
 */
@Composable
fun PlayButton(
    text: String,
    songs: List<Song>,
) {
    val isPlaying = isPlayingFrom(songs)
    FilledTonalButton(
        onClick = {
            playOrPause(songs)
        },
        contentPadding = ButtonDefaults.ButtonWithIconContentPadding
    ) {
        Icon(
            imageVector = playIcon(isPlaying),
            contentDescription = null,
            modifier = Modifier.size(ButtonDefaults.IconSize)
        )
        Spacer(
            modifier = Modifier.size(ButtonDefaults.IconSpacing)
        )
        Text(
            if (isPlaying) {
                "Pause"
            } else {
                text
            }
        )
    }
}

/**
 * [PlayButton] as an icon, for a row.
 */
@Composable
fun PlayIconButton(
    name: String,
    songs: List<Song>,
) {
    val isPlaying = isPlayingFrom(songs)
    IconButton(
        onClick = {
            playOrPause(songs)
        }
    ) {
        Icon(
            imageVector = playIcon(isPlaying),
            contentDescription = if (isPlaying) {
                "Pause"
            } else {
                "Play $name"
            }
        )
    }
}

/**
 * Pauses and resumes [song] while it's the player's song, otherwise starts it with [onPlay].
 */
@Composable
fun SongPlayButton(
    song: Song,
    onPlay: () -> Unit,
) {
    val isCurrent = song.path == Player.state.currentSong?.path
    val isPlaying = isCurrent && Player.state.isPlaying
    IconButton(
        onClick = {
            if (isCurrent) {
                Player.onPlayOrPauseCommand()
            } else {
                onPlay()
            }
        }
    ) {
        Icon(
            imageVector = playIcon(isPlaying),
            contentDescription = if (isPlaying) {
                "Pause"
            } else {
                "Play ${song.title}"
            }
        )
    }
}

// By path: Song.equals compares tags, which copies share. Read in composition, so the button follows the player
private fun isPlayingFrom(songs: List<Song>) =
    Player.state.isPlaying && isQueued(songs)

/**
 * Whether the queue is [songs], in any order: an album's songs playing don't make the artist's "Play all" a pause.
 */
// shortcut: as a remote control the queue may be only the server's window, so a long list reads as not queued
private fun isQueued(songs: List<Song>) = Player.state.currentPlaylist.songs.mapTo(HashSet()) {
    it.path
} == songs.mapTo(HashSet()) {
    it.path
}

private fun playOrPause(songs: List<Song>) {
    if (isQueued(songs)) {
        Player.onPlayOrPauseCommand()
    } else {
        Player.startQueue(
            songs = songs,
            first = songs.first()
        )
    }
}

private fun playIcon(isPlaying: Boolean) = if (isPlaying) {
    Icons.Filled.Pause
} else {
    Icons.Filled.PlayArrow
}
