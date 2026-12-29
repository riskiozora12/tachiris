package eu.kanade.tachiyomi.network.interceptor

import android.content.Context
import android.os.Build
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.Toast
import eu.kanade.tachiyomi.util.system.DeviceUtil
import eu.kanade.tachiyomi.util.system.WebViewUtil
import eu.kanade.tachiyomi.util.system.setDefaultSettings
import eu.kanade.tachiyomi.util.system.setUserAgent
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.webViewUserAgent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import tachiyomi.i18n.MR
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

abstract class WebViewInterceptor(
    private val context: Context,
    private val scope: CoroutineScope,
    private val defaultUserAgentProvider: () -> String,
) : Interceptor {

    /**
     * When this is called, it initializes the WebView if it wasn't already. We use this to avoid
     * blocking the main thread too much. If used too often we could consider moving it to the
     * Application class.
     */
    private val initWebView by lazy {
        // Crashes on some devices. We skip this in some cases since the only impact is slower
        // WebView init in those rare cases.
        // See https://bugs.chromium.org/p/chromium/issues/detail?id=1279562
        if (DeviceUtil.isMiui || (Build.VERSION.SDK_INT == Build.VERSION_CODES.S && DeviceUtil.isSamsung)) {
            return@lazy
        }

        try {
            WebSettings.getDefaultUserAgent(context)
        } catch (_: Exception) {
            // Avoid some crashes like when Chrome/WebView is being updated.
        }
    }

    abstract fun shouldIntercept(response: Response): Boolean

    abstract fun intercept(chain: Interceptor.Chain, request: Request, response: Response): Response

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)
        if (!shouldIntercept(response)) {
            return response
        }

        if (!prepareWebView()) return response

        return intercept(chain, request, response)
    }

    /**
     * Returns whether a WebView can be used, initializing it if so.
     */
    protected fun prepareWebView(): Boolean {
        if (!WebViewUtil.supportsWebView(context)) {
            // P26-306: at most one such toast per process session window.
            if (claimWebViewToast()) {
                scope.launch(Dispatchers.Main) {
                    context.toast(MR.strings.information_webview_required, Toast.LENGTH_LONG)
                }
            }
            return false
        }
        initWebView
        return true
    }

    companion object {
        @Volatile private var lastWebViewToastAt = 0L

        /** P26-306: true at most once per 5 minutes across all WebView interceptors. */
        fun claimWebViewToast(): Boolean {
            val now = System.currentTimeMillis()
            synchronized(this) {
                if (now - lastWebViewToastAt < 5 * 60 * 1000L) return false
                lastWebViewToastAt = now
                return true
            }
        }
    }

    fun CountDownLatch.awaitFor30Seconds() {
        await(30, TimeUnit.SECONDS)
    }

    fun createWebView(request: Request): WebView {
        return WebView(context).apply {
            // D20-WV-2: give solve WebView a real viewport size even unattached
            val w = context.resources.displayMetrics.widthPixels.coerceAtLeast(360)
            val h = context.resources.displayMetrics.heightPixels.coerceAtLeast(640)
            measure(
                android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(h, android.view.View.MeasureSpec.EXACTLY),
            )
            layout(0, 0, w, h)
            setDefaultSettings()
            // D20-WV-5: stale HTTP cache must not serve an old challenge page to solve
            settings.cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
            // SY -->
            // Never run the WebView under a source's desktop user agent:
            // one mobile user agent for WebView and OkHttp, or the
            // cf_clearance earned here does not validate afterwards.
            setUserAgent(webViewUserAgent(request.header("User-Agent"), defaultUserAgentProvider()))
            // SY <--
        }
    }
}
