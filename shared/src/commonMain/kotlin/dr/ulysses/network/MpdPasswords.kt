package dr.ulysses.network

import dr.ulysses.entities.Setting
import dr.ulysses.entities.SettingKey
import dr.ulysses.entities.SettingsRepository
import kotlinx.serialization.json.Json

/**
 * The password of each MPD server among the recent ones. Only as safe as the app's own files, like in other MPD
 * clients: MPD's protocol sends it unencrypted anyway.
 */
internal object MpdPasswords {
    suspend fun get(
        address: String,
        port: Int,
    ): String? = all()["$address:$port"]

    /**
     * Keeps [password] for [server], or takes it out when null, and forgets those of servers not in [recent].
     */
    suspend fun save(
        server: RecentServer,
        password: String?,
        recent: List<RecentServer>,
    ) {
        val saved = all()
        val servers = recent.filter {
            it.type == ServerType.Mpd
        }.mapTo(HashSet()) {
            it.key
        }
        val passwords = (saved - server.key + listOfNotNull(
            password?.let {
                server.key to it
            }
        )).filterKeys {
            it in servers
        }
        if (passwords != saved) {
            SettingsRepository.upsert(
                Setting(
                    key = SettingKey.MpdPasswords,
                    value = Json.encodeToString(passwords)
                )
            )
        }
    }

    private val RecentServer.key
        get() = "$address:$port"

    private suspend fun all(): Map<String, String> = SettingsRepository.get(SettingKey.MpdPasswords)?.value?.let {
        runCatching {
            Json.decodeFromString<Map<String, String>>(it)
        }.getOrNull()
    }.orEmpty()
}
