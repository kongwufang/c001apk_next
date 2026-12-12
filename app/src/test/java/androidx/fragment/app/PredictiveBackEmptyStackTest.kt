package androidx.fragment.app

import android.app.Application
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** Exercises the exact OpGenerator seen in formal10014's retraced crash, without swallowing it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class PredictiveBackEmptyStackTest {
    private lateinit var activity: ActivityController<HostActivity>
    private lateinit var manager: FragmentManager

    class HostActivity : FragmentActivity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            setContentView(FrameLayout(this).apply { id = android.R.id.content })
        }
    }

    @Before fun setup() {
        FragmentManager.enablePredictiveBack(true)
        activity = Robolectric.buildActivity(HostActivity::class.java).setup().visible()
        manager = activity.get().supportFragmentManager
    }

    @After fun teardown() {
        activity.pause().stop().destroy()
    }

    @Test fun emptyStackPreparationDoesNotIndexMinusOneOrDisablePredictiveBack() {
        assertEquals(0, manager.backStackEntryCount)
        // The old 1.7.0 PrepareBackStackTransitionState directly indexed size-1 here.
        manager.prepareBackStackTransition()
        manager.execPendingActions(true)
        assertEquals(0, manager.backStackEntryCount)
        assertNull(manager.primaryNavigationFragment)
        assertTrue(FragmentManager.USE_PREDICTIVE_BACK)
    }

    @Test fun queuedPopCanEmptyStackBeforeStaleGesturePreparationRuns() {
        val first = Fragment()
        manager.beginTransaction().add(android.R.id.content, first, "first").commitNow()
        manager.beginTransaction().replace(android.R.id.content, Fragment(), "second")
            .addToBackStack("second").setReorderingAllowed(true).commit()
        manager.execPendingActions(true)
        assertEquals(1, manager.backStackEntryCount)

        // Pending pop removes the last record before predictive preparation is generated.
        manager.popBackStack()
        manager.prepareBackStackTransition()
        manager.execPendingActions(true)
        assertEquals(0, manager.backStackEntryCount)
        assertTrue(first.isAdded)
        assertTrue(FragmentManager.USE_PREDICTIVE_BACK)

        // The no-op must not break subsequent navigation or consume a real normal Back.
        manager.beginTransaction().replace(android.R.id.content, Fragment(), "third")
            .addToBackStack("third").setReorderingAllowed(true).commit()
        manager.execPendingActions(true)
        assertEquals(1, manager.backStackEntryCount)
        assertTrue(manager.popBackStackImmediate())
        assertEquals(0, manager.backStackEntryCount)
        assertTrue(first.isAdded)
    }

    @Test fun repeatedEmptyPreparationsAndNormalBackRemainSafe() {
        repeat(3) { manager.prepareBackStackTransition() }
        manager.execPendingActions(true)
        assertEquals(0, manager.backStackEntryCount)
        activity.get().onBackPressedDispatcher.onBackPressed()
        assertTrue(activity.get().isFinishing)
        assertTrue(FragmentManager.USE_PREDICTIVE_BACK)
    }
}
