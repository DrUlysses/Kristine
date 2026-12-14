package dr.ulysses.entities

import dr.ulysses.Logger
import dr.ulysses.api.external.Catalog
import dr.ulysses.api.external.LanguageModel
import dr.ulysses.api.external.json
import dr.ulysses.api.internal.LibraryClient
import dr.ulysses.api.internal.LibraryTasks
import dr.ulysses.api.internal.TagSongsCommand
import dr.ulysses.api.internal.isRemote
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlin.time.Duration.Companion.minutes

/**
 * Gives the library's sorted songs without tags a few words each, from Deezer's genres of their album and the AI
 * model, in the background; while connected the server tags its own library.
 */
object Tagger {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val localState = MutableStateFlow(State())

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
     * Tags the untagged sorted songs, unless tagging runs already or no AI server is set.
     */
    fun start() {
        if (isRemote) {
            LibraryTasks.send(TagSongsCommand)
            return
        }
        if (localState.value.step != null) {
            return
        }
        localState.value = State(
            step = "Tagging songs"
        )
        scope.launch {
            runCatching {
                tagAll()
            }.onFailure {
                currentCoroutineContext().ensureActive()
                Logger.e(it) {
                    "Tagging songs failed"
                }
            }
            localState.value = State()
        }
    }

    /**
     * Whether the library's device (the server while connected) has an AI server set.
     */
    suspend fun hasAiServer(): Boolean = if (isRemote) {
        LibraryClient.settings()
    } else {
        SettingsRepository.getAll()
    }.any {
        it.key == SettingKey.AiServer && !it.value.isNullOrBlank()
    }

    private suspend fun tagAll() {
        if (!hasAiServer()) {
            return
        }
        val songs = TagRepository.untagged()
        songs.chunked(BATCH).forEachIndexed { index, batch ->
            localState.value = State(
                step = "Tagging songs",
                done = index * BATCH,
                total = songs.size
            )
            // A batch the model couldn't answer waits for it instead of leaving the songs untagged for good
            while (!tag(batch)) {
                localState.value = localState.value.copy(
                    step = "Waiting for the AI server"
                )
                delay(1.minutes)
                LanguageModel.awaitReachable()
            }
        }
    }

    /**
     * Asks the model for [songs]' words and stores them; false when it gave no answer.
     */
    private suspend fun tag(songs: List<Song>): Boolean {
        val questions = songs.mapIndexed { index, song ->
            Question(
                id = index,
                title = song.title,
                artist = song.artist,
                album = albumOf(song),
                genres = genres(song)
            )
        }
        val answers = LanguageModel.askJson<Answers>(
            system = SYSTEM.replace(
                oldValue = "{vocabulary}",
                newValue = TagRepository.vocabulary(VOCABULARY).joinToString(", ")
            ),
            prompt = json.encodeToString(questions)
        ) ?: return false
        answers.tags.forEach { answer ->
            val song = songs.getOrNull(answer.id) ?: return@forEach
            TagRepository.addAi(
                path = song.path,
                words = answer.words.mapNotNull(::tagWord).distinct().take(MAX_WORDS)
            )
        }
        return true
    }

    /**
     * Deezer's genres of the song's album; empty when Deezer doesn't know it, as for most rare songs.
     */
    private suspend fun genres(song: Song): List<String> = runCatching {
        albumTitleOf(song)?.let {
            Catalog.album(
                artist = artistOf(song),
                title = it
            )
        }?.let {
            Catalog.genres(it)
        }.orEmpty()
    }.onFailure {
        currentCoroutineContext().ensureActive()
    }.getOrDefault(emptyList())

    @Serializable
    private data class Question(
        val id: Int,
        val title: String,
        val artist: String,
        val album: String?,
        val genres: List<String>,
    )

    @Serializable
    private data class Answers(
        val tags: List<Answer>,
    )

    @Serializable
    private data class Answer(
        val id: Int,
        val words: List<String>,
    )

    // Songs per request: their answers fit well within a 16k context
    private const val BATCH = 30
    private const val VOCABULARY = 150
    private const val MAX_WORDS = 6

    private val SYSTEM = """
        You tag songs of a music library with short English words that help build playlists later.
        For each song give 3 to 6 lowercase words: its genre or style, its mood, and its character or occasion,
        e.g. "post-punk", "melancholic", "energetic", "acoustic", "russian-rock", "night-drive".
        Use what you know about the song and artist, and "genres", Deezer's genres of its album.
        Hyphenate words that belong together. Prefer words the library already uses: {vocabulary}.
        When you don't know a song, tag what its artist, album and title suggest, and fewer words.
        Answer as {"tags": [{"id": <id>, "words": ["…"]}]}, one entry per song.
    """.trimIndent()
}
