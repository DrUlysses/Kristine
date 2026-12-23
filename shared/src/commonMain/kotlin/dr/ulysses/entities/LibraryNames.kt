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
fun albumTitleOf(song: Song) = albumOf(song)?.let { album ->
    withoutReleaseNotes(song)!!.replace(
        regex = EDITION_IN_BRACKETS,
        replacement = ""
    ).replace(
        regex = EDITION_AT_END,
        replacement = ""
    ).trim().ifEmpty {
        album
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
 * Equal for the spellings of one name: case, punctuation, "&" for "and" and "ё" for "е" aside.
 */
fun nameKey(name: String) = name.lowercase().replace(
    oldValue = "&",
    newValue = "and"
).replace(
    oldChar = 'ё',
    newChar = 'е'
).filter {
    it.isLetterOrDigit()
}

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
fun mostCommon(names: List<String>) = names.groupingBy {
    it
}.eachCount().maxBy {
    it.value
}.key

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

private val EDITION_IN_BRACKETS = Regex(
    pattern = """\s*[(\[][^)\]]*\b(edition|deluxe|bonus|remaster\w*|cd|disc|vinyl|lp|single|promo|ep|version|special|limited|expanded|japanese)\b[^)\]]*[)\]]""",
    option = RegexOption.IGNORE_CASE
)

// Also glued on by tag editors that drop the brackets: "AlbumSpecial Edition", "Album2010 Edition"
private val EDITION_AT_END = Regex(
    pattern = """\s*(\b(cd|disc)\s*\d+\b.*|(\d{4}|special|super|limited|expanded)?\s*(edition|deluxe)(\s+edition)?)$""",
    option = RegexOption.IGNORE_CASE
)
