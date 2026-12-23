// KUN -->
package eu.kanade.tachiyomi.data.download

import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker.Result
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mihon.app.di.AppGraph
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.download.service.DownloadPreferences
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Guards the download worker's lifecycle decisions: a transient network issue retries instead of
 * failing forever, an empty queue is a success, a pending restore retries, and a REPLACE'd old
 * worker cannot stop the newer worker's downloader.
 */
class DownloadWorkerLifecycleTest {

    @Test
    fun `network issue classification allows metered wifi and mobile when wifi-only is off`() {
        DownloadWorkerPolicy.networkIssue(isOnline = false, wifiOnly = true, isWifi = false) shouldBe
            DownloadNetworkIssue.OFFLINE
        DownloadWorkerPolicy.networkIssue(isOnline = true, wifiOnly = true, isWifi = false) shouldBe
            DownloadNetworkIssue.WIFI_ONLY
        // `isWifi` is true for metered Wi-Fi/hotspots too, so wifi-only allows them.
        DownloadWorkerPolicy.networkIssue(isOnline = true, wifiOnly = true, isWifi = true) shouldBe null
        // Mobile data is allowed once wifi-only is toggled off.
        DownloadWorkerPolicy.networkIssue(isOnline = true, wifiOnly = false, isWifi = false) shouldBe null

        // Both network issues retry with WorkManager backoff instead of failing permanently.
        DownloadWorkerPolicy.shouldRetryForNetwork(DownloadNetworkIssue.OFFLINE) shouldBe true
        DownloadWorkerPolicy.shouldRetryForNetwork(DownloadNetworkIssue.WIFI_ONLY) shouldBe true
        DownloadWorkerPolicy.shouldRetryForNetwork(null) shouldBe false
        DownloadWorkerPolicy.shouldRetryDeferredStart(true) shouldBe true
        DownloadWorkerPolicy.shouldRetryDeferredStart(false) shouldBe false
        DownloadWorkerPolicy.shouldRetryRestore(true) shouldBe true
        DownloadWorkerPolicy.shouldRetryRestore(false) shouldBe false
    }

    @Test
    fun `the request network constraint never blocks metered wifi or goes stale on toggle`() {
        // The old UNMETERED mapping blocked metered Wi-Fi/hotspots and left an already enqueued
        // request stuck after wifi-only was toggled off. CONNECTED is identical for either value;
        // the runtime networkIssue check enforces wifi-only and sees a toggle.
        DownloadWorkerPolicy.networkConstraint(wifiOnly = true) shouldBe NetworkType.CONNECTED
        DownloadWorkerPolicy.networkConstraint(wifiOnly = false) shouldBe NetworkType.CONNECTED
        DownloadWorkerPolicy.constraints(wifiOnly = true).requiredNetworkType shouldBe NetworkType.CONNECTED
        DownloadWorkerPolicy.constraints(wifiOnly = false).requiredNetworkType shouldBe NetworkType.CONNECTED

        // Simulate the enqueue -> toggle sequence: constraints do not change, and the runtime
        // decision allows mobile as soon as the preference is off.
        val beforeToggle = DownloadWorkerPolicy.constraints(wifiOnly = true)
        val afterToggle = DownloadWorkerPolicy.constraints(wifiOnly = false)
        beforeToggle shouldBe afterToggle
        DownloadWorkerPolicy.networkIssue(
            isOnline = true,
            wifiOnly = false,
            isWifi = false,
        ) shouldBe null
    }

    @Test
    fun `start enqueues a unique REPLACE request with a CONNECTED constraint for both preferences`() {
        for (wifiOnly in listOf(true, false)) {
            val preferences = DownloadPreferences(InMemoryPreferenceStore())
            preferences.downloadOnlyOverWifi.set(wifiOnly)
            val graph = mockk<AppGraph>()
            every { graph.downloadPreferences } returns preferences

            var tag: String? = null
            var policy: ExistingWorkPolicy? = null
            var request: OneTimeWorkRequest? = null
            DownloadWorker.start(graph) { workTag, workPolicy, workRequest ->
                tag = workTag
                policy = workPolicy
                request = workRequest
            }

            tag shouldBe "Downloader"
            policy shouldBe ExistingWorkPolicy.REPLACE
            val built = request!!
            tag shouldBe "Downloader"
            built.tags shouldContain "Downloader"
            built.workSpec.constraints.requiredNetworkType shouldBe NetworkType.CONNECTED
        }
    }

