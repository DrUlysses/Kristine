package dr.ulysses.entities

import dr.ulysses.Logger
import dr.ulysses.api.internal.LibraryTasks
import dr.ulysses.api.internal.TagSongsCommand
import dr.ulysses.api.internal.isRemote
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

/**
 * Gives the library's sorted songs without tags a few words each, from their sound with the audio tagger, in the
 * background; while connected the server tags its own library.
 */
object Tagger {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val localState = MutableStateFlow(State())

    /**
     * Held while the audio tagger is in the memory.
     */
    internal val turn = Mutex()

    val state: StateFlow<State> = LibraryTasks.localOrRemote(
        local = localState,
        remote = LibraryTasks.tagging
    )

    /**
     * @param step What runs now; null when nothing does
     */
    @Serializable
    data class State(
        val step: String? = null,
        val done: Int = 0,
        val total: Int = 0,
    )

    /**
     * Tags the untagged sorted songs from their sound, unless tagging runs already or this device has no audio tagger.
     * Connected, the server tags its library; with [install] (the user asked to tag) this device also copies the
     * server's audio tagger when it has none.
     */
    fun start(install: Boolean = false) {
        if (isRemote) {
            LibraryTasks.send(TagSongsCommand)
            // So this device can tag its own songs later, also without the server
            if (install && !AudioTagger.installed.value) {
                scope.launch {
                    AudioTagger.install()
                }
            }
            return
        }
        if (localState.value.step != null || !AudioTagger.installed.value) {
            return
        }
        localState.value = State(
            step = "Tagging songs"
        )
        scope.launch {
            runCatching {
                turn.withLock {
                    try {
                        tagAll()
                    } finally {
                        AudioTagger.close()
                    }
                }
            }.onFailure {
                currentCoroutineContext().ensureActive()
                Logger.e(it) {
                    "Tagging songs failed"
                }
            }
            localState.value = State()
        }
    }

    private suspend fun tagAll() {
        val songs = TagRepository.untagged()
        songs.forEachIndexed { index, song ->
            localState.value = State(
                step = "Tagging songs",
                done = index,
                total = songs.size
            )
            // A song that can't be decoded stays untagged
            AudioTagger.words(song.path)?.let {
                TagRepository.addAi(
                    path = song.path,
                    words = it
                )
            }
        }
    }
}
