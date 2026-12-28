package dr.ulysses.entities

/**
 * The song's album, or null when its tags don't name one.
 */
fun albumOf(song: Song) = song.album?.trim()?.takeUnless {
    it.isEmpty() || it.equals(
        other = "Unknown album",
        ignoreCase = true
    )
}

/**
 * The song's album without what tells its editions and releases apart, so they count as one album: "Album (Deluxe)",
 * "AlbumDeluxe", "Album (CD Single) CD2", "Album [Disc 1]", "Artist - Album", "2018 - Album" and "Album (2018)" are all
 * "Album". Null when its tags don't name one.
 */
fun albumTitleOf(song: Song) = withoutReleaseNotes(song)?.let(::plainAlbum)

/**
 * [title] without its track number and what only describes the release or the video: "01 - Title (Official Video)",
 * "Title [2011 Remaster]" and "Title - Remastered 2011" are "Title". What names another recording stays, like "(Live)",
 * "(Artist remix)" or "(feat. Guest)", and so does a title that is nothing else, like "22" or "(Deluxe)".
 */
fun plainTitle(title: String) = withoutNotes(
    title.trim().replace(
        regex = TRACK_NUMBER,
        replacement = ""
    )
).ifEmpty {
    title.trim()
}

/**
 * [album] without the notes [plainTitle] drops and a disc number or edition at its end.
 */
fun plainAlbum(album: String): String {
    val shorter = withoutNotes(album).replace(
        regex = EDITION_AT_END,
        replacement = ""
    ).trim()
    return if (shorter.isEmpty() || shorter == album) {
        album
    } else {
        // "Album (CD Single) CD2": the brackets are at the end only now
        plainAlbum(shorter)
    }
}

/**
 * [name] without the release notes at its end, in brackets or after a dash; empty when it is nothing else.
 */
private fun withoutNotes(name: String): String {
    val text = name.trim()
    if (text.isEmpty() || text.last() !in CLOSING) {
        val dash = text.lastIndexOf(" - ")
        val note = text.substring(dash + 1)
        // A dash inside brackets doesn't end the title: "Title [Artist - Remix] Official Video"
        val isAfterTitle = dash > 0 && note.none(CLOSING::contains)
        return if (isAfterTitle && DASHED_NOTE.containsMatchIn(note) && isReleaseNote(note)) {
            withoutNotes(text.take(dash))
        } else {
            text
        }
    }
    val opening = openingOfLast(text)
    if (opening < 0) {
        return text
    }
    val before = text.take(opening)
    val note = text.substring(
        startIndex = opening + 1,
        endIndex = text.lastIndex
    )
    val start = withoutNotes(before)
    val inside = withoutNotes(note)
    if (inside.isEmpty() || isReleaseNote(note)) {
        return start
    }
    // "Title (Official Video) [Live]", "Title (Live [Official Video])"
    val space = before.takeLastWhile(Char::isWhitespace)
    return "$start$space${text[opening]}$inside${text.last()}".trim()
}

/**
 * Where the bracket [text] ends with was opened, brackets inside it aside; -1 when it wasn't.
 */
private fun openingOfLast(text: String): Int {
    var depth = 0
    for (index in text.indices.reversed()) {
        when (text[index]) {
            in CLOSING -> depth++
            in OPENING -> if (--depth == 0) {
                return index
            }
        }
    }
    return -1
}

/**
 * Whether [note] only describes the release or the video, not another recording. Words like "Bonus" count only when
 * nothing else is said, so a part of the title that uses one stays.
 */
private fun isReleaseNote(note: String): Boolean {
    val words = note.lowercase().split(NOT_IN_WORDS).filter {
        it.isNotEmpty()
    }
    val isEdition = words.any { word ->
        EDITION_WORDS.any(word::startsWith)
    }
    val isOnlyNotes = words.all { word ->
        word in NOTE_WORDS || word in FILLER_WORDS || word.first().isDigit() || EDITION_WORDS.any(word::startsWith)
    }
    return when {
        words.any {
            it in OTHER_RECORDING_WORDS
        } -> false
        // "(Deluxe Version)", but "(Artist's Version)" and "(Single Version)" are recordings of their own
        "version" in words -> isEdition && isOnlyNotes
        isEdition -> true
        // Also with a label's or the artist's name: "(Label Official Video)"
        words.any {
            it.startsWith("official") || it.startsWith("официальн")
        } && words.any {
            it in VIDEO_WORDS
        } -> true

        else -> isOnlyNotes && words.any {
            it in NOTE_WORDS
        }
    }
}

