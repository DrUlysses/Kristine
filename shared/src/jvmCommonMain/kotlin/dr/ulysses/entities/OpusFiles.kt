package dr.ulysses.entities

import dr.ulysses.api.external.orNull
import dr.ulysses.fingerprint.OpusTags
import dr.ulysses.fingerprint.opusTags
import java.io.File

/**
 * The tags of [file] when it is Opus, which jaudiotagger can't read or write; null for all other files.
 */
internal fun opusTagsOf(file: File): OpusTags? = if (file.extension.lowercase() in listOf("opus", "ogg")) {
    orNull {
        opusTags(file.path)
    }
} else {
    null
}