    @Test
    fun `an unstarted empty run is nothing to do while an already running downloader is monitored`() {
        // Both false: start() awaited the restore and found no queued downloads — success, not failure.
        DownloadWorkerPolicy.shouldMonitorAfterStart(started = false, isRunning = false) shouldBe false
        // A REPLACE'd worker can find the previous downloader still running and must monitor it.
        DownloadWorkerPolicy.shouldMonitorAfterStart(started = false, isRunning = true) shouldBe true
        DownloadWorkerPolicy.shouldMonitorAfterStart(started = true, isRunning = false) shouldBe true
        DownloadWorkerPolicy.shouldMonitorAfterStart(started = true, isRunning = true) shouldBe true
    }

    @Test
    fun `network issue stops and warns once before a start and retries`() = runBlocking<Unit> {
        val runtime = FakeRuntime().apply {
            issues.add(DownloadNetworkIssue.WIFI_ONLY)
            message = { "wifi-only" }
        }
        val result = DownloadWorkerRunner.run(runtime, DownloadWorkerOwnership())

        result shouldBe Result.retry()
        runtime.events shouldContainExactly listOf("network", "stop:wifi-only")
        runtime.neverStarted shouldBe true
        runtime.stops shouldBe listOf("wifi-only")
    }

    @Test
    fun `an empty queue with no pending restore succeeds without starting a downloader`() = runBlocking<Unit> {
        val runtime = FakeRuntime().apply { startResult = false }
        val result = DownloadWorkerRunner.run(runtime, DownloadWorkerOwnership())

        result shouldBe Result.success()
        runtime.events shouldContainExactly listOf("network", "start")
        runtime.stops shouldBe emptyList()
    }

    @Test
    fun `a pending restore makes an otherwise empty start retry instead of succeeding`() = runBlocking<Unit> {
        val runtime = FakeRuntime().apply {
            startResult = false
            isRestorePending = true
        }
        val result = DownloadWorkerRunner.run(runtime, DownloadWorkerOwnership())

        result shouldBe Result.retry()
        runtime.events shouldContainExactly listOf("network", "start")
        runtime.stops shouldBe emptyList()
    }

    @Test
    fun `monitoring starts foreground after start and a later network loss retries and stops`() =
        runBlocking<Unit> {
            val runtime = FakeRuntime().apply {
                startResult = true
                onStart = { isRunning = true }
                issue = { if ("foreground" in events) DownloadNetworkIssue.OFFLINE else null }
                message = { "no network" }
            }
            val result = DownloadWorkerRunner.run(runtime, DownloadWorkerOwnership(), 1.milliseconds)

            result shouldBe Result.retry()
            runtime.events shouldContainExactly
                listOf("network", "start", "foreground", "network", "stop:no network")
            runtime.stops shouldBe listOf("no network")
            runtime.isRunning shouldBe false
        }

    @Test
    fun `a deferred start retries with backoff instead of silently succeeding`() = runBlocking<Unit> {
        val runtime = FakeRuntime().apply {
            startResult = true
            isStartDeferred = true
            isRunning = false
        }
        val result = DownloadWorkerRunner.run(runtime, DownloadWorkerOwnership(), 1.milliseconds)

        result shouldBe Result.retry()
        runtime.events shouldContainExactly listOf("network", "start", "foreground")
        runtime.stops shouldBe emptyList()
    }

    @Test
    fun `a finished run that leaves a pending restore retries`() = runBlocking<Unit> {
        val runtime = FakeRuntime().apply {
            startResult = true
            isRunning = true
            isRestorePending = true
            issue = {
                if ("foreground" in events) {
                    isRunning = false
                    null
                } else {
                    null
                }
            }
        }
        val result = DownloadWorkerRunner.run(runtime, DownloadWorkerOwnership(), 1.milliseconds)

        result shouldBe Result.retry()
        runtime.events shouldContainExactly listOf("network", "start", "foreground", "network")
        runtime.stops shouldBe emptyList()
    }

    @Test
    fun `a canceled running worker stops the downloader in finally`() = runBlocking<Unit> {
        val runtime = FakeRuntime().apply {
            startResult = true
            onStart = { isRunning = true }
        }
        val ownership = DownloadWorkerOwnership()
        val job = launch {
            DownloadWorkerRunner.run(runtime, ownership, 10.milliseconds)
        }
        withTimeout(2_000) {
            while ("foreground" !in runtime.events) delay(5)
        }
        runtime.isStopped = true
        job.cancelAndJoin()

        runtime.stops shouldBe listOf<String?>(null)
        runtime.events.last() shouldBe "stop:null"
    }

