// KNS -->
package eu.kanade.tachiyomi.extension

import eu.kanade.domain.base.BasePreferences.ExtensionInstaller
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.InstallStep
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ClaimExtensionUpdatesTest {

    private fun extension(name: String, shared: Boolean = true) = mockk<Extension.Installed> {
        every { pkgName } returns name
        every { isShared } returns shared
    }

    @Test
    fun `only shared extensions this app can't update silently are reinstalled`() {
        val extensions = listOf(extension("owned"), extension("foreign"), extension("private", shared = false))

        assertEquals(listOf("foreign"), extensions.askingBeforeUpdate { it == "owned" }.map { it.pkgName })
    }

    @Test
    fun `only the session and shizuku installers record this app`() {
        assertEquals(
            setOf(ExtensionInstaller.PACKAGEINSTALLER, ExtensionInstaller.SHIZUKU),
            ExtensionInstaller.entries.filter { it.recordsThisAppAsInstaller }.toSet(),
        )
    }

    @Test
    fun `a failed or already running install doesn't stop the others`() = runTest {
        val reinstalled = mutableListOf<String>()
        val cancelled = mutableListOf<String>()

        reinstallUntilDeclined(
            pkgNames = listOf("failing", "running", "fine"),
            reinstall = {
                reinstalled += it
                when (it) {
                    "failing" -> flowOf(InstallStep.Pending, InstallStep.Error)
                    "running" -> emptyFlow()
                    else -> flowOf(InstallStep.Pending, InstallStep.Installed)
                }
            },
            cancel = { cancelled += it },
        )

        assertEquals(listOf("failing", "running", "fine"), reinstalled)
        assertEquals(emptyList<String>(), cancelled)
    }

    @Test
    fun `declining one confirmation cancels the ones still waiting`() = runTest {
        val steps = listOf("a", "b", "c").associateWith { MutableStateFlow<InstallStep>(InstallStep.Installing) }
        val cancelled = mutableListOf<String>()

        steps.getValue("a").value = InstallStep.Idle
        reinstallUntilDeclined(
            pkgNames = steps.keys.toList().reversed(),
            reinstall = { steps.getValue(it) },
            cancel = {
                cancelled += it
                steps.getValue(it).value = InstallStep.Idle
            },
        )

        assertEquals(listOf("c", "b"), cancelled)
    }
}
// KNS <--
