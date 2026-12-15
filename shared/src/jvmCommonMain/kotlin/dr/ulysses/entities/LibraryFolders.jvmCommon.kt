package dr.ulysses.entities

import io.github.vinceglb.filekit.PlatformFile

actual fun pickerFolder(path: String): PlatformFile? = PlatformFile(path)
