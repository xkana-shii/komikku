package eu.kanade.tachiyomi.ui.base.place

import android.app.Activity
import android.app.Application
import android.os.Bundle
import java.util.concurrent.atomic.AtomicInteger

// KNS -->
/** Whether any screen of the app is open, on screen or in the background. Closing or losing them all makes it false. */
object OpenScreens : Application.ActivityLifecycleCallbacks {

    private val count = AtomicInteger()

    val any: Boolean get() = count.get() > 0

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        count.incrementAndGet()
    }

    override fun onActivityDestroyed(activity: Activity) {
        count.decrementAndGet()
    }

    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
}
// KNS <--
