package dev.glassworks

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.os.Looper
import dev.glassworks.testing.RepoFiles
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The app's restart reopens it from an activity on screen in a process of its own (#1926): a generic app that isn't
 * the Home app had its alarm's start blocked by Android 10+, and closed when setup set Home Assistant's address.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RestartActivityTest {
    private val app = RuntimeEnvironment.getApplication()
    private var exits = 0

    @Before fun noExit() { RestartActivity.exit = { exits++ } }
    @After fun restoreExit() { RestartActivity.exit = { kotlin.system.exitProcess(0) } }

    /** No process left to wait for (pid 0): it starts the app's activity at once, on a clean task, and ends. */
    @Test fun itReopensTheAppsActivityOnACleanTaskAndEnds() {
        val main = "dev.glassworks.MainActivity"
        val controller = Robolectric.buildActivity(
            RestartActivity::class.java,
            RestartActivity.intent(app, main, pid = 0, orientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE),
        ).create()
        shadowOf(Looper.getMainLooper()).idle()
        val activity = controller.get()

        val started = shadowOf(activity).nextStartedActivity
        assertEquals(main, started.component?.className)
        assertEquals(app.packageName, started.component?.packageName)
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        assertEquals(flags, started.flags and flags)
        assertTrue(activity.isFinishing)
        assertEquals(1, exits)
        // The way the app stood: no turn on a frame held to one orientation.
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, activity.requestedOrientation)
    }

    /** Brought back by Android with no restart to finish (no activity named, or a saved state): it only ends. */
    @Test fun withoutARestartToFinishItStartsNothing() {
        val bare = Robolectric.buildActivity(RestartActivity::class.java, Intent(app, RestartActivity::class.java)).create().get()
        assertNull(shadowOf(bare).nextStartedActivity)
        assertTrue(bare.isFinishing)

        val again = Robolectric.buildActivity(RestartActivity::class.java, RestartActivity.intent(app, "x.Main", 0, -1))
            .create(Bundle()).get()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(shadowOf(again).nextStartedActivity)
        assertEquals(2, exits)
    }

    /** The app's side: the activity on screen starts it with this process's pid, and says so. */
    @Test fun startNamesTheActivityAndThisProcess() {
        val from = Robolectric.buildActivity(Activity::class.java).setup().get()
        assertTrue(RestartActivity.start(from, Activity::class.java))
        val sent = shadowOf(from).nextStartedActivity
        assertEquals(RestartActivity::class.java.name, sent.component?.className)
        assertEquals(Activity::class.java.name, sent.getStringExtra(RestartActivity.EXTRA_ACTIVITY))
        assertEquals(android.os.Process.myPid(), sent.getIntExtra(RestartActivity.EXTRA_PID, 0))
    }

    /** Every app gets it from the core's manifest: in its own process (it outlives the app's), and only the app starts it. */
    @Test fun theCoresManifestDeclaresItInItsOwnProcessUnexported() {
        val manifest = RepoFiles.file("core/src/main/AndroidManifest.xml").readText()
        val entry = Regex("""<activity\b[^>]*dev\.glassworks\.RestartActivity[^>]*>""").find(manifest)?.value
            ?: error("RestartActivity isn't in the core's manifest")
        assertTrue(entry, entry.contains("""android:process=":restart""""))
        assertTrue(entry, entry.contains("""android:exported="false""""))
    }
}
