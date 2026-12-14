package dr.ulysses.ui.elements

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import dr.ulysses.api.external.LanguageModel
import dr.ulysses.api.internal.TagEdit
import dr.ulysses.entities.TagRepository
import dr.ulysses.entities.tagWord
import kotlinx.coroutines.launch

/**
 * The song's tags as chips the user can remove, a field to add one, and on request their translation into the
 * device's language (shown only, the tags stay English).
 */
@Composable
fun SongTags(path: String) {
    val scope = rememberCoroutineScope()
    val language = LocalLocale.current.language
    var words by remember(path) {
        mutableStateOf(emptyList<String>())
    }
    var newWord by remember(path) {
        mutableStateOf("")
    }
    var isTranslating by remember {
        mutableStateOf(false)
    }
    var showsTranslation by remember {
        mutableStateOf(false)
    }

    suspend fun load() {
        words = TagRepository.of(path).filterNot {
            it.isRemoved
        }.map {
            it.word
        }
    }

    fun edit(
        word: String,
        add: Boolean,
    ) {
        scope.launch {
            TagRepository.edit(
                TagEdit(
                    path = path,
                    word = word,
                    add = add
                )
            )
            load()
        }
    }

    fun add() {
        val word = tagWord(newWord) ?: return
        newWord = ""
        edit(
            word = word,
            add = true
        )
    }

    LaunchedEffect(path) {
        load()
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Tags",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f)
            )
            // Tags are English already
            if (language != "en" && words.isNotEmpty()) {
                TextButton(
                    enabled = !isTranslating,
                    onClick = {
                        if (showsTranslation) {
                            showsTranslation = false
                            return@TextButton
                        }
                        scope.launch {
                            isTranslating = true
                            translate(
                                words = words,
                                language = language
                            )
                            isTranslating = false
                            showsTranslation = true
                        }
                    }
                ) {
                    Text(
                        if (showsTranslation) {
                            "Show English"
                        } else {
                            "Translate"
                        }
                    )
                }
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            words.forEach { word ->
                InputChip(
                    selected = false,
                    onClick = {},
                    label = {
                        Text(
                            if (showsTranslation) {
                                translations["$language|$word"] ?: word
                            } else {
                                word
                            }
                        )
                    },
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                edit(
                                    word = word,
                                    add = false
                                )
                            },
                            modifier = Modifier.size(InputChipDefaults.IconSize)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Remove $word"
                            )
                        }
                    }
                )
            }
        }
        OutlinedTextField(
            value = newWord,
            onValueChange = {
                newWord = it
            },
            label = {
                Text("Add tag")
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                imeAction = ImeAction.Done
            ),
            keyboardActions = KeyboardActions(
                onDone = {
                    add()
                }
            ),
            trailingIcon = {
                IconButton(
                    enabled = tagWord(newWord) != null,
                    onClick = ::add
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = "Add tag"
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
    }
}

// Translations asked for already, by "language|word", for as long as the app runs
private val translations = HashMap<String, String>()

/**
 * Asks the model for the [words] not translated into [language] yet; words it can't answer stay English.
 */
private suspend fun translate(
    words: List<String>,
    language: String,
) {
    val missing = words.filter {
        "$language|$it" !in translations
    }
    if (missing.isEmpty()) {
        return
    }
    LanguageModel.askJson<Map<String, String>>(
        system = "Translate these music tags into the language with the ISO 639-1 code \"$language\". " +
                "Keep each short. Answer as {\"<tag>\": \"<translation>\"}.",
        prompt = missing.joinToString(", ")
    )?.forEach { (word, translation) ->
        translations["$language|$word"] = translation
    }
}
