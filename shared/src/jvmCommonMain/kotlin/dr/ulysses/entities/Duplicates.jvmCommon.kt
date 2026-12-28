package dr.ulysses.entities

import java.io.File
import java.nio.file.Files

// Java's Files, as kotlinx-io can't tell. A file that is gone is no other's
internal actual fun isSameFile(
    a: String,
    b: String,
): Boolean = runCatching {
    Files.isSameFile(
        File(localFilePath(a)).toPath(),
        File(localFilePath(b)).toPath()
    )
}.getOrDefault(false)
