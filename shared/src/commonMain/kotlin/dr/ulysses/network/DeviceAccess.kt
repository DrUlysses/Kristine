package dr.ulysses.network

import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import dr.ulysses.Logger
import dr.ulysses.database.Approved_device
import dr.ulysses.database.SharedDatabase
import io.ktor.util.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.uuid.Uuid

/**
 * Which devices may use this device's server. A new one shows a number, and an approved one picks it out of three;
 * without an approved one at hand, a code from the server's log does it.
 */
object DeviceAccess : KoinComponent {
    private const val MAX_REQUESTS = 20
    private const val MAX_REQUESTS_PER_ADDRESS = 3
    private const val MAX_CODE_TRIES = 5
    private const val MAX_NAME_LENGTH = 40
    private val ANSWER_TIME = 2.minutes

    // Finding the server's log takes a while
    internal val CODE_TIME = 10.minutes
    private val REFUSED_TIME = 5.minutes

    // For all devices together: trying every code would take months
    private val WRONG_CODE_PAUSE = 10.seconds

    private val sharedDatabase: SharedDatabase by inject()
    private val waiting = MutableStateFlow(emptyList<Waiting>())
    private val approvers = MutableStateFlow(0)
    private val refusedAt = MutableStateFlow(emptyMap<String, TimeMark>())
    private val codeTries = Mutex()

    val requests: Flow<List<ApprovalRequest>> = waiting.map { list ->
        list.map {
            it.request
        }
    }

    val devices: Flow<List<ApprovedDevice>> = flow {
        emitAll(
            sharedDatabase { db ->
                db.approvedDeviceQueries.selectAll().asFlow()
            }.mapToList(Dispatchers.Default).map { rows ->
                rows.map {
                    it.toDevice()
                }
            }
        )
    }

    /**
     * A device asking to be let in; [result] is null when nobody answered.
     */
    private class Waiting(
        val request: ApprovalRequest,
        val number: Int,
        val result: CompletableDeferred<Boolean?>,
    )

    /**
     * The approved device that [key] was given to.
     */
    suspend fun deviceOf(key: String): ApprovedDevice? {
        val id = idOf(key)
        return sharedDatabase { db ->
            db.approvedDeviceQueries.selectById(id).awaitAsOneOrNull()
        }?.toDevice()
    }

    /**
     * Takes the device's approval back; its open connections end.
     */
    suspend fun remove(id: String) {
        sharedDatabase { db ->
            db.approvedDeviceQueries.delete(id)
        }
        Logger.i {
            "Removed an approved device"
        }
    }

    /**
     * While [block] runs, somebody can answer requests: an approved device is connected, or this one's screen is on.
     */
    suspend fun asApprover(block: suspend () -> Unit) {
        approvers.update {
            it + 1
        }
        try {
            block()
        } finally {
            approvers.update {
                it - 1
            }
        }
    }

    /**
     * An approved device picked [number] for the request, or refused it with null.
     */
    fun answer(
        requestId: String,
        number: Int?,
    ) {
        val answered = waiting.value.find {
            it.request.id == requestId
        } ?: return
        if (number != null) {
            answered.result.complete(number == answered.number)
            return
        }
        // Somebody unwanted could ask again and again
        refusedAt.update { refused ->
            refused.filterValues {
                it.elapsedNow() < REFUSED_TIME
            } + (answered.request.address to TimeSource.Monotonic.markNow())
        }
        waiting.value.filter {
            it.request.address == answered.request.address
        }.forEach {
            it.result.complete(false)
        }
    }

