package dr.ulysses.entities

import dr.ulysses.Logger
import kotlinx.browser.localStorage

private const val PREFIX = "kristine."

// The library keeps these too, but not in a private window or a second tab. A long queue is too much for this storage
// The browser refuses its storage when the user blocks site data; the app then works without
internal actual fun keepSetting(setting: Setting) {
    if (setting.key == SettingKey.LastQueue) {
        return
    }
    runCatching {
        localStorage.setItem(
            key = PREFIX + setting.key.name,
            value = setting.value.orEmpty()
        )
    }.onFailure {
        Logger.w(it) {
            "Couldn't keep ${setting.key}"
        }
    }
}

/**
 * The settings of earlier visits.
 */
internal fun keptSettings(): List<Setting> = runCatching {
    SettingKey.entries.mapNotNull { key ->
        localStorage.getItem(PREFIX + key.name)?.let {
            Setting(
                key = key,
                value = it
            )
        }
    }
}.getOrDefault(emptyList())
