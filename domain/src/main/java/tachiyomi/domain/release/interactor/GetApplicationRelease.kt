package tachiyomi.domain.release.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.release.model.Release
import tachiyomi.domain.release.service.ReleaseService

@Inject
class GetApplicationRelease(
    private val service: ReleaseService,
) {
    suspend fun await(arguments: Arguments): Result {
        /* SY --> */val release = service.latest(arguments.repository)/* SY <-- */

        // Check if latest version is different from current version
        // SY -->
        val isNewVersion =
            isNewVersion(arguments.isPreview, arguments.syDebugVersion, arguments.versionName, release.version)
        // SY <--
        return when {
            isNewVersion -> Result.NewUpdate(release)
            else -> Result.NoNewUpdate
        }
    }

    // SY -->
    private fun isNewVersion(
        isPreview: Boolean,
        syDebugVersion: String,
        versionName: String,
        versionTag: String,
    ): Boolean {
        // Removes prefixes like "r" or "v"
        val newVersion = versionTag.replace("[^\\d.]".toRegex(), "")
        return if (isPreview) {
            // Preview builds: based on releases in "jobobby04/TachiyomiSYPreview" repo
            // tagged as something like "508"
            val currentInt = syDebugVersion.toIntOrNull()
            currentInt != null && newVersion.toInt() > currentInt
        } else {
            // Release builds: based on releases in "jobobby04/TachiyomiSY" repo
            // tagged as something like "0.1.2"
            val oldVersion = versionName.replace("[^\\d.]".toRegex(), "")

            // U7: lexicographic per-component compare; the old
            // any-component-greater logic offered downgrades (1.9.9 over
            // 2.0.0) and indexed out of bounds on shorter tags.
            val newSemVer = newVersion.split(".").map { it.toIntOrNull() ?: 0 }
            val oldSemVer = oldVersion.split(".").map { it.toIntOrNull() ?: 0 }
            for (index in 0 until maxOf(newSemVer.size, oldSemVer.size)) {
                val diff = newSemVer.getOrElse(index) { 0 } - oldSemVer.getOrElse(index) { 0 }
                if (diff != 0) return diff > 0
            }
            false
        }
    }
    // SY <--

    data class Arguments(
        // SY -->
        val isPreview: Boolean,
        // SY <--
        val commitCount: Int,
        val versionName: String,
        val repository: String,
        // SY -->
        val syDebugVersion: String,
        // SY <--
        val forceCheck: Boolean = false,
    )

    sealed interface Result {
        data class NewUpdate(val release: Release) : Result
        data object NoNewUpdate : Result
        data object OsTooOld : Result
    }
}
