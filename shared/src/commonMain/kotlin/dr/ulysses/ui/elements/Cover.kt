package dr.ulysses.ui.elements

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.compose.asPainter
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import kotlin.concurrent.Volatile

/**
 * Album art loaded by [load] once per [key]; an album icon while there is none.
 */
@Composable
fun Cover(
    key: Any,
    size: Dp = 56.dp,
    load: suspend () -> ByteArray?,
) {
    val context = LocalPlatformContext.current
    val cacheKey = "cover:$key:$coverVersion"
    // A row scrolled back into view shows its cover from memory: no DB or server call, no decoding
    val cached = remember(cacheKey) {
        SingletonImageLoader.get(context).memoryCache?.get(MemoryCache.Key(cacheKey))?.image
    }
    var bytes by remember(cacheKey) {
        mutableStateOf<ByteArray?>(null)
    }
    LaunchedEffect(cacheKey) {
        if (cached == null && cacheKey !in withoutCover) {
            bytes = load()
            if (bytes == null) {
                withoutCover += cacheKey
            }
        }
    }
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        modifier = Modifier.size(size)
    ) {
        when {
            cached != null -> Image(
                painter = remember(cached) {
                    cached.asPainter(context)
                },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )

            // Coil decodes off the main thread, scaled down to the cover's size, and keeps it under the cache key
            bytes != null -> AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(bytes)
                    .memoryCacheKey(cacheKey)
                    .build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )

            else -> Box(
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Album,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(size / 2)
                )
            }
        }
    }
}

/**
 * Call when a song's artwork was edited: every cover loads again, as any of them may show it.
 */
internal fun forgetCovers() {
    coverVersion++
}

// Part of every cache key, so an edit makes the old covers unreachable
@Volatile
private var coverVersion = 0

// The covers known to have no art, so their rows don't ask again; only used on the main thread
private val withoutCover = HashSet<String>()
