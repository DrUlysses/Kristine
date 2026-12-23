package dr.ulysses.database

import app.cash.sqldelight.async.coroutines.awaitCreate
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.worker.WebWorkerDriver
import dr.ulysses.entities.keptSettings
import org.w3c.dom.Worker

actual class DriverFactory {
    // sql.js keeps the DB in memory: every page load creates the schema and puts the kept settings back
    actual suspend fun createDriver(name: String): SqlDriver = WebWorkerDriver(jsWorker()).also { driver ->
        driver.execute(
            identifier = null,
            sql = "PRAGMA foreign_keys = ON",
            parameters = 0
        ).await()
        Database.Schema.awaitCreate(driver)
        val settings = Database(driver).settingQueries
        keptSettings().forEach {
            settings.upsert(
                key = it.key.name,
                value_ = it.value
            )
        }
    }
}

fun jsWorker(): Worker =
    js("""new Worker(new URL("@cashapp/sqldelight-sqljs-worker/sqljs.worker.js", import.meta.url))""")
