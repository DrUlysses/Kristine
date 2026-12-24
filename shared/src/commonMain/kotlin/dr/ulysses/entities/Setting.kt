package dr.ulysses.entities

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToOneOrNull
import dr.ulysses.database.SharedDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

enum class SettingKey {
    SongsPath,
    PlaylistPath,
    AcoustIdApiKey, // free application key from acoustid.org, for identifying songs by their sound
    DiscogsToken, // free personal token from discogs.com, for finding rare songs' albums
    RecentServers, // the servers connected to lately, as JSON; not shown in Settings
    AmplifyDelayMs, // how much later this device's speaker sounds than the server's, while amplifying
    LastQueue, // the local queue, its current song and position, as JSON, restored when the app starts; not shown in Settings
    AiServer, // a local model server (OpenAI chat API) for tags, playlists and sorting; empty is off
    AiModel, // which of the AI server's models to use; empty uses its first
    KeepRunning, // Android: a notification keeps the app running in the background; "true" is on
}

@Serializable
data class Setting(
    val key: SettingKey,
    val value: String?,
)

object SettingsRepository : KoinComponent {
    private val sharedDatabase: SharedDatabase by inject()

    // Rows with keys this version doesn't know are skipped
    suspend fun getAll(): List<Setting> = sharedDatabase { db ->
        db.settingQueries.selectAll().awaitAsList().mapNotNull { row ->
            SettingKey.entries.find {
                it.name == row.key
            }?.let {
                Setting(
                    key = it,
                    value = row.value_
                )
            }
        }
    }

    suspend fun get(key: SettingKey): Setting? = sharedDatabase { db ->
        db.settingQueries.selectFirstByKey(key.name).awaitAsOneOrNull()?.let {
            Setting(
                key = key,
                value = it.value_
            )
        }
    }

    /**
     * The value of [key], now and after each change.
     */
    fun observe(key: SettingKey): Flow<String?> = flow {
        emitAll(
            sharedDatabase { db ->
                db.settingQueries.selectFirstByKey(key.name).asFlow()
            }.mapToOneOrNull(Dispatchers.Default).map {
                it?.value_
            }
        )
    }

    suspend fun upsert(setting: Setting) = sharedDatabase { db ->
        db.settingQueries.upsert(
            key = setting.key.name,
            value_ = setting.value
        )
        keepSetting(setting)
    }
}

/**
 * Keeps [setting] where the DB ends with the app: the web app's is only in memory.
 */
internal expect fun keepSetting(setting: Setting)
