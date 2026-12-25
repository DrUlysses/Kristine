package dr.ulysses.database

import app.cash.sqldelight.async.coroutines.awaitCreate
import app.cash.sqldelight.async.coroutines.awaitMigrate
import app.cash.sqldelight.async.coroutines.awaitQuery
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.worker.WebWorkerDriver
import dr.ulysses.entities.MusicFolder
import dr.ulysses.entities.keptSettings
import org.w3c.dom.Worker

// Queries go to the worker one by one and share its transaction
internal actual val hasOneConnection = true

actual class DriverFactory {
    // The worker keeps the DB in the browser's storage; where it can't, every page load starts with an empty one
    actual suspend fun createDriver(name: String): SqlDriver = WebWorkerDriver(jsWorker()).also { driver ->
        driver.run("PRAGMA foreign_keys = ON")
        val version = driver.awaitQuery(
            identifier = null,
            sql = "PRAGMA user_version",
            mapper = {
                it.next()
                it.getLong(0)
            },
            parameters = 0
        ) ?: 0
        if (version == 0L) {
            Database.Schema.awaitCreate(driver)
        } else {
            Database.Schema.awaitMigrate(
                driver = driver,
                oldVersion = version,
                newVersion = Database.Schema.version
            )
        }
        driver.run("PRAGMA user_version = ${Database.Schema.version}")
        // A database in memory has no file
        val file = driver.awaitQuery(
            identifier = null,
            sql = "SELECT file FROM pragma_database_list WHERE name = 'main'",
            mapper = {
                it.next()
                it.getString(0)
            },
            parameters = 0
        )
        MusicFolder.onDatabaseOpened(
            isKept = !file.isNullOrEmpty()
        )
        val settings = Database(driver).settingQueries
        keptSettings().forEach {
            settings.upsert(
                key = it.key.name,
                value_ = it.value
            )
        }
    }
}

private suspend fun SqlDriver.run(sql: String) = execute(
    identifier = null,
    sql = sql,
    parameters = 0
).await()

// The worker's file is in :webApp's resources, next to the compiled code
private fun jsWorker(): Worker =
    js("""new Worker(new URL("./database.worker.mjs", import.meta.url), { type: "module" })""")
