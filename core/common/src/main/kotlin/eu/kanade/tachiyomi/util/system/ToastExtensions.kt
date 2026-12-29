package eu.kanade.tachiyomi.util.system

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import dev.icerock.moko.resources.StringResource
import tachiyomi.core.common.i18n.stringResource

fun Context.toast(
    resource: StringResource,
    duration: Int = Toast.LENGTH_SHORT,
    block: (Toast) -> Unit = {},
): Toast? {
    return toast(stringResource(resource), duration, block)
}

fun Context.toast(
    text: String?,
    duration: Int = Toast.LENGTH_SHORT,
    block: (Toast) -> Unit = {},
): Toast? {
    val app = applicationContext
    if (Looper.myLooper() == Looper.getMainLooper()) {
        val toast = Toast.makeText(app, text.orEmpty(), duration)
        block(toast)
        toast.show()
        return toast
    }
    Handler(Looper.getMainLooper()).post {
        val toast = Toast.makeText(app, text.orEmpty(), duration)
        block(toast)
        toast.show()
    }
    return null
}
