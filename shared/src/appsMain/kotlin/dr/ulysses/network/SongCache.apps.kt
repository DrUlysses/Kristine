package dr.ulysses.network

import dr.ulysses.entities.SongContent
import dr.ulysses.entities.writeNewFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory

internal actual val canPlayServerSongsHere = true

internal actual class SongCache {
    private val directory = Path(
        SystemTemporaryDirectory,
        "kristine-songs"
    )
    private val mutex = Mutex()

    actual suspend fun pathFor(
        serverPath: String,
        download: suspend (into: suspend (SongContent) -> Unit) -> Unit,
    ): String? = mutex.withLock {
        val file = fileFor(serverPath)
        if (!SystemFileSystem.exists(file)) {
            download {
                writeNewFile(
                    file = file.toString(),
                    content = it
                )
            }
        }
        file.toString().takeIf {
            SystemFileSystem.exists(file)
        }
    }

    actual suspend fun retain(serverPaths: Set<String>) = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (!SystemFileSystem.exists(directory)) {
                return@withContext
            }
            val keep = serverPaths.mapTo(HashSet()) {
                fileFor(it).name
            }
            SystemFileSystem.list(directory).filter {
                it.name !in keep
            }.forEach {
                SystemFileSystem.delete(it)
            }
        }
    }

    // The extension stays, so the player recognizes the format
    private fun fileFor(serverPath: String) = Path(
        directory,
        "${serverPath.hashCode().toUInt()}.${serverPath.substringAfterLast('.')}"
    )
}
