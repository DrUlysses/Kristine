package dr.ulysses.entities

/**
 * Android's allocator gives freed memory back by itself.
 */
internal actual fun returnFreedMemory() = Unit
