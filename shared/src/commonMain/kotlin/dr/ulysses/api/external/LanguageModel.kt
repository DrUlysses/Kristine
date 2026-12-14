package dr.ulysses.api.external

import dr.ulysses.Logger
import dr.ulysses.api.internal.AskRequest
import dr.ulysses.api.internal.LibraryClient
import dr.ulysses.api.internal.isRemote
import dr.ulysses.entities.SettingKey
import dr.ulysses.entities.SettingsRepository
import io.ktor.client.*
import io.ktor.client.plugins.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * A local model server that speaks the OpenAI chat API (llama.cpp, LM Studio, Ollama), at the address and with the
 * model of [SettingKey.AiServer] and [SettingKey.AiModel].
 */
internal object LanguageModel {
    private val client = HttpClient {
        install(HttpTimeout) {
            connectTimeoutMillis = 3.seconds.inWholeMilliseconds
            // A 9B model answering a long batch
            requestTimeoutMillis = 5.minutes.inWholeMilliseconds
            // OkHttp's own 10 s cut a batch of songs off before the model answered
            socketTimeoutMillis = 5.minutes.inWholeMilliseconds
        }
    }

    // One request at a time: the model server is shared with Home Assistant's voice assistant
    private val mutex = Mutex()

    /**
     * The models the server at [baseUrl] offers; null when it doesn't answer like a model server.
     * Outside the one-at-a-time queue: listing models costs the server nothing, and discovery asks many hosts at once.
     */
    suspend fun probe(baseUrl: String): List<String>? = runCatching {
        val response = client.get("${baseUrl.trimEnd('/')}/v1/models")
        if (!response.status.isSuccess()) {
            return null
        }
        json.decodeFromString<ModelList>(response.bodyAsText()).data.map {
            it.id
        }
    }.onFailure {
        currentCoroutineContext().ensureActive()
    }.getOrNull()

    suspend fun isReachable(): Boolean = baseUrl()?.let {
        !probe(it).isNullOrEmpty()
    } == true

    /**
     * Waits until the model server answers, checking each minute; queued jobs wait here while it's off.
     */
    suspend fun awaitReachable() {
        while (!isReachable()) {
            delay(1.minutes)
        }
    }

    /**
     * The model's answer to [prompt], without a leading thinking block; null when no server is set or it can't be
     * reached. A connected client without its own server uses the Kristine server's.
     */
    suspend fun ask(
        system: String,
        prompt: String,
        asJson: Boolean = false,
    ): String? {
        // A client without a model of its own asks the server's
        val baseUrl = baseUrl() ?: return if (isRemote) {
            LibraryClient.ask(
                AskRequest(
                    system = system,
                    prompt = prompt,
                    asJson = asJson
                )
            )
        } else {
            null
        }
        val model = SettingsRepository.get(SettingKey.AiModel)?.value?.trim()?.ifBlank {
            null
        } ?: probe(baseUrl)?.firstOrNull() ?: return null
        return request {
            val response = client.post("$baseUrl/v1/chat/completions") {
                contentType(ContentType.Application.Json)
                setBody(
                    json.encodeToString(
                        ChatRequest(
                            model = model,
                            messages = listOf(
                                ChatMessage(
                                    role = "system",
                                    content = system
                                ),
                                ChatMessage(
                                    role = "user",
                                    content = prompt
                                )
                            ),
                            temperature = 0.2,
                            responseFormat = if (asJson) {
                                ResponseFormat("json_object")
                            } else {
                                null
                            }
                        )
                    )
                )
            }
            check(response.status.isSuccess()) {
                "$baseUrl: ${response.status}"
            }
            json.decodeFromString<ChatResponse>(response.bodyAsText()).choices.firstOrNull()?.message?.content
                ?.replace(
                    regex = THINKING,
                    replacement = ""
                )?.trim()
        }
    }

    /**
     * The model's answer to [prompt] read as [T]; asked a second time when the first answer isn't that JSON.
     */
    suspend inline fun <reified T> askJson(
        system: String,
        prompt: String,
    ): T? {
        repeat(2) {
            val answer = ask(
                system = "$system\nAnswer with JSON only.",
                prompt = prompt,
                asJson = true
            ) ?: return null
            runCatching {
                val bare = answer.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
                json.decodeFromString<T>(bare)
            }.onSuccess {
                return it
            }.onFailure {
                Logger.w(it) {
                    "The model's answer isn't the JSON asked for: $answer"
                }
            }
        }
        return null
    }

    private suspend fun baseUrl() = SettingsRepository.get(SettingKey.AiServer)?.value?.trim()?.trimEnd('/')?.ifBlank {
        null
    }

    private suspend fun <T> request(block: suspend () -> T?): T? = mutex.withLock {
        runCatching {
            block()
        }.onFailure {
            currentCoroutineContext().ensureActive()
            Logger.w(it) {
                "The AI server couldn't be reached"
            }
        }.getOrNull()
    }

    private val THINKING = Regex("^\\s*<think>[\\s\\S]*?</think>")

    @Serializable
    private data class ModelList(
        val data: List<Model>,
    )

    @Serializable
    private data class Model(
        val id: String,
    )

    @Serializable
    private data class ChatRequest(
        val model: String,
        val messages: List<ChatMessage>,
        // Low: sorting and tagging want the likeliest answer
        val temperature: Double,
        @SerialName("response_format")
        val responseFormat: ResponseFormat? = null,
    )

    @Serializable
    private data class ChatMessage(
        val role: String,
        val content: String,
    )

    @Serializable
    private data class ResponseFormat(
        val type: String,
    )

    @Serializable
    private data class ChatResponse(
        val choices: List<Choice>,
    )

    @Serializable
    private data class Choice(
        val message: ChatMessage,
    )
}
