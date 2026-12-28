package dr.ulysses.api.external

import dr.ulysses.entities.Rhythm

// shortcut: no fingerprints, so songs aren't found by their sound here; build :fingerprint for iOS to add them

actual suspend fun audioFingerprint(path: String): AudioFingerprint? = null

actual suspend fun rawFingerprint(path: String): IntArray? = null

actual suspend fun rhythm(path: String): Rhythm? = null

actual suspend fun betterRhythm(path: String): Rhythm? = null
