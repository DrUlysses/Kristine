package dr.ulysses.entities

import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import dr.ulysses.Logger
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koin.mp.KoinPlatform
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.seconds

/**
 * A song or playlist file as MediaStore knows it, at its absolute [path]: [owner] is the app that created it.
 * [canAsk] is false for a file that is neither a song nor a playlist to Android: its dialog may refuse those.
 */
internal class MediaItem(
    val uri: Uri,
    val path: String,
    val owner: String?,
    val canAsk: Boolean,
) {
    val isOwn get() = owner == context().packageName
}

/**
 * Asks the user, in Android's own dialog, to let the app change song files that other apps created: since
 * Android 11 an app may change only its own files without asking.
 */
object FileChanges {
    private var activity: ComponentActivity? = null
    private var launcher: ActivityResultLauncher<IntentSenderRequest>? = null
    private var answer: CompletableDeferred<Boolean>? = null
    private val asking = Mutex()

    // Refused once, a batch isn't asked for again song by song
    private val refused = HashSet<Uri>()

    /**
     * Lets [activity] show the dialog; called while it is created.
     */
    fun attach(activity: ComponentActivity) {
        this.activity = activity
        launcher = activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            answer?.complete(it.resultCode == Activity.RESULT_OK)
        }
        activity.lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) {
                    if (this@FileChanges.activity == activity) {
                        this@FileChanges.activity = null
                        launcher = null
                    }
                }
            }
        )
    }

    /**
     * Asks for the files of [paths] that other apps created and the user hasn't allowed yet, those refused before only
     * when [again]; nothing is asked while the app isn't on screen, e.g. while it serves another device.
     */
    @RequiresApi(Build.VERSION_CODES.R)
    internal suspend fun allow(
        paths: List<String>,
        again: Boolean,
    ): Unit = asking.withLock {
        val context = context()
        val items = indexForgotten(paths).values
        if (again) {
            refused -= items.map {
                it.uri
            }.toSet()
        }
        val missing = items.filter { item ->
            !item.isOwn && item.canAsk && item.uri !in refused && context.checkUriPermission(
                item.uri,
                Process.myPid(),
                Process.myUid(),
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            ) != PackageManager.PERMISSION_GRANTED
        }.map {
            it.uri
        }
        val launcher = launcher
        if (
            missing.isEmpty() ||
            launcher == null ||
            activity?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != true
        ) {
            return@withLock
        }
        val request = MediaStore.createWriteRequest(
            context.contentResolver,
            missing
        )
        val allowed = CompletableDeferred<Boolean>().also {
            answer = it
        }
        withContext(Dispatchers.Main) {
            launcher.launch(IntentSenderRequest.Builder(request.intentSender).build())
        }
        if (!allowed.await()) {
            refused += missing
        }
    }
}

actual suspend fun allowChanges(
    paths: List<String>,
    again: Boolean,
) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        FileChanges.allow(
            paths = paths,
            again = again
        )
    }
}

/**
 * The MediaStore items of [paths], by their absolute path; files MediaStore doesn't know are left out.
 */
internal fun mediaItems(paths: List<String>): Map<String, MediaItem> {
    // Files, not Audio.Media: that one leaves out playlist files, which Organize imports and deletes
    val collection = MediaStore.Files.getContentUri("external")
    val files = paths.map {
        File(localFilePath(it)).absolutePath
    }
    // Few enough arguments for one query each
    return files.chunked(500).flatMap { chunk ->
        context().contentResolver.query(
            collection,
            arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.DATA,
                MediaStore.Audio.Media.OWNER_PACKAGE_NAME,
                MediaStore.Files.FileColumns.MEDIA_TYPE
            ),
            "${MediaStore.Audio.Media.DATA} IN (${chunk.joinToString { "?" }})",
            chunk.toTypedArray(),
            null
        )?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    // Android's dialog refuses the whole batch over one address that only says "file"
                    @Suppress("DEPRECATION") // the only address of a playlist file that the dialog takes
                    val typed = when (cursor.getInt(3)) {
                        MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO ->
                            MediaStore.Audio.Media.getContentUri("external")

                        MediaStore.Files.FileColumns.MEDIA_TYPE_PLAYLIST ->
                            MediaStore.Audio.Playlists.getContentUri("external")

                        else -> null
                    }
                    val item = MediaItem(
                        uri = ContentUris.withAppendedId(typed ?: collection, cursor.getLong(0)),
                        path = cursor.getString(1),
                        owner = cursor.getString(2),
                        canAsk = typed != null
                    )
                    add(item.path to item)
                }
            }
        }.orEmpty()
    }.toMap()
}

/**
 * Has MediaStore scan the files of [paths] that are there but that it lost track of, e.g. after a move: Android
 * denies the app a file MediaStore doesn't know, to play, tag or delete. Returns the MediaStore items of [paths]
 * afterward.
 */
internal suspend fun indexForgotten(paths: List<String>): Map<String, MediaItem> {
    val known = withContext(Dispatchers.IO) {
        mediaItems(paths)
    }
    val forgotten = paths.map {
        File(localFilePath(it)).absolutePath
    }.filter {
        it !in known && File(it).exists()
    }
    if (forgotten.isEmpty()) {
        return known
    }
    Logger.i {
        "Having MediaStore scan ${forgotten.size} files it lost track of"
    }
    val left = AtomicInteger(forgotten.size)
    // Each file reports back once, also when its scan fails; the limit only guards against a scanner that hangs
    withTimeoutOrNull(60.seconds) {
        suspendCancellableCoroutine { continuation ->
            MediaScannerConnection.scanFile(
                context(),
                forgotten.toTypedArray(),
                null
            ) { _, _ ->
                if (left.decrementAndGet() == 0) {
                    continuation.resume(Unit)
                }
            }
        }
    }
    return withContext(Dispatchers.IO) {
        mediaItems(paths)
    }
}

/**
 * The MediaStore item of [path] where only MediaStore may change it: on Android 11+ for a file of another app.
 */
internal fun othersMediaItem(path: String): MediaItem? = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
    null
} else {
    mediaItems(listOf(path)).values.firstOrNull()?.takeUnless {
        it.isOwn
    }
}

internal fun context(): Context = KoinPlatform.getKoin().get<Context>()

// The tag library rewrites a file by its path, which Android 11+ refuses for another app's file, so it edits a
// copy that MediaStore writes back
internal actual fun editSongFile(
    file: File,
    edit: (File) -> Unit,
) {
    val item = othersMediaItem(file.path)
    if (item == null) {
        edit(file)
        return
    }
    val copy = File.createTempFile("edit", ".${file.extension}", context().cacheDir)
    val output = try {
        file.copyTo(
            target = copy,
            overwrite = true
        )
        edit(copy)
        // Refused by the user, the song is still whole and its copy not needed
        context().contentResolver.openOutputStream(item.uri, "wt") ?: error("Can't write ${item.uri}")
    } catch (e: Exception) {
        copy.delete()
        throw e
    }
    runCatching {
        output.use {
            copy.inputStream().use { input ->
                input.copyTo(it)
            }
        }
    }.onFailure {
        // Written back halfway, the copy is the only whole version of the song
        throw IOException("Couldn't write back $file; the edited song is kept at $copy", it)
    }
    copy.delete()
}