    /**
     * Lets a new device in or not, talking to it with [send] and [receive], which gives null once it left.
     */
    suspend fun pair(
        deviceName: String,
        address: String,
        send: suspend (PairUpdate) -> Unit,
        receive: suspend () -> PairCommand?,
    ) {
        // Another device shows the name and the log has it: no line breaks or other tricks
        val name = deviceName.filter {
            it.isLetterOrDigit() || it in " .,-_()'+"
        }.trim().take(MAX_NAME_LENGTH).ifEmpty {
            "Unnamed device"
        }
        val numbers = (10..99).shuffled(SecureRandom).take(3)
        val new = Waiting(
            request = ApprovalRequest(
                id = Uuid.random().toHexString(),
                name = name,
                address = address,
                numbers = numbers.sorted()
            ),
            number = numbers.first(),
            result = CompletableDeferred()
        )
        val isRefused = refusedAt.value[address]?.let {
            it.elapsedNow() < REFUSED_TIME
        } == true
        val isAccepted = !isRefused && waiting.updateAndGet { list ->
            val isFull = list.size >= MAX_REQUESTS || list.count {
                it.request.address == address
            } >= MAX_REQUESTS_PER_ADDRESS
            if (isFull) {
                list
            } else {
                list + new
            }
        }.contains(new)
        if (!isAccepted) {
            send(PairRefused("The server takes no requests from this device right now. Try again in a few minutes"))
            return
        }
        val approved = try {
            Logger.i {
                "$name at $address asks for approval"
            }
            waitForApproval(
                waiting = new,
                send = send,
                receive = receive
            )
        } finally {
            waiting.update {
                it - new
            }
        }
        Logger.i {
            when (approved) {
                true -> "$name at $address was approved"
                false -> "$name at $address was refused"
                null -> "$name at $address got no answer"
            }
        }
        send(
            when (approved) {
                true -> PairApproved(approve(name))
                false -> PairRefused("It wasn't approved")
                null -> PairRefused("Nobody approved it in time")
            }
        )
    }

    private suspend fun waitForApproval(
        waiting: Waiting,
        send: suspend (PairUpdate) -> Unit,
        receive: suspend () -> PairCommand?,
    ): Boolean? = coroutineScope {
        val result = waiting.result
        val hasApprover = approvers.value > 0
        var code: String? = null
        send(
            PairChallenge(
                number = waiting.number,
                hasApprover = hasApprover
            )
        )
        val commands = launch {
            var tries = 0
            while (true) {
                when (val command = receive()) {
                    AskForCodeCommand -> if (code == null) {
                        val new = SecureRandom.nextInt(1_000_000).toString().padStart(
                            length = 6,
                            padChar = '0'
                        )
                        code = new
                        Logger.i {
                            "Code to approve ${waiting.request.name} at ${waiting.request.address}: $new"
                        }
                    }

                    is EnterCodeCommand -> if (isRight(entered = command.code, code = code)) {
                        result.complete(true)
                    } else if (++tries >= MAX_CODE_TRIES) {
                        result.complete(false)
                    } else {
                        send(WrongCodeUpdate)
                    }

                    is PairHello -> Unit
                    null -> break
                }
            }
            // It left
            result.complete(null)
        }
        val timeout = launch {
            delay(ANSWER_TIME)
            if (code != null) {
                delay(CODE_TIME - ANSWER_TIME)
            }
            result.complete(null)
        }
        result.await().also {
            commands.cancel()
            timeout.cancel()
        }
    }

    // One at a time, and a wrong one holds up the next
    private suspend fun isRight(
        entered: String,
        code: String?,
    ): Boolean = codeTries.withLock {
        val isRight = code != null && entered.filter(Char::isDigit) == code
        if (!isRight) {
            delay(WRONG_CODE_PAUSE)
        }
        isRight
    }

    /**
     * Makes the new device's key; only its hash stays here.
     */
    private suspend fun approve(name: String): String {
        val key = Uuid.random().toHexString() + Uuid.random().toHexString()
        val id = idOf(key)
        sharedDatabase { db ->
            db.approvedDeviceQueries.insert(
                id = id,
                name = name,
                approved_at = Clock.System.now().toEpochMilliseconds()
            )
        }
        return key
    }

    private suspend fun idOf(key: String): String = Digest("SHA-256").run {
        plusAssign(key.encodeToByteArray())
        build().toHexString()
    }

    // Kotlin's own Random can be predicted; a random Uuid can't
    private object SecureRandom : Random() {
        override fun nextBits(bitCount: Int): Int = if (bitCount == 0) {
            0
        } else {
            Uuid.random().toLongs { _, low ->
                low.toInt()
            } ushr (32 - bitCount)
        }
    }

    private fun Approved_device.toDevice() = ApprovedDevice(
        id = id,
        name = name,
        approvedAt = approved_at
    )
}
