package dr.ulysses.entities

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Environment
import android.provider.MediaStore
import dr.ulysses.Logger
import io.ktor.utils.io.jvm.javaio.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import org.koin.java.KoinJavaComponent.inject

@Suppress("DEPRECATION") // the public Music folder by path: the app reads and writes songs by path everywhere
actual suspend fun musicFolder(): String? =
    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC).absolutePath

actual suspend fun moveSongFile(
    from: String,
    to: String,
): Boolean = withContext(Dispatchers.IO) {
    val source = localFilePath(from)
    val target = localFilePath(to)
    // Another app's file only through MediaStore, which moves it when its folder and name change; a file in an app's
    // own folder, like a sync app's, it refuses to move, so a copy is filed instead
    othersMediaItem(from)?.let { item ->
        return@withContext (
                moveInMediaStore(
                    item = item,
                    target = target
                ).also {
                    if (it) {
                        removeEmptyFoldersOf(source)
                    }
                } || copyInstead(
                    item = item,
                    target = target
                )
                )
    }
    val moved = runCatching {
        Path(target).parent?.let(SystemFileSystem::createDirectories)
        SystemFileSystem.atomicMove(
            source = Path(source),
            destination = Path(target)
        )
    }.isSuccess
    if (moved) {
        // MediaStore learns that the old file is gone and the new one is there; otherwise a scan brings back the old
        val context: Context by inject(Context::class.java)
        MediaScannerConnection.scanFile(
            context,
            arrayOf(
                source,
                target
            ),
            null,
            null
        )
        removeEmptyFoldersOf(source)
    }
    moved
}

// Tidying up must not turn a done move into a failed one: the entry has to follow the file
private suspend fun removeEmptyFoldersOf(source: String) {
    val root = musicFolder() ?: return
    val _ = runCatching {
        removeEmptyFolders(
            from = Path(source).parent,
            root = Path(root)
        )
    }.onFailure {
        currentCoroutineContext().ensureActive()
        Logger.w(it) {
            "Couldn't remove the emptied folders of $source"
        }
    }
}

actual suspend fun writeSongFile(
    file: String,
    content: SongContent,
): String? {
    val written = writeNewFile(
        file = file,
        content = content
    )
    if (!written) {
        return null
    }
    // Otherwise MediaStore doesn't know the file, and a scan drops it
    val context: Context by inject(Context::class.java)
    MediaScannerConnection.scanFile(
        context,
        arrayOf(file),
        null,
        null
    )
    return file
}

/**
 * Copies [item] to [target], a file that doesn't exist yet, and keeps scans from adding the original again; false
 * when it can't, leaving no partial file.
 */
private suspend fun copyInstead(
    item: MediaItem,
    target: String,
): Boolean = withContext(Dispatchers.IO) {
    val input = runCatching {
        context().contentResolver.openInputStream(item.uri)
    }.onFailure {
        currentCoroutineContext().ensureActive()
        Logger.w(it) {
            "Couldn't read ${item.uri}"
        }
    }.getOrNull() ?: return@withContext false
    // Never over another file, and no cut-off copy when it fails
    val copied = input.use {
        writeSongFile(
            file = target,
            content = SongContent(
                channel = it.toByteReadChannel(),
                length = null
            )
        ) != null
    }
    if (copied) {
        SongRepository.ignorePath(item.path)
    }
    copied
}

/**
 * Moves [item] to [target] in the shared storage, e.g. Music/Artist/Album/Title.mp3; false when it can't.
 */
private fun moveInMediaStore(
    item: MediaItem,
    target: String,
): Boolean = runCatching {
    @Suppress("DEPRECATION") // the storage root by path, like the songs' paths
    val root = Environment.getExternalStorageDirectory().absolutePath
    val file = Path(target)
    require(target.startsWith("$root/")) {
        "$target is outside the shared storage"
    }
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.RELATIVE_PATH, file.parent.toString().removePrefix(root).trim('/') + "/")
        put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
    }
    val updated = context().contentResolver.update(item.uri, values, null, null) > 0
    // MediaStore can move the file and still lose its entry, and then denies the app the file; a scan of both paths
    // brings the entry back
    MediaScannerConnection.scanFile(
        context(),
        arrayOf(
            item.path,
            target
        ),
        null,
        null
    )
    // MediaStore renames a taken name instead of failing, so the file must be where it was asked to go
    updated && SystemFileSystem.exists(file)
}.onFailure {
    Logger.w(it) {
        "Couldn't move ${item.uri} to $target"
    }
}.getOrDefault(false)
