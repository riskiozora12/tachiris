package eu.kanade.presentation.webview

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.print.PrintManager
import android.webkit.ConsoleMessage
import android.webkit.WebResourceResponse
import android.widget.EditText
import android.graphics.Bitmap
import android.os.Message
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.core.net.toUri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import com.kevinnzou.web.AccompanistWebChromeClient
import com.kevinnzou.web.AccompanistWebViewClient
import com.kevinnzou.web.LoadingState
import com.kevinnzou.web.WebContent
import com.kevinnzou.web.WebView
import com.kevinnzou.web.WebViewNavigator
import com.kevinnzou.web.WebViewState
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.components.WarningBanner
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.util.system.destroyFully
import eu.kanade.tachiyomi.util.system.hasCloudflareChallengeMarkers
import eu.kanade.tachiyomi.util.system.headersForUrl
import eu.kanade.tachiyomi.util.system.redactedHost
import eu.kanade.tachiyomi.util.system.getHtml
import eu.kanade.tachiyomi.util.system.interceptSubresourceWithHeaders
import eu.kanade.tachiyomi.util.system.setDefaultSettings
import eu.kanade.tachiyomi.util.system.setUserAgent
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.webViewUserAgent
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.ArrowBack
import mihon.icons.materialsymbols.automirroredrounded.ArrowForward
import mihon.icons.materialsymbols.rounded.Close
import mihon.icons.materialsymbols.rounded.TabClose
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.core.common.i18n.stringResource as contextStringResource

class WebViewWindow(webContent: WebContent, val navigator: WebViewNavigator) {
    var state by mutableStateOf(WebViewState(webContent))
    var popupMessage: Message? = null
        private set
    var webView: WebView? = null

    constructor(popupMessage: Message, navigator: WebViewNavigator) : this(WebContent.NavigatorOnly, navigator) {
        this.popupMessage = popupMessage
    }
}

