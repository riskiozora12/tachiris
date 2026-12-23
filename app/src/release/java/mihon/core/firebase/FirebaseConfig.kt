package mihon.core.firebase

import android.content.Context

/**
 * SY-specific file
 *
 * Firebase Analytics/Crashlytics removed for the TachiRis build: an eager
 * Firebase init, its background uploader and the google-services.json the
 * plugins demanded all cost more than they give on a low-RAM device with a
 * metered connection, and crash reports go through the local crash screen.
 */
object FirebaseConfig {
    fun init(context: Context) = Unit

    fun setAnalyticsEnabled(enabled: Boolean) = Unit

    fun setCrashlyticsEnabled(enabled: Boolean) = Unit

    fun recordException(throwable: Throwable) = Unit
}
