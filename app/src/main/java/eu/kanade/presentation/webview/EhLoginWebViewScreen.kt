package eu.kanade.presentation.webview

import android.app.AlertDialog
import android.content.pm.ApplicationInfo
import android.os.Message
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.kevinnzou.web.AccompanistWebViewClient
import com.kevinnzou.web.LoadingState
import com.kevinnzou.web.WebContent
import com.kevinnzou.web.WebView
import com.kevinnzou.web.rememberWebViewNavigator
import com.kevinnzou.web.rememberWebViewState
import eu.kanade.presentation.components.AppBar
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.util.system.destroyFully
import eu.kanade.tachiyomi.util.system.redactedHost
import eu.kanade.tachiyomi.util.system.setDefaultSettings
import eu.kanade.tachiyomi.util.system.setUserAgent
import logcat.LogPriority
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Close
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.material.Button
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.core.common.i18n.stringResource as contextStringResource

private val EH_LOGIN_HOSTS = setOf("forums.e-hentai.org", "e-hentai.org", "exhentai.org")

/**
 * SY-specific file
 */
@Composable
fun EhLoginWebViewScreen(
    onUp: () -> Unit,
    userAgent: String,
    onPageFinished: (view: WebView, url: String) -> Unit,
    onClickRecheckLoginStatus: (loadUrl: (String) -> Unit) -> Unit,
    onClickAlternateLoginPage: (loadUrl: (String) -> Unit) -> Unit,
    onClickSkipPageRestyling: (loadUrl: (String) -> Unit) -> Unit,
    onClickCustomIgneousCookie: () -> Unit,
) {
    val state = rememberWebViewState(
        url = "https://forums.e-hentai.org/index.php?act=Login",
    )
    var currentHost by rememberSaveable { mutableStateOf("forums.e-hentai.org") }
    val navigator = rememberWebViewNavigator()
    // Opening login must not wipe every source's cookies and Cloudflare
    // clearances; an existing EH session is reused, and logging out is
    // what clears the EH session.

    Scaffold(
        topBar = {
            Box {
                AppBar(
                    title = "ExHentai login · $currentHost",
                    navigateUp = onUp,
                    navigationIcon = MaterialSymbols.Rounded.Close,
                )
                when (val loadingState = state.loadingState) {
                    is LoadingState.Initializing -> LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomCenter),
                    )
                    is LoadingState.Loading -> {
                        val animatedProgress by animateFloatAsState(
                            loadingState.progress,
                            animationSpec = ProgressIndicatorDefaults.ProgressAnimationSpec,
                            label = "webview_loading",
                        )
                        LinearProgressIndicator(
                            progress = { animatedProgress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.BottomCenter),
                        )
                    }
                    else -> {}
                }
            }
        },
    ) { contentPadding ->

        var loginWebView by remember { mutableStateOf<WebView?>(null) }
        fun confirmLeave() {
            val webView = loginWebView
            if (webView == null) {
                onUp()
                return
            }
            webView.evaluateJavascript(
                "(()=>{try{const e=new Event('beforeunload',{cancelable:true});const ok=window.dispatchEvent(e);" +
                    "return (!ok||e.defaultPrevented||(typeof e.returnValue==='string'&&e.returnValue.length>0)).toString()}catch(_){return 'false'}})()",
            ) { result ->
                if (result == "\"true\"") {
                    AlertDialog.Builder(webView.context)
                        .setMessage(webView.context.contextStringResource(MR.strings.action_webview_leave_page))
                        .setPositiveButton(android.R.string.ok) { _, _ -> onUp() }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                } else {
                    onUp()
                }
            }
        }
        val webClient = remember {
            object : AccompanistWebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: android.webkit.WebResourceRequest,
                ): Boolean {
                    if (!request.isForMainFrame) return false
                    val url = request.url
                    val host = url.host?.lowercase().orEmpty()
                    val allowed = url.scheme == "https" && host in EH_LOGIN_HOSTS
                    return !allowed
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    super.onPageFinished(view, url)
                    url?.let { currentHost = android.net.Uri.parse(it).host ?: currentHost }
                    onPageFinished(view, url ?: return)
                }

                override fun onRenderProcessGone(
                    view: WebView,
                    detail: RenderProcessGoneDetail,
                ): Boolean {
                    logcat(LogPriority.ERROR) {
                        "EH login renderer gone: crashed=${detail.didCrash()}, " +
                            "host=${redactedHost(view.url)}"
                    }
                    view.destroyFully(rendererGone = true)
                    onUp()
                    return true
                }

                override fun onReceivedError(
                    view: WebView,
                    request: WebResourceRequest?,
                    error: WebResourceError?,
                ) {
                    super.onReceivedError(view, request, error)
                    if (request?.isForMainFrame == true) {
                        logcat(LogPriority.ERROR) {
                            "EH login load failed: host=${redactedHost(request.url?.toString())}, " +
                                "code=${error?.errorCode}"
                        }
                    }
                }

                override fun onFormResubmission(view: WebView?, dontResend: Message?, resend: Message?) {
                    val ctx = view?.context
                    if (ctx == null) {
                        dontResend?.sendToTarget()
                        return
                    }
                    AlertDialog.Builder(ctx)
                        .setMessage(ctx.contextStringResource(MR.strings.action_webview_resend_form))
                        .setPositiveButton(android.R.string.ok) { _, _ -> resend?.sendToTarget() }
                        .setNegativeButton(android.R.string.cancel) { _, _ -> dontResend?.sendToTarget() }
                        .setOnCancelListener { dontResend?.sendToTarget() }
                        .show()
                }
            }
        }
        var showAdvancedOptions by rememberSaveable {
            mutableStateOf(false)
        }

        Box(Modifier.padding(contentPadding)) {
            Box {
                WebView(
                    state = state,
                    navigator = navigator,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(bottom = 48.dp),
                    onCreated = { webView ->
                        loginWebView = webView
                        webView.setDefaultSettings()
                        // The one E-Hentai requests are sent with, so the session is made with the user agent it's used with
                        webView.setUserAgent(userAgent)

                        // Debug mode (chrome://inspect/#devices)
                        if (BuildConfig.DEBUG &&
                            0 != webView.context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE
                        ) {
                            WebView.setWebContentsDebuggingEnabled(true)
                        }
                    },
                    client = webClient,
                    onDispose = { webView -> webView.destroyFully() },
                )
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .align(Alignment.BottomCenter),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Button(onClick = { confirmLeave() }, Modifier.weight(0.5F)) {
                        Text(text = stringResource(MR.strings.action_cancel))
                    }
                    Button(onClick = { showAdvancedOptions = true }, Modifier.weight(0.5F)) {
                        Text(text = stringResource(MR.strings.pref_category_advanced))
                    }
                }
            }
            if (showAdvancedOptions) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color(0xb5000000)),
                ) {
                    Dialog(onDismissRequest = { showAdvancedOptions = false }) {
                        fun loadUrl(url: String) {
                            state.content = WebContent.Url(url)
                        }
                        Column(Modifier.fillMaxWidth(0.8F)) {
                            Button(
                                onClick = {
                                    onClickRecheckLoginStatus(::loadUrl)
                                    showAdvancedOptions = false
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(text = stringResource(SYMR.strings.recheck_login_status))
                            }
                            Button(
                                onClick = {
                                    onClickAlternateLoginPage(::loadUrl)
                                    showAdvancedOptions = false
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(text = stringResource(SYMR.strings.alternative_login_page))
                            }
                            Button(
                                onClick = {
                                    onClickSkipPageRestyling(::loadUrl)
                                    showAdvancedOptions = false
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(text = stringResource(SYMR.strings.skip_page_restyling))
                            }
                            Button(
                                onClick = {
                                    onClickCustomIgneousCookie()
                                    showAdvancedOptions = false
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(text = stringResource(SYMR.strings.custom_igneous_cookie))
                            }
                            Button(onClick = { showAdvancedOptions = false }, Modifier.fillMaxWidth()) {
                                Text(text = stringResource(MR.strings.action_cancel))
                            }
                        }
                    }
                }
            }
        }
    }
}
