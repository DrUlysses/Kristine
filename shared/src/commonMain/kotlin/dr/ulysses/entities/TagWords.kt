package dr.ulysses.entities

/**
 * Turns the audio tagger's probabilities into tag words. [labels] name them as `<head>/<class>`, e.g.
 * `genre_discogs400/Rock---Indie Rock`, `mood_happy/happy`, `gender/female`, `mtg_jamendo_instrument/piano`.
 *
 * Up to 3 styles: the best ones with at least half the probability of the song's best style (averaged over a whole
 * song, a fixed threshold left some songs without any), K-pop counted as pop (the model hears it in most Western pop),
 * styles of the same name merged. Then the 5 yes/no moods, up to 3 moods/themes (calm, romantic, summer, …),
 * the vocals, and up to 2 instruments.
 */
internal fun tagWords(
    probabilities: FloatArray,
    labels: List<String>,
): List<String> {
    val byLabel = labels.zip(probabilities.toList()).toMap()
    val styles = byLabel.filterKeys {
        it.startsWith("genre_discogs400/")
    }.entries.groupBy {
        val style = it.key.substringAfterLast("---")
        if (style == "K-pop") {
            "pop"
        } else {
            style
        }
    }.mapValues {
        it.value.maxOf { entry ->
            entry.value
        }
    }.entries.sortedByDescending {
        it.value
    }
    val best = styles.firstOrNull()?.value ?: 0f
    val moods = listOf("happy", "sad", "aggressive", "relaxed", "party").filter {
        (byLabel["mood_$it/$it"] ?: 0f) > 0.5f
    }
    val themes = byLabel.filterKeys {
        it.startsWith("mtg_jamendo_moodtheme/")
    }.filterValues {
        it > MIN_THEME
    }.entries.sortedByDescending {
        it.value
    }.take(3).map {
        it.key.substringAfter("/")
    }
    val vocals = when {
        (byLabel["voice_instrumental/voice"] ?: 0f) <= 0.5f -> "instrumental"
        (byLabel["gender/male"] ?: 0f) > 0.7f -> "male-vocals"
        (byLabel["gender/female"] ?: 0f) > 0.7f -> "female-vocals"
        else -> "vocals"
    }
    val instruments = byLabel.filterKeys {
        it.startsWith("mtg_jamendo_instrument/")
    }.filterValues {
        it > 0.3f
    }.entries.sortedByDescending {
        it.value
    }.take(2).map {
        it.key.substringAfter("/")
    }
    val words = buildList {
        styles.filter {
            it.value >= best / 2
        }.take(3).mapTo(this) {
            it.key.replace("&", "n")
        }
        addAll(moods)
        addAll(themes)
        add(vocals)
        addAll(instruments)
    }
    return words.mapNotNull(::tagWord).distinct()
}

// Measured on the library: a song's best mood/theme averages about 0.2, and 0.1 leaves 3 % of songs without one
private const val MIN_THEME = 0.1f
