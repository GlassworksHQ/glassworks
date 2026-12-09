import org.gradle.api.GradleException
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class AppVersionCodeTest {
    @Test fun releasesAndBetas() {
        assertEquals(10203, appVersionCode("1.2.3", "V"))
        assertEquals(99_999_999, appVersionCode("9999.99.99", "V"))
        assertEquals(10051, appVersionCode("1.1.0-beta.1", "V"))
        assertEquals(10099, appVersionCode("1.1.0-beta.49", "V"))
        assertEquals(19951, appVersionCode("2.0.0-beta.1", "V"))
    }

    @Test fun refusesWhatHasNoCode() {
        for (v in listOf("1.100.0", "10000.0.0", "1.2", "1.1.1-beta.1", "1.1.0-beta.0", "1.1.0-beta.50", "1.1.0-rc.1", "0.0.0-beta.1", "1.1.0-beta.01")) {
            try { appVersionCode(v, "V"); fail("accepted $v") } catch (_: GradleException) {}
        }
    }
}
