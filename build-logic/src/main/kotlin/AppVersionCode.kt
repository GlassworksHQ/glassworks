import org.gradle.api.GradleException

/**
 * An app's versionCode for its release version [v] (docs/releasing.md "Versions"; the apps compare releases with the same
 * rule, core's update/AppVersion.kt, and the Release workflow with tools/release/appversion.py):
 *
 * - `MAJOR.MINOR.PATCH`, minor and patch below 100: `major*10000 + minor*100 + patch`.
 * - a beta `MAJOR.MINOR.0-beta.N`, N from 1 to 49: N plus the code 50 below its release's, so 1.1.0-beta.1 is 10051.
 *   It installs over 1.0.x, a later beta installs over it, and 1.1.0 (10100) over every beta of it.
 *
 * [what] names the property in the error, e.g. `S1_VERSION`.
 */
fun appVersionCode(v: String, what: String): Int {
    val m = Regex("""^(0|[1-9]\d{0,3})\.(0|[1-9]\d?)\.(0|[1-9]\d?)(?:-beta\.([1-9]\d?))?$""").matchEntire(v)
        ?: throw GradleException("$what '$v' must be MAJOR.MINOR.PATCH with minor and patch below 100, or a beta MAJOR.MINOR.0-beta.N")
    val (major, minor, patch) = m.destructured
    val release = major.toInt() * 10000 + minor.toInt() * 100 + patch.toInt()
    val beta = m.groupValues[4].toIntOrNull() ?: return release
    if (patch != "0" || beta > 49 || release < 50) {
        throw GradleException("$what '$v': a beta is MAJOR.MINOR.0-beta.N with N from 1 to 49, not of 0.0.0 (docs/releasing.md \"Versions\")")
    }
    return release - 50 + beta
}
