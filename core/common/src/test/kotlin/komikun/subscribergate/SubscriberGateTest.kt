package komikun.subscribergate

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingCommand
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.core.common.util.lang.SubscriberGate
import tachiyomi.core.common.util.lang.pausedWhileUnsubscribed
import kotlin.time.Duration.Companion.seconds

class SubscriberGateTest {

    @Test
    fun `whileSubscribed starts on the first subscriber and stops only after the timeout`() = runTest {
        val gate = SubscriberGate()
        val count = MutableStateFlow(0)
        val commands = mutableListOf<SharingCommand>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            gate.whileSubscribed(5.seconds).command(count).collect { commands += it }
        }
        runCurrent()

        // Nobody is subscribed yet: the gate is closed and no START has been sent.
        commands shouldContainExactly emptyList()

        count.value = 1
        runCurrent()
        commands shouldContainExactly listOf(SharingCommand.START)

        // Losing the subscriber waits out the timeout before stopping.
        count.value = 0
        runCurrent()
        advanceTimeBy(4.seconds)
        runCurrent()
        commands shouldContainExactly listOf(SharingCommand.START)

        advanceTimeBy(1.seconds)
        runCurrent()
        commands shouldContainExactly listOf(SharingCommand.START, SharingCommand.STOP)
        job.cancel()
    }

    @Test
    fun `resubscribing before the timeout cancels the pending stop`() = runTest {
        val gate = SubscriberGate()
        val count = MutableStateFlow(1)
        val commands = mutableListOf<SharingCommand>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            gate.whileSubscribed(5.seconds).command(count).collect { commands += it }
        }
        runCurrent()
        commands shouldContainExactly listOf(SharingCommand.START)

        count.value = 0
        runCurrent()
        advanceTimeBy(4.seconds)
        runCurrent()

        count.value = 1
        runCurrent()
        advanceTimeBy(10.seconds)
        runCurrent()

        commands shouldContainExactly listOf(SharingCommand.START)
        job.cancel()
    }

    @Test
    fun `stateIn stops its upstream after the timeout, keeps the replay value, and restarts when resubscribed`() = runTest {
        val gate = SubscriberGate()
        var starts = 0
        var stops = 0
        val upstream = flow {
            starts++
            try {
                emit(starts)
                awaitCancellation()
            } finally {
                stops++
            }
        }
        val shared = upstream.stateIn(backgroundScope + gate, gate.whileSubscribed(5.seconds), 0)
        val values = mutableListOf<Int>()

        val first = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            shared.collect { values += it }
        }
        runCurrent()
        starts shouldBe 1
        shared.value shouldBe 1
        values shouldContainExactly listOf(0, 1)

        first.cancel()
        runCurrent()
        advanceTimeBy(4.seconds)
        runCurrent()
        stops shouldBe 0

        advanceTimeBy(1.seconds)
        runCurrent()
        stops shouldBe 1
        // STOP kept the last value instead of resetting the replay cache to the initial 0.
        shared.value shouldBe 1

        val second = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            shared.collect { values += it }
        }
        runCurrent()
        starts shouldBe 2
        shared.value shouldBe 2
        values shouldContainExactly listOf(0, 1, 1, 2)
        second.cancel()
    }

    @Test
    fun `pausedWhileUnsubscribed holds updates while closed and resumes with the latest when reopened`() = runTest {
        val gate = SubscriberGate()
        val count = MutableStateFlow(1)
        val commands = mutableListOf<SharingCommand>()
        val commandJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            gate.whileSubscribed(5.seconds).command(count).collect { commands += it }
        }
        val source = MutableStateFlow(1)
        val seen = mutableListOf<Int>()
        val dataJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler) + gate) {
            source.pausedWhileUnsubscribed().collect { seen += it }
        }
        runCurrent()
        commands shouldContainExactly listOf(SharingCommand.START)
        seen shouldContainExactly listOf(1)

        count.value = 0
        runCurrent()
        advanceTimeBy(5.seconds)
        runCurrent()
        commands shouldContainExactly listOf(SharingCommand.START, SharingCommand.STOP)

        source.value = 3
        runCurrent()
        seen shouldContainExactly listOf(1)

        count.value = 1
        runCurrent()
        commands shouldContainExactly listOf(SharingCommand.START, SharingCommand.STOP, SharingCommand.START)
        seen shouldContainExactly listOf(1, 3)

        commandJob.cancel()
        dataJob.cancel()
    }

    @Test
    fun `two-gate library pattern stops the inner upstream after the outer 5s and resumes with new data`() = runTest {
        val gate = SubscriberGate()
        var starts = 0
        var stops = 0
        val source = MutableStateFlow(0)
        val inner = flow {
            starts++
            try {
                emitAll(source)
            } finally {
                stops++
            }
        }.stateIn(backgroundScope + gate, gate.whileSubscribed(0.seconds), null)
        val outer = inner
            .map { it?.let { value -> "data-$value" } ?: "init" }
            .stateIn(backgroundScope + gate, gate.whileSubscribed(5.seconds), "init")
        runCurrent()
        // Nothing runs until the screen subscribes.
        starts shouldBe 0
        outer.value shouldBe "init"

        val values = mutableListOf<String>()
        val first = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            outer.collect { values += it }
        }
        runCurrent()
        starts shouldBe 1
        outer.value shouldBe "data-0"
        values shouldContainExactly listOf("init", "data-0")

        source.value = 1
        runCurrent()
        outer.value shouldBe "data-1"
        values shouldContainExactly listOf("init", "data-0", "data-1")

        // Hidden: the outer 5s state gate keeps both alive during the grace period.
        first.cancel()
        runCurrent()
        advanceTimeBy(4.seconds)
        runCurrent()
        starts shouldBe 1
        stops shouldBe 0

        // The outer gate stops at 5s and the shared inner 0s gate stops immediately, not after
        // another timeout; the outer replay value is kept for an instant tab return.
        advanceTimeBy(1.seconds)
        runCurrent()
        starts shouldBe 1
        stops shouldBe 1
        outer.value shouldBe "data-1"

        // Changes while hidden are not collected, and returning restarts the upstream with the
        // latest data.
        source.value = 2
        runCurrent()
        stops shouldBe 1
        val second = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            outer.collect { values += it }
        }
        runCurrent()
        starts shouldBe 2
        outer.value shouldBe "data-2"
        values shouldContainExactly listOf("init", "data-0", "data-1", "data-1", "data-2")
        second.cancel()
    }

    @Test
    fun `a shared gate stays open while any of its stateIns still has subscribers`() = runTest {
        val gate = SubscriberGate()
        var startsA = 0
        var stopsA = 0
        var startsB = 0
        var stopsB = 0
        val upstreamA = flow {
            startsA++
            try {
                emit("a")
                awaitCancellation()
            } finally {
                stopsA++
            }
        }
        val upstreamB = flow {
            startsB++
            try {
                emit("b")
                awaitCancellation()
            } finally {
                stopsB++
            }
        }
        val sharedA = upstreamA.stateIn(backgroundScope + gate, gate.whileSubscribed(5.seconds), "init")
        val sharedB = upstreamB.stateIn(backgroundScope + gate, gate.whileSubscribed(5.seconds), "init")

        val source = MutableStateFlow(1)
        val seen = mutableListOf<Int>()
        val dataJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler) + gate) {
            source.pausedWhileUnsubscribed().collect { seen += it }
        }
        val subscriberA = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sharedA.collect {}
        }
        val subscriberB = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sharedB.collect {}
        }
        runCurrent()
        startsA shouldBe 1
        startsB shouldBe 1
        seen shouldContainExactly listOf(1)

        // A's subscriber leaves and its timeout elapses while B still has a subscriber.
        subscriberA.cancel()
        runCurrent()
        advanceTimeBy(5.seconds)
        runCurrent()
        stopsA shouldBe 1
        stopsB shouldBe 0

        // The gate must still be open because B's command is active.
        source.value = 2
        runCurrent()
        seen shouldContainExactly listOf(1, 2)

        // B's subscriber also leaves: the timeout closes the gate and pauses updates.
        subscriberB.cancel()
        runCurrent()
        advanceTimeBy(5.seconds)
        runCurrent()
        stopsB shouldBe 1
        source.value = 3
        runCurrent()
        seen shouldContainExactly listOf(1, 2)

        // Reopening resumes with the latest value.
        val subscriberB2 = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            sharedB.collect {}
        }
        runCurrent()
        startsB shouldBe 2
        seen shouldContainExactly listOf(1, 2, 3)

        dataJob.cancel()
        subscriberB2.cancel()
    }
}
