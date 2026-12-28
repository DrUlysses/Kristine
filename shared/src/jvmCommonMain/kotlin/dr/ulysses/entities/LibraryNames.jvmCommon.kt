package dr.ulysses.entities

import java.text.Normalizer

internal actual fun decomposed(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD)

internal actual fun composed(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC)
