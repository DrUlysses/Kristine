package dr.ulysses.network

import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Runs [notify] for each device that asks for approval, and cancels it once the device was answered or left. Not while
 * the app [isInUse], as its dialog asks then.
 */
suspend fun notifyApprovals(
    isInUse: Flow<Boolean>,
    notify: suspend (ApprovalRequest) -> Unit,
) = coroutineScope {
    val shown = mutableMapOf<String, Job>()
    combine(
        NetworkManager.openApprovals,
        isInUse
    ) { requests, inUse ->
        if (inUse) {
            emptyList()
        } else {
            requests
        }
    }.collect { requests ->
        val ids = requests.map {
            it.id
        }
        (shown.keys - ids.toSet()).forEach {
            shown.remove(it)?.cancel()
        }
        requests.forEach { request ->
            if (request.id !in shown) {
                shown[request.id] = launch {
                    notify(request)
                }
            }
        }
    }
}