/**
 * The song's main artist, whose page, albums and folder it belongs to: "Artist, Guest" and "Artist feat. Guest" are
 * Artist's. Not split at "&", which is part of band names like "A & B".
 */
fun artistOf(song: Song) = song.artist.split(
    regex = FEATURING,
    limit = 2
).first().trim()

/**
 * The artists credited besides [artistOf]: "Guest" for "Artist, Guest".
 */
fun featuredOf(song: Song) = song.artist.split(FEATURING).drop(1).map {
    it.trim()
}.filter {
    it.isNotEmpty()
}

/**
 * Equal for the spellings of one name: case, punctuation, "&" for "and", "ё" for "е" and how accents are stored
 * aside. "Café" and "Cafe" are different names.
 */
fun nameKey(name: String) = composed(name).lowercase().replace(
    oldValue = "&",
    newValue = "and"
).replace(
    oldChar = 'ё',
    newChar = 'е'
).filter {
    it.isLetterOrDigit()
}

/**
 * Whether a search for [query] finds this text: case aside, and "é" as one character is the same as "e" with a
 * separate accent.
 */
internal fun String.containsText(query: String) = decomposed(this).contains(
    other = decomposed(query),
    ignoreCase = true
)

/**
 * [text] with every accent as a character of its own (Unicode's NFD). Not composed: then "Cafe" would no longer find
 * a "Café" stored this way.
 */
internal expect fun decomposed(text: String): String

/**
 * [text] with every accent as part of its letter (Unicode's NFC): the same for names that look the same.
 */
internal expect fun composed(text: String): String

/**
 * Whether [a] and [b] are written the same, however their accents are stored.
 */
internal fun looksSame(
    a: String?,
    b: String?,
) = a == b || (a != null && b != null && composed(a) == composed(b))

/**
 * What a list sorted by [name]'s [nameKey] shows while fast scrolling past it: its first letter, or "#" for a number.
 */
fun indexLetter(name: String): String? = nameKey(name).firstOrNull()?.let {
    if (it.isDigit()) {
        "#"
    } else {
        it.uppercase()
    }
}

/**
 * Songs by title, as the Songs list shows them: case, punctuation and "ё"/"е" aside, so the same word sorts together,
 * and numbers by value, so "Part 2" comes before "Part 10".
 */
val byTitle: Comparator<Song> = Comparator<Song> { a, b ->
    naturalOrder(
        a = nameKey(a.title),
        b = nameKey(b.title)
    )
}.thenBy {
    it.title
}

/**
 * [a] before [b] like text, but with runs of digits compared by their value.
 */
private fun naturalOrder(
    a: String,
    b: String,
): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        if (a[i].isDigit() && b[j].isDigit()) {
            val endA = digitsEnd(
                text = a,
                from = i
            )
            val endB = digitsEnd(
                text = b,
                from = j
            )
            // Without leading zeros, the longer number is the larger one
            val numberA = a.substring(i, endA).trimStart('0')
            val numberB = b.substring(j, endB).trimStart('0')
            val byValue = compareValuesBy(
                numberA,
                numberB,
                String::length,
                {
                    it
                }
            )
            if (byValue != 0) {
                return byValue
            }
            i = endA
            j = endB
        } else {
            if (a[i] != b[j]) {
                return a[i].compareTo(b[j])
            }
            i++
            j++
        }
    }
    return (a.length - i).compareTo(b.length - j)
}

private fun digitsEnd(
    text: String,
    from: Int,
): Int {
    var end = from
    while (end < text.length && text[end].isDigit()) {
        end++
    }
    return end
}

/**
 * The key the Albums list groups a song under, or null for a song without album: one album per title and artist.
 */
fun albumKey(song: Song) = albumTitleOf(song)?.let {
    "${nameKey(it)}|${nameKey(artistOf(song))}"
}

/**
 * The spelling most of [names] use.
 */
fun mostCommon(names: List<String>) = spellings(names).first().first

/**
 * Each spelling in [names] and how many use it, the most used first. One that is stored in two ways is the way most
 * use.
 */
