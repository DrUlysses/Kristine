package dr.ulysses.network

import dr.ulysses.entities.Setting
import dr.ulysses.entities.SettingKey
import dr.ulysses.entities.SettingsRepository
import kotlinx.serialization.json.Json

/**
 * This device's key for each server that approved it.
 */
internal object ServerKeys {
    suspend fun get(server: String): String? = all()[server]

    suspend fun save(
        server: String,
        key: String,
    ) = SettingsRepository.upsert(
        Setting(
            key = SettingKey.ServerKeys,
            value = Json.encodeToString(all() + (server to key))
        )
    )

    private suspend fun all(): Map<String, String> = SettingsRepository.get(SettingKey.ServerKeys)?.value?.let {
        runCatching {
            Json.decodeFromString<Map<String, String>>(it)
        }.getOrNull()
    }.orEmpty()
}
