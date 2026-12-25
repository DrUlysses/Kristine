package dr.ulysses.api.external

import dr.ulysses.entities.Rhythm

// The browser has no decoder for these: Chromaprint and the rhythm are in the Rust library
actual suspend fun audioFingerprint(path: String): AudioFingerprint? = null

actual suspend fun rawFingerprint(path: String): IntArray? = null

actual suspend fun rhythm(path: String): Rhythm? = null

actual suspend fun betterRhythm(path: String): Rhythm? = null
