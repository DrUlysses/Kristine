import dr.ulysses.entities.LibraryScan
import dr.ulysses.entities.stopUsageData
import dr.ulysses.inject.initKoin
import dr.ulysses.network.NetworkManager
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking

/**
 * The server of the Docker image: what the desktop app does without a display.
 * It doesn't name the window, so GraalVM leaves Compose out of the program.
 */
fun main() {
    stopUsageData()
    initKoin {}
    NetworkManager.start()
    runBlocking {
        LibraryScan.run()
        awaitCancellation()
    }
}
