package eu.kanade.tachiyomi.extension.installer

/**
 * SY-specific file
 *
 * Decides how an extension install proceeds or recovers. Installing from
 * inside the app used to fail silently (generic retry icon, no reason)
 * when the "install unknown apps" grant was missing or the chosen
 * installer path failed, while the same APK installed fine from a file
 * manager that already held the grant. The rules here make every such
 * failure either ask for the grant, fall back once to the system
 * installer prompt, or surface a message — never fail silently, and
 * never loop the fallback.
 */
internal object InstallFallbackGate {

    enum class Action {
        PROCEED,
        REQUEST_INSTALL_PERMISSION,
        FALLBACK_TO_LEGACY,
        FAIL_WITH_MESSAGE,
        USER_ABORTED,
    }

    /** Before handing the APK to an installer. */
    fun beforeInstall(requiresSystemPermission: Boolean, canRequestPackageInstalls: Boolean): Action =
        if (requiresSystemPermission && !canRequestPackageInstalls) {
            Action.REQUEST_INSTALL_PERMISSION
        } else {
            Action.PROCEED
        }

    /** After an installer path reported failure. */
    fun afterFailure(alreadyFellBack: Boolean, userAborted: Boolean): Action = when {
        userAborted -> Action.USER_ABORTED
        alreadyFellBack -> Action.FAIL_WITH_MESSAGE
        else -> Action.FALLBACK_TO_LEGACY
    }
}
