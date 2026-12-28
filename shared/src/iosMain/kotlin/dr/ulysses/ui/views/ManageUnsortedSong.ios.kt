package dr.ulysses.ui.views

import dr.ulysses.entities.Song

// shortcut: iOS has no tag writer and AVFoundation writes only M4A, so only the library keeps edits; use the Rust
// library of :fingerprint once it's built for iOS
actual suspend fun onSongSave(song: Song): Result<Song> = Result.failure(
    NoTagsException(UnsupportedOperationException("Kristine can't write tags on iOS yet"))
)
