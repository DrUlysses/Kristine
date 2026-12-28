package dr.ulysses.network

import dr.ulysses.Logger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlin.time.Duration.Companion.minutes

/**
 * Tells about a device that asks for approval while Kristine's window isn't [isFocused].
 */
suspend fun showApprovalNotifications(isFocused: Flow<Boolean>) = notifyApprovals(isFocused) { request ->
    runCatching {
        val answer = askOnDesktop(request)
        if (answer.isNotEmpty()) {
            NetworkManager.answerApproval(
                requestId = request.id,
                // Null refuses
                number = answer.toIntOrNull()
            )
        }
    }.onFailure {
        currentCoroutineContext().ensureActive()
        Logger.w(it) {
            "Couldn't show a notification"
        }
    }
}

/**
 * The tapped number or "refuse"; empty when it was closed without an answer.
 */
// shortcut: notify-send, so only on Linux with libnotify 0.8 or newer; use a library once there are other desktops
private suspend fun askOnDesktop(request: ApprovalRequest): String = coroutineScope {
    val process = withContext(Dispatchers.IO) {
        ProcessBuilder(
            listOf(
                "notify-send",
                "--app-name=Kristine",
                "--expire-time=${2.minutes.inWholeMilliseconds}"
            ) + request.numbers.map {
                "--action=$it=$it"
            } + listOf(
                "--action=refuse=Refuse",
                // The other device chose its name, which must not be read as an option
                "--",
                "${request.name} wants to connect",
                "Tap the number it shows. Its address is ${request.address}."
            )
        ).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    }
    val answer = async(Dispatchers.IO) {
        process.inputStream.bufferedReader().readText().trim()
    }
    try {
        answer.await()
    } finally {
        // On this signal it takes the notification away, too
        if (process.isAlive) {
            ProcessBuilder("kill", "-INT", process.pid().toString()).start()
        }
    }
}
