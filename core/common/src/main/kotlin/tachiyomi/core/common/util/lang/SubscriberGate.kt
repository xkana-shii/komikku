package tachiyomi.core.common.util.lang

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingCommand
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration

/**
 * Holds a view model's flows back while its screen is hidden. `whileSubscribed` emits START while a flow is
 * subscribed and, after its timeout, emits STOP once it is unsubscribed: STOP keeps the replay cache, so returning
 * shows the last state while fresh queries restart. Flows that opt into `pausedWhileUnsubscribed` hold back database
 * and other frequent updates while the gate is closed until the screen is visible again; flows collected without a
 * gate in their context are unaffected.
 *
 * A gate shared by several `stateIn`/`whileSubscribed` commands stays open while **any** of them is
 * active: each command holds its own subscription to the gate, and the gate closes only after the
 * last active command has timed out and stopped. It reopens before the next START is delivered, so
 * paused flows resume with the latest value.
 */
class SubscriberGate : AbstractCoroutineContextElement(SubscriberGate) {

    companion object Key : CoroutineContext.Key<SubscriberGate>

    // KUN -->
    /** Number of sharing commands currently holding the gate open. */
    private val activeCommands = MutableStateFlow(0)

    fun whileSubscribed(stopTimeout: Duration): SharingStarted = object : SharingStarted {
        override fun command(subscriptionCount: StateFlow<Int>): Flow<SharingCommand> = flow {
            var active = false
            fun setActive(value: Boolean) {
                if (active != value) {
                    active = value
                    activeCommands.update { count -> (count + if (value) 1 else -1).coerceAtLeast(0) }
                }
            }
            try {
                emitAll(
                    subscriptionCount
                        .transformLatest { count ->
                            if (count > 0) {
                                // Open the gate before START reaches the sharing coroutine so a flow waiting on it
                                // cannot stall when the upstream is (re)started.
                                setActive(true)
                                emit(SharingCommand.START)
                            } else {
                                // Hold the gate open for the timeout so a quick return to the screen stays
                                // subscribed. A new subscriber cancels this block (and the pending STOP) through
                                // transformLatest.
                                delay(stopTimeout)
                                setActive(false)
                                // STOP keeps the replay cache; only STOP_AND_RESET_REPLAY_CACHE would drop it.
                                emit(SharingCommand.STOP)
                            }
                        }
                        // The initial subscription count is 0, so the first STOP above is not a real stop.
                        .dropWhile { it != SharingCommand.START }
                        .distinctUntilChanged(),
                )
            } finally {
                // A sharing coroutine cancelled while active must release its hold on the gate.
                setActive(false)
            }
        }
    }
    // KUN <--

    internal suspend fun awaitOpen() {
        activeCommands.first { it > 0 }
    }
}

fun <T> Flow<T>.pausedWhileUnsubscribed(): Flow<T> = flow {
    val gate = currentCoroutineContext()[SubscriberGate]
    if (gate == null) {
        emitAll(this@pausedWhileUnsubscribed)
    } else {
        this@pausedWhileUnsubscribed.conflate().collect {
            gate.awaitOpen()
            emit(it)
        }
    }
}
