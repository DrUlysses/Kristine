package dr.ulysses

enum class Platform {
    Android,
    Desktop,
    Ios,
    Web,
}

expect val platform: Platform
