package dr.ulysses.entities

internal actual fun decomposed(text: String): String = js("text.normalize('NFD')")

internal actual fun composed(text: String): String = js("text.normalize('NFC')")
