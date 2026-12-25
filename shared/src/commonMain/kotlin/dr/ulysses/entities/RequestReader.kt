package dr.ulysses.entities

/**
 * Reads a playlist request without an AI server: [TextModel] finds the library's tags closest to the text. The numbers
 * were set with 48 requests in English, German and Russian.
 */
internal object RequestReader {
    // The tags' vectors, so only the first request of an app run computes them
    private val tagVectors = mutableMapOf<String, FloatArray>()

    /**
     * The tags [request] asks for and those it doesn't want; null when there is no model on this device.
     *
     * @param artists The library's artists: with one of them in the request, it is about their songs
     */
    suspend fun idea(
        request: String,
        vocabulary: Set<String>,
        artists: List<String>,
    ): PlaylistIdea? {
        if (!TextModel.state.value.isInstalled) {
            return null
        }
        val text = request.trim().replace(
            regex = SPACES,
            replacement = " "
        ).take(MAX_LENGTH)
        val unwanted = NEGATION.findAll(text).flatMap {
            it.groupValues[1].split(AND)
        }.toList()
        // "Without drums" alone leaves nothing to look for but itself
        val wanted = text.replace(
            regex = NEGATION,
            replacement = " "
        ).takeIf {
            it.any(Char::isLetter)
        } ?: text
        val missing = vocabulary.filterNot(tagVectors::containsKey)
        val texts = buildList {
            add(wanted)
            addAll(unwanted)
            missing.mapTo(this) {
                "${it.replace('-', ' ')} music"
            }
        }
        val vectors = TextModel.embed(
            texts.map {
                "task: sentence similarity | query: $it"
            }
        ) ?: return null
        tagVectors += missing.zip(vectors.drop(1 + unwanted.size))
        val avoided = vectors.subList(1, 1 + unwanted.size).flatMap { vector ->
            val near = closest(
                vector = vector,
                words = vocabulary,
                margin = AVOIDED_MARGIN,
                // What the tags don't cover, such as swearing, must not leave out what happens to be closest
                min = AVOIDED_MIN
            ).take(MAX_AVOIDED)
            // With the closest one's kin: "without vocals" means female-vocals too, "without metal" every kind of it
            val kind = near.firstOrNull()?.substringAfterLast('-')
            vocabulary.filter {
                it in near || kind != null && kind in it
            }
        }.distinct()
        val named = artists.filter {
            text.names(it)
        }
        // The tags of a request like "songs by Artist" mean nothing and would bring in others' songs
        val picked = if (named.isEmpty()) {
            closest(
                vector = vectors[0],
                words = vocabulary - avoided.toSet(),
                margin = WANTED_MARGIN
            ).take(MAX_WANTED)
        } else {
            emptyList()
        }
        return PlaylistIdea(
            name = text,
            wanted = picked,
            avoided = avoided,
            unlikely = opposites(picked),
            artists = named
        )
    }

    /**
     * The [words] nearly as close to [vector] as the closest one, closest first; none that is less close than [min].
     */
    private fun closest(
        vector: FloatArray,
        words: Set<String>,
        margin: Float,
        min: Float = 0f,
    ): List<String> {
        val scores = words.associateWith { word ->
            val tag = tagVectors.getValue(word)
            var sum = 0f
            for (i in vector.indices) {
                sum += vector[i] * tag[i]
            }
            sum
        }
        val best = scores.values.maxOrNull() ?: return emptyList()
        return scores.entries.filter {
            it.value > best - margin && it.value >= min
        }.sortedByDescending {
            it.value
        }.map {
            it.key
        }
    }

    /**
     * What a song for the [wanted] tags is better without: the model finds what is close but doesn't know opposites,
     * and a song can be tagged both relaxed and energetic.
     */
    private fun opposites(wanted: List<String>): List<String> = OPPOSITES.filter { (some, others) ->
        wanted.count(some::contains) > wanted.count(others::contains)
    }.flatMap {
        it.second
    }.distinct() - wanted.toSet()

    /**
     * Whether this text has [artist] as whole words; a one-word name may be a common word ("rock"), so it
     * needs a "by" before it.
     */
    private fun String.names(artist: String): Boolean {
        val by = if (' ' in artist) {
            ""
        } else {
            "(?:by|from|von|от)\\s+"
        }
        return artist.any(Char::isLetterOrDigit) && Regex(
            pattern = "(?<![\\p{L}\\p{N}])$by${Regex.escape(artist)}(?![\\p{L}\\p{N}])",
            option = RegexOption.IGNORE_CASE
        ).containsMatchIn(this)
    }

    // The audio tagger's mood words
    private val CALM = setOf(
        "relaxed", "relaxing", "ambient", "meditative", "soundscape", "ballad", "downtempo", "sad", "calm", "soft",
    )
    private val LOUD = setOf(
        "aggressive", "energetic", "party", "heavy", "heavy-metal", "hardcore", "punk", "metalcore",
        "hardcore-hip-hop", "happy-hardcore", "fast",
    )
    private val BRIGHT = setOf("happy", "party", "funny", "summer")
    private val DARK = setOf("sad", "dark", "darkwave", "gothic-metal", "doom-metal", "horrorcore")
    private val OPPOSITES = listOf(CALM to LOUD, LOUD to CALM, BRIGHT to DARK, DARK to BRIGHT)

    // What follows "without", up to the next one, a punctuation mark or "but"; in English, German and Russian
    private const val WITHOUT = "(?:without|no|not|nothing|except|ohne|" +
            "kein\\p{L}*|nicht|nichts|außer|без|не|ничего|кроме)"
    private val NEGATION = Regex(
        pattern = "(?<!\\p{L})$WITHOUT(?!\\p{L})\\s+(.+?)" +
                "(?=[,.;:!?]|(?<!\\p{L})(?:but|aber|sondern|но|а|$WITHOUT)(?!\\p{L})|$)",
        option = RegexOption.IGNORE_CASE
    )
    private val AND = Regex(
        pattern = "\\s+(?:and|or|und|oder|и|или)(?:\\s+|$)",
        option = RegexOption.IGNORE_CASE
    )
    private val SPACES = Regex("\\s+")
    private const val MAX_LENGTH = 300
    private const val MAX_WANTED = 5
    private const val MAX_AVOIDED = 3
    private const val WANTED_MARGIN = 0.08f
    private const val AVOIDED_MARGIN = 0.025f
    private const val AVOIDED_MIN = 0.87f
}