internal fun spellings(names: List<String>): List<Pair<String, Int>> = names.groupBy(::composed).values.map { same ->
    same.groupingBy {
        it
    }.eachCount().maxBy {
        it.value
    }.key to same.size
}.sortedByDescending {
    it.second
}

private val FEATURING = Regex(
    pattern = """,\s*|\s+(?:feat\.?|ft\.?|featuring)\s+""",
    option = RegexOption.IGNORE_CASE
)

/**
 * The song's album without the artist or year that downloads put around it: "Artist - Album", "2018 - Album" and
 * "Album (2018)" are "Album". Null when its tags don't name one.
 */
fun withoutReleaseNotes(song: Song) = albumOf(song)?.let { album ->
    album.removePrefix(
        prefix = "${artistOf(song)} - "
    ).replace(
        regex = RELEASE_YEAR,
        replacement = ""
    ).trim().ifEmpty {
        album
    }
}

// The year before the title, "2018 - Album", or after it, "Album (2018)"
private val RELEASE_YEAR = Regex("""^\d{4}\s+-\s+|\s*\(\d{4}\)$""")

// Also glued on by tag editors that drop the brackets: "AlbumSpecial Edition", "Album2010 Edition"
private val EDITION_AT_END = Regex(
    pattern = """\s*(\b(cd|disc)\s*\d+\b[^)\]]*|(\d{4}|special|super|limited|expanded|deluxe)\s*edition|(super\s*)?deluxe|\s-\s+single)$""",
    option = RegexOption.IGNORE_CASE
)

/**
 * Words in brackets that name another version of a song.
 */
internal val VERSION_WORDS = setOf(
    "acoustic", "live", "mix", "edit", "nightcore", "instrumental", "cover", "karaoke", "demo", "mashup", "vs",
    "bootleg", "slowed", "sped", "reverb", "acapella", "unplugged", "orchestral"
)

private const val OPENING = "([【（"
private const val CLOSING = ")]】）"

// The number needs a separator, or a leading zero and a space: "12 Words", "10:35", "4th" and "24-7" are titles
private val TRACK_NUMBER = Regex(
    """^(?:(?:\d-)?0\d(?:\s*[.)_\-]+\s*|\s+)(?=[^\d\s.,:;/&+%\-–])|(?:\d-)?0\d\s+[\-–]\s+(?=\S)|\d{1,3}(?:[.)]|\s+[\-–])\s+(?=[^\d\s]))"""
)

private val NOT_IN_WORDS = Regex("""[\s.,:;!?/|&+'"’‘“”()\[\]【】（）_\-–—]+""")

// After a dash more words belong to the title, so only the usual "Title - 2011 Remaster" counts
private val DASHED_NOTE = Regex(
    pattern = "remaster|official|ремастер|официальн",
    option = RegexOption.IGNORE_CASE
)

// The start of the words, for "Remastered" and "Издания"
private val EDITION_WORDS = listOf("deluxe", "edition", "remaster", "делюкс", "издани", "ремастер")

private val VIDEO_WORDS = setOf(
    "video", "audio", "lyric", "lyrics", "visualizer", "visualiser", "clip", "mv", "видео", "видеоклип", "аудио", "клип"
)

private val NOTE_WORDS = VIDEO_WORDS + setOf(
    "official",
    "hd",
    "hq",
    "uhd",
    "bonus",
    "explicit",
    "cd",
    "disc",
    "vinyl",
    "lp",
    "ep",
    "single",
    "promo",
    "expanded",
    "официальный",
    "официальное",
    "официальная",
    "премьера",
    "клипа",
    "текст",
    "бонус"
)

// Say nothing alone: "(Music)" or "(Album)" can be part of a title
private val FILLER_WORDS = setOf(
    "music", "album", "track", "tracks", "version", "special", "limited", "original", "japanese", "full", "new", "the",
    "музыкальный", "песни", "трек"
)

private val OTHER_RECORDING_WORDS = VERSION_WORDS + setOf(
    "remix", "remixed", "remixes", "dub", "rework", "session", "sessions", "radio", "club", "extended", "feat", "ft",
    "featuring", "with", "концерт", "концерта", "концертная", "концертное", "живое", "ремикс", "акустика",
    "акустическая", "кавер", "демо", "минус"
)
