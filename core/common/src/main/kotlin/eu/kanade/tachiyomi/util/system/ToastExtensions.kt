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
) {
    toast(stringResource(resource), duration, block)
}

fun Context.toast(
    text: String?,
    duration: Int = Toast.LENGTH_SHORT,
    block: (Toast) -> Unit = {},
) {
    val app = applicationContext
    val show = {
        Toast.makeText(app, text.orEmpty(), duration).also {
            block(it)
            it.show()
        }
    }
    if (Looper.myLooper() == Looper.getMainLooper()) {
        show()
    } else {
        Handler(Looper.getMainLooper()).post(show)
    }
}