    @Test
    fun `a canceled old worker does not stop a downloader another worker owns`() = runBlocking<Unit> {
        // The REPLACE race: new worker claimed ownership, old worker's finally runs with isStopped.
        val ownership = DownloadWorkerOwnership()
        val old = ownership.claim()
        val new = ownership.claim()
        var oldStopped = false
        ownership.finish(old) { oldStopped = true }
        oldStopped shouldBe false
        ownership.isOwner(new) shouldBe true

        // Still the owner: a network watchdog stop must run while the downloader is running.
        var networkStopped = false
        ownership.finish(new) {
            if (DownloadWorkerPolicy.shouldStopOnFinish(
                    isRunning = true,
                    networkIssue = DownloadNetworkIssue.OFFLINE,
                    isStopped = false,
                )
            ) {
                networkStopped = true
            }
        }
        networkStopped shouldBe true
        ownership.isOwner(new) shouldBe false
    }

    @Test
    fun `stop on finish only stops a running downloader, as before`() {
        DownloadWorkerPolicy.shouldStopOnFinish(
            isRunning = true,
            networkIssue = DownloadNetworkIssue.OFFLINE,
            isStopped = false,
        ) shouldBe true
        DownloadWorkerPolicy.shouldStopOnFinish(
            isRunning = true,
            networkIssue = DownloadNetworkIssue.WIFI_ONLY,
            isStopped = false,
        ) shouldBe true
        DownloadWorkerPolicy.shouldStopOnFinish(
            isRunning = true,
            networkIssue = null,
            isStopped = true,
        ) shouldBe true
        // The old `isRunning &&` guard: a non-running downloader must not be stopped from finally.
        DownloadWorkerPolicy.shouldStopOnFinish(
            isRunning = false,
            networkIssue = DownloadNetworkIssue.OFFLINE,
            isStopped = false,
        ) shouldBe false
        DownloadWorkerPolicy.shouldStopOnFinish(
            isRunning = false,
            networkIssue = DownloadNetworkIssue.WIFI_ONLY,
            isStopped = false,
        ) shouldBe false
        // Paused/stopped by the user is not an error stop and must not stop a newer run.
        DownloadWorkerPolicy.shouldStopOnFinish(
            isRunning = false,
            networkIssue = null,
            isStopped = true,
        ) shouldBe false
        DownloadWorkerPolicy.shouldStopOnFinish(
            isRunning = true,
            networkIssue = null,
            isStopped = false,
        ) shouldBe false
    }

    @Test
    fun `ownership belongs only to the newest worker and an old finish cannot clear it`() =
        runBlocking<Unit> {
            val ownership = DownloadWorkerOwnership()

            val old = ownership.claim()
            ownership.isOwner(old) shouldBe true
            val new = ownership.claim()

            // New claim takes over; old worker's finally must be a no-op.
            ownership.isOwner(old) shouldBe false
            ownership.isOwner(new) shouldBe true
            var oldRan = false
            ownership.finish(old) { oldRan = true }
            oldRan shouldBe false
            ownership.isOwner(new) shouldBe true
            var newRan = false
            ownership.finish(new) { newRan = true }
            newRan shouldBe true
            ownership.isOwner(new) shouldBe false
        }

    private class FakeRuntime : DownloadWorkerRuntime {
        val events = mutableListOf<String>()
        val stops = mutableListOf<String?>()
        val issues = ArrayDeque<DownloadNetworkIssue?>()
        var issue: (() -> DownloadNetworkIssue?)? = null
        var message: (DownloadNetworkIssue) -> String = { "issue:$it" }
        var startResult: Boolean = false
        var onStart: () -> Unit = {}
        var neverStarted: Boolean = true
        override var isRunning: Boolean = false
        override var isStartDeferred: Boolean = false
        override var isRestorePending: Boolean = false
        override var isStopped: Boolean = false

        override suspend fun networkIssue(): DownloadNetworkIssue? {
            events += "network"
            return issue?.invoke() ?: issues.removeFirstOrNull()
        }

        override fun networkIssueMessage(issue: DownloadNetworkIssue): String = message(issue)

        override suspend fun downloaderStart(): Boolean {
            events += "start"
            neverStarted = false
            onStart()
            return startResult
        }

        override suspend fun downloaderStop(reason: String?) {
            events += "stop:${reason ?: "null"}"
            stops += reason
            isRunning = false
        }

        override suspend fun setForeground() {
            events += "foreground"
        }
    }
}
// KUN <--
