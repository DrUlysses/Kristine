package dr.ulysses.entities

import platform.Foundation.NSString
import platform.Foundation.decomposedStringWithCanonicalMapping
import platform.Foundation.precomposedStringWithCanonicalMapping

@Suppress("CAST_NEVER_SUCCEEDS") // A Kotlin string is an NSString here
internal actual fun decomposed(text: String): String = (text as NSString).decomposedStringWithCanonicalMapping

@Suppress("CAST_NEVER_SUCCEEDS")
internal actual fun composed(text: String): String = (text as NSString).precomposedStringWithCanonicalMapping
