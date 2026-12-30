package tachiyomi.core.common.preference

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// KNS -->
/**
 * A preference whose writes can be held in memory for a while.
 *
 * Android rewrites the whole settings file for every changed value, so a long job that changes one for each entry keeps
 * the processor and the storage busy. During [deferPreferenceWrites] the newest value is only kept here, where every
 * reader of this object sees it at once, and is saved now and then. At any other time this is a plain preference.
 */
class DeferredPreference<T>(private val delegate: Preference<T>) : Preference<T> {

    private class Held<T>(val value: T)

    private val lock = Any()
    private var deferrals = 0
    private var held: Held<T>? = null
    private val changed = MutableStateFlow(0)

    val isDeferring: Boolean
        get() = synchronized(lock) { deferrals > 0 }

    override fun key(): String = delegate.key()

    override fun get(): T = synchronized(lock) {
        val current = held
        if (current != null) current.value else delegate.get()
    }

    override fun set(value: T) {
        synchronized(lock) {
            if (deferrals > 0) {
                held = Held(value)
                changed.value++
            } else {
                delegate.set(value)
            }
        }
    }

    override fun isSet(): Boolean = synchronized(lock) { held != null || delegate.isSet() }

    override fun delete() {
        synchronized(lock) {
            held = null
            delegate.delete()
            changed.value++
        }
    }

    override fun defaultValue(): T = delegate.defaultValue()

    override fun changes(): Flow<T> = combine(delegate.changes(), changed) { _, _ -> }.map { get() }.conflate()

    override fun stateIn(scope: CoroutineScope): StateFlow<T> = changes().stateIn(scope, SharingStarted.Eagerly, get())

    internal fun begin() {
        synchronized(lock) { deferrals++ }
    }

    internal fun save() {
        synchronized(lock) {
            held?.let { delegate.set(it.value) }
            held = null
        }
    }

    internal fun end() {
        synchronized(lock) {
            deferrals--
            save()
        }
    }
}

/**
 * Runs [block] with the writes of [preferences] held in memory. They are saved every [interval] and when [block] ends,
 * fails or is cancelled, so only the app being killed can lose what changed since the last save.
 */
suspend fun <R> deferPreferenceWrites(
    vararg preferences: DeferredPreference<*>,
    interval: Duration = 30.seconds,
    block: suspend () -> R,
): R {
    preferences.forEach { it.begin() }
    return try {
        coroutineScope {
            val saver = launch {
                while (true) {
                    delay(interval)
                    preferences.forEach { it.save() }
                }
            }
            try {
                block()
            } finally {
                saver.cancel()
            }
        }
    } finally {
        preferences.forEach { it.end() }
    }
}
// KNS <--