@Composable
fun WebViewScreenContent(
    onNavigateUp: () -> Unit,
    initialTitle: String?,
    url: String,
    defaultUserAgentProvider: () -> String,
    onShare: (String) -> Unit,
    onOpenInBrowser: (String) -> Unit,
    onClearCookies: (String) -> Unit,
    headers: Map<String, String> = emptyMap(),
    // SY -->
    headersSourceUrl: String? = null,
    // SY <--
    onUrlChange: (String) -> Unit = {},
) {
    val coroutineScope = rememberCoroutineScope()

    // SY -->
    // A source's desktop user agent never runs in the WebView (and is not
    // re-imposed through the load headers): one mobile user agent for
    // WebView and OkHttp, or cf_clearance does not validate afterwards.
    val effectiveUserAgent = remember(headers) {
        val sourceUserAgent = headers.entries
            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
            ?.value
        webViewUserAgent(sourceUserAgent, defaultUserAgentProvider())
    }
    val effectiveHeaders = remember(headers, effectiveUserAgent) {
        headers.toMutableMap().apply {
            val userAgentKey = keys.firstOrNull { it.equals("User-Agent", ignoreCase = true) } ?: "User-Agent"
            put(userAgentKey, effectiveUserAgent)
        }
    }
    // SY <--

    // P20-WV-03: restore last URL after process death/recreate
    var savedUrl by rememberSaveable { mutableStateOf(url) }
    val windowStack = remember {
        mutableStateListOf(
            WebViewWindow(
                WebContent.Url(
                    url = url,
                    // SY -->
                    // Session headers only go back to the source origin,
                    // never to whatever host the first URL points at.
                    additionalHttpHeaders = headersForUrl(effectiveHeaders, headersSourceUrl, url),
                    // SY <--
                ),
                WebViewNavigator(coroutineScope),
            ),
        )
    }

    val currentWindow = windowStack.last()
    val navigator = currentWindow.navigator

    // SY -->
    // A view can be torn down by the renderer-gone handler and again by
    // the composable leaving; destroy must only run once per view.
    val destroyedWebViews = remember { mutableSetOf<WebView>() }
    fun destroyOnce(view: WebView, rendererGone: Boolean = false) {
        if (destroyedWebViews.add(view)) view.destroyFully(rendererGone)
    }
    // SY <--

    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()

    var currentUrl by rememberSaveable { mutableStateOf(savedUrl) }
    var showCloudflareHelp by remember { mutableStateOf(false) }
    var isActive by remember { mutableStateOf(true) }

    DisposableEffect(Unit) {
        onDispose {
            isActive = false
            // SY -->
            // Every window's WebView dies with the screen, popups
            // included; leaving them in the stack leaks renderers.
            windowStack.forEach { window ->
                window.webView?.let { destroyOnce(it) }
                window.webView = null
            }
            // SY <--
        }
    }

    val headersHost: String? = remember { url.toUri().host }

    fun confirmExternal(view: WebView, url: String, action: () -> Unit) {
        AlertDialog.Builder(view.context)
            .setMessage(view.context.contextStringResource(MR.strings.action_webview_open_external) + "\n" + url.take(200))
            .setPositiveButton(android.R.string.ok) { _, _ -> action() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // P20-WV-07: ask page beforeunload before host closes screen/tab
    fun confirmLeave(action: () -> Unit) {
        val webView = currentWindow.webView
        if (webView == null) { action(); return }
        webView.evaluateJavascript(
            "(()=>{try{const e=new Event('beforeunload',{cancelable:true});const ok=window.dispatchEvent(e);" +
                "return (!ok||e.defaultPrevented||!!e.returnValue).toString()}catch(_){return 'false'}})()",
        ) { result ->
            if (result == "\"true\"") {
                AlertDialog.Builder(webView.context)
                    .setMessage(webView.context.contextStringResource(MR.strings.action_webview_leave_page))
                    .setPositiveButton(android.R.string.ok) { _, _ -> action() }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            } else {
                action()
            }
        }
    }

    val webClient = remember {
        object : AccompanistWebViewClient() {
            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                url?.let {
                    currentUrl = it
                    savedUrl = it
                    onUrlChange(it)
                }
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                scope.launch {
                    // SY -->
                    showCloudflareHelp = view.hasCloudflareChallengeMarkers()
                    // SY <--
                }
            }

            override fun doUpdateVisitedHistory(
                view: WebView,
                url: String?,
                isReload: Boolean,
            ) {
                super.doUpdateVisitedHistory(view, url, isReload)
                url?.let {
                    currentUrl = it
                    savedUrl = it
                    onUrlChange(it)
                }
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                // P20-WV-02
                return interceptSubresourceWithHeaders(request, effectiveHeaders, headersHost)
            }

            override fun onFormResubmission(view: WebView?, dontResend: Message?, resend: Message?) {
                // P20-WV-04
                val ctx = view?.context
                if (ctx == null) { dontResend?.sendToTarget(); return }
                AlertDialog.Builder(ctx)
                    .setMessage(ctx.contextStringResource(MR.strings.action_webview_resend_form))
                    .setPositiveButton(android.R.string.ok) { _, _ -> resend?.sendToTarget() }
                    .setNegativeButton(android.R.string.cancel) { _, _ -> dontResend?.sendToTarget() }
                    .setOnCancelListener { dontResend?.sendToTarget() }
                    .show()
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?,
            ): Boolean {
                val url = request?.url?.toString() ?: return false
                val scheme = request.url.scheme?.lowercase()

                // P20-WV-05: intent:// fallback + safe schemes, always with confirmation
                if (scheme == "intent") {
                    val fallback = url.substringAfter("S.browser_fallback_url=", "")
                        .substringBefore(';').takeIf { it.isNotEmpty() }
                        ?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrNull() }
                    if (fallback != null && (fallback.startsWith("https://") || fallback.startsWith("http://"))) {
                        view?.loadUrl(fallback, if (fallback.toUri().host.equals(headersHost, true)) effectiveHeaders else emptyMap())
                    } else if (view != null) {
                        confirmExternal(view, url) {
                            runCatching {
                                val intent = Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                                intent.addCategory(Intent.CATEGORY_BROWSABLE)
                                intent.component = null
                                intent.selector = null
                                view.context.startActivity(intent)
                            }
                        }
                    }
                    return true
                }
                if (scheme in listOf("tel", "mailto", "sms", "smsto", "geo", "market")) {
                    if (view != null) {
                        confirmExternal(view, url) {
                            runCatching { view.context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                        }
                    }
                    return true
                }
                if (scheme != "http" && scheme != "https") return true // unknown scheme: don't clobber page

                // D20-WV-1: same-document fragment navigation stays in-page
                val current = view?.url
                if (current != null && url.substringBefore('#') == current.substringBefore('#')) return false

                // SY -->
                // Only web urls load here; content/file/javascript and
                // app schemes are refused instead of handed to WebView.
                val scheme = request.url.scheme?.lowercase()
                if (scheme != "http" && scheme != "https") return true

                // Session headers only to the source origin: same scheme,
                // host and port. Another host, an http downgrade or
                // another port gets the non-sensitive headers only.
                if (url != view?.url) {
                    view?.loadUrl(url, headersForUrl(effectiveHeaders, headersSourceUrl, url))
                    return true
                }
                // SY <--

                return false
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                // Not handling it kills the app along with the page
                logcat(LogPriority.ERROR) {
                    "WebView renderer gone: crashed=${detail.didCrash()}, " +
                        // SY -->
                        "priority=${detail.rendererPriorityAtExit()}, " +
                        "host=${redactedHost(view.url ?: currentUrl)}"
                    // SY <--
                }
                // SY -->
                // The dead view only accepts destroy; drop its window.
                // A crashed popup closes, a crashed main window leaves.
                val window = windowStack.find { it.webView == view }
                destroyOnce(view, rendererGone = true)
                if (window != null && windowStack.size > 1 && window !== windowStack.first()) {
                    window.webView = null
                    windowStack.remove(window)
                } else {
                    view.context.toast(MR.strings.information_webview_crashed, Toast.LENGTH_LONG)
                    onNavigateUp()
                }
                // SY <--
                return true
            }
        }
    }

    val webChromeClient = remember {
        object : AccompanistWebChromeClient() {
            override fun onCreateWindow(
                view: WebView,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message,
            ): Boolean {
                // if it wasn't initiated by a user gesture, we should ignore it like a normal browser would
                // SY -->
                // Cap popups: each one is a whole renderer on a small phone
                if (isUserGesture && windowStack.size < MAX_WEBVIEW_WINDOWS) {
                    // SY <--
                    windowStack.add(WebViewWindow(resultMsg, WebViewNavigator(coroutineScope)))
                    return true
                }
                return false
            }

            override fun onJsBeforeUnload(view: WebView, url: String?, message: String?, result: JsResult): Boolean {
                if (!isActive) { result.confirm(); return true }
                return super.onJsBeforeUnload(view, url, message, result)
            }

            override fun onCloseWindow(window: WebView?) {
                if (windowStack.size > 1) windowStack.removeAt(windowStack.lastIndex)
            }

            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                // Level only; message may contain page data
                logcat(LogPriority.DEBUG) { "WebView console: ${consoleMessage?.messageLevel()}" }
                return true
            }

            override fun onJsAlert(view: WebView, url: String?, message: String?, result: JsResult): Boolean {
                if (!isActive) {
                    result.confirm()
                    return true
                }
                return super.onJsAlert(view, url, message, result)
            }

            override fun onJsConfirm(view: WebView, url: String?, message: String?, result: JsResult): Boolean {
                if (!isActive) {
                    result.cancel()
                    return true
                }
                return super.onJsConfirm(view, url, message, result)
            }

            override fun onJsPrompt(
                view: WebView,
                url: String?,
                message: String?,
                defaultValue: String?,
                result: JsPromptResult,
            ): Boolean {
                if (!isActive) {
                    result.cancel()
                    return true
                }
                return super.onJsPrompt(view, url, message, defaultValue, result)
            }
        }
    }

    fun initializePopup(webView: WebView, message: Message): WebView {
        val transport = message.obj as WebView.WebViewTransport
        transport.webView = webView
        message.sendToTarget()
        return webView
    }

    val popState: () -> Unit = {
        confirmLeave {
            if (windowStack.size == 1) {
                onNavigateUp()
            } else {
                // The leaving composable destroys the closed window's
                // WebView (it is no longer on the stack).
                windowStack.removeAt(windowStack.lastIndex)
            }
        }
    }

    BackHandler(true, popState)

    Scaffold(
        topBar = {
            Box {
                Column {
                    AppBar(
                        title = currentWindow.state.pageTitle ?: initialTitle,
                        subtitle = currentUrl,
                        navigateUp = popState,
                        navigationIcon = MaterialSymbols.Rounded.Close,
                        actions = {
                            AppBarActions(
                                listOf(
                                    AppBar.Action(
                                        title = stringResource(MR.strings.action_webview_back),
                                        icon = MaterialSymbols.AutoMirroredRounded.ArrowBack,
                                        onClick = {
                                            if (navigator.canGoBack) {
                                                navigator.navigateBack()
                                            }
                                        },
                                        enabled = navigator.canGoBack,
                                    ),
                                    AppBar.Action(
                                        title = stringResource(MR.strings.action_webview_forward),
                                        icon = MaterialSymbols.AutoMirroredRounded.ArrowForward,
                                        onClick = {
                                            if (navigator.canGoForward) {
                                                navigator.navigateForward()
                                            }
                                        },
                                        enabled = navigator.canGoForward,
                                    ),
                                    AppBar.OverflowAction(
                                        title = stringResource(MR.strings.action_webview_refresh),
                                        onClick = { navigator.reload() },
                                    ),
                                    AppBar.OverflowAction(
                                        title = stringResource(MR.strings.action_webview_find),
                                        onClick = {
                                            val webView = currentWindow.webView
                                            if (webView != null) {
                                                val input = EditText(webView.context)
                                                AlertDialog.Builder(webView.context)
                                                    .setTitle(webView.context.contextStringResource(MR.strings.action_webview_find))
                                                    .setView(input)
                                                    .setPositiveButton(android.R.string.search_go) { _, _ ->
                                                        webView.findAllAsync(input.text.toString())
                                                    }
                                                    .setNegativeButton(android.R.string.cancel) { _, _ -> webView.clearMatches() }
                                                    .show()
                                            }
                                        },
                                    ),
                                    AppBar.OverflowAction(
                                        title = stringResource(MR.strings.action_webview_print),
                                        onClick = {
                                            val webView = currentWindow.webView
                                            if (webView != null) {
                                                val pm = webView.context.getSystemService(Context.PRINT_SERVICE) as? PrintManager
                                                pm?.print(
                                                    currentWindow.state.pageTitle ?: "WebView",
                                                    webView.createPrintDocumentAdapter(currentWindow.state.pageTitle ?: "WebView"),
                                                    null,
                                                )
                                            }
                                        },
                                    ),
                                    AppBar.OverflowAction(
                                        title = stringResource(MR.strings.action_share),
                                        onClick = { onShare(currentUrl) },
                                    ),
                                    AppBar.OverflowAction(
                                        title = stringResource(MR.strings.action_open_in_browser),
                                        onClick = { onOpenInBrowser(currentUrl) },
                                    ),
                                    AppBar.OverflowAction(
                                        title = stringResource(MR.strings.pref_clear_cookies),
                                        onClick = { onClearCookies(currentUrl) },
                                    ),
                                ).toMutableList().apply {
                                    if (windowStack.size > 1) {
                                        add(
                                            0,
                                            AppBar.Action(
                                                title = stringResource(MR.strings.action_webview_close_tab),
                                                icon = MaterialSymbols.Rounded.TabClose,
                                                onClick = popState,
                                            ),
                                        )
                                    }
                                },
                            )
                        },
                    )

                    if (showCloudflareHelp) {
                        Surface(
                            modifier = Modifier.padding(8.dp),
                        ) {
                            WarningBanner(
                                textRes = MR.strings.information_cloudflare_help,
                                modifier = Modifier
                                    .clip(MaterialTheme.shapes.small)
                                    .clickable {
                                        uriHandler.openUri(
                                            "https://github.com/riskiozora12/tachiris",
                                        )
                                    },
                            )
                        }
                    }
                }
                when (val loadingState = currentWindow.state.loadingState) {
                    is LoadingState.Initializing -> LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomCenter),
                    )
                    is LoadingState.Loading -> LinearProgressIndicator(
                        progress = { loadingState.progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomCenter),
                    )
                    else -> {}
                }
            }
        },
    ) { contentPadding ->
        // We need to key the WebView composable to the window object since simply updating the WebView composable will
        // not cause it to re-invoke the WebView factory and render the new current window's WebView. This lets us
        // completely reset the WebView composable when the current window switches.
        key(currentWindow) {
            WebView(
                state = currentWindow.state,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding),
                navigator = navigator,
                onCreated = { webView ->
                    webView.setDefaultSettings()

                    // Debug mode (chrome://inspect/#devices)
                    if (BuildConfig.DEBUG &&
                        0 != webView.context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE
                    ) {
                        WebView.setWebContentsDebuggingEnabled(true)
                    }

                    // SY -->
                    webView.setUserAgent(effectiveUserAgent)
                    // SY <--
                    // P20-WV-06: long-press link/image context actions
                    webView.setOnLongClickListener { v ->
                        val extra = (v as WebView).hitTestResult.extra
                        if (extra.isNullOrBlank()) {
                            false
                        } else {
                            AlertDialog.Builder(v.context)
                                .setMessage(extra.take(300))
                                .setPositiveButton(v.context.contextStringResource(MR.strings.action_copy_link)) { _, _ ->
                                    val cm = v.context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("url", extra))
                                }
                                .setNeutralButton(v.context.contextStringResource(MR.strings.action_open_in_browser)) { _, _ ->
                                    onOpenInBrowser(extra)
                                }
                                .setNegativeButton(android.R.string.cancel, null)
                                .show()
                            true
                        }
                    }
                },
                onDispose = { webView ->
                    val window = windowStack.find { it.webView == webView }
                    if (window == null) {
                        // If we couldn't find any window on the stack that owns this WebView, it means that we can
                        // safely dispose of it because the window containing it has been closed.
                        /* SY --> */ destroyOnce(webView) /* SY <-- */
                    } else {
                        // The composable is being disposed but the WebView object is not.
                        // When the WebView element is recomposed, we will want the WebView to resume from its state
                        // before it was unmounted, we won't want it to reset back to its original target.
                        window.state.content = WebContent.NavigatorOnly
                    }
                },
                client = webClient,
                chromeClient = webChromeClient,
                factory = { context ->
                    currentWindow.webView
                        ?: WebView(context).also { webView ->
                            currentWindow.webView = webView
                            currentWindow.popupMessage?.let {
                                initializePopup(webView, it)
                            }
                        }
                },
            )
        }
    }
}

// SY -->
private const val MAX_WEBVIEW_WINDOWS = 5
// SY <--
