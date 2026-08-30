package dev.lewis.mobilebrowser.engine

import android.content.Context
import android.util.Log
import dev.lewis.mobilebrowser.reader.ReaderArticle
import dev.lewis.mobilebrowser.reader.ReaderState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebExtension

private const val TAG = "BrowserEngine"

private const val EXTENSION_ID = "reader@mobilebrowser.lewis.dev"
private const val EXTENSION_LOCATION = "resource://android/assets/extensions/reader/"

/** Must match the `nativeApp` name the content script connects with. */
private const val NATIVE_APP = "browser"

/**
 * Wraps a single [GeckoSession] and the process-wide [GeckoRuntime].
 *
 * ## Why JS policy is applied at navigation time
 *
 * GeckoView exposes `javaScriptEnabled` on [GeckoRuntimeSettings] — it is
 * process-global, not per-session. There is no per-origin switch in the public
 * API. So the policy is resolved from the *target* URL inside
 * [GeckoSession.NavigationDelegate.onLoadRequest] and the runtime flag is flipped
 * before the load is allowed to proceed.
 *
 * The consequence worth knowing: with multiple sessions alive, the last
 * navigation wins for all of them. This class is deliberately single-session for
 * that reason. Adding tabs means either accepting that coupling or moving to one
 * runtime per JS mode.
 */
class BrowserEngine(context: Context) {

    private val appContext = context.applicationContext

    val runtime: GeckoRuntime = GeckoRuntime.getDefault(appContext).apply {
        settings.javaScriptEnabled = true
        settings.aboutConfigEnabled = false
        AdBlocking.apply(this, AdBlocking.Level.STANDARD)
    }

    /** When true, campaign and click-ID parameters are removed before loading. */
    @Volatile
    var stripTrackingParams: Boolean = true

    fun setBlockingLevel(level: AdBlocking.Level) = AdBlocking.apply(runtime, level)

    val session: GeckoSession = GeckoSession(
        GeckoSessionSettings.Builder()
            .usePrivateMode(false)
            .useTrackingProtection(true)
            .build(),
    )

    private val _currentUrl = MutableStateFlow("about:blank")
    val currentUrl: StateFlow<String> = _currentUrl.asStateFlow()

    private val _title = MutableStateFlow("")
    val title: StateFlow<String> = _title.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _progress = MutableStateFlow(0)
    val progress: StateFlow<Int> = _progress.asStateFlow()

    private val _canGoBack = MutableStateFlow(false)
    val canGoBack: StateFlow<Boolean> = _canGoBack.asStateFlow()

    private val _canGoForward = MutableStateFlow(false)
    val canGoForward: StateFlow<Boolean> = _canGoForward.asStateFlow()

    private val _readerState = MutableStateFlow<ReaderState>(ReaderState.Unavailable)
    val readerState: StateFlow<ReaderState> = _readerState.asStateFlow()

    /** Trackers and ads blocked on the current page. Resets on each navigation. */
    private val _blockedCount = MutableStateFlow(0)
    val blockedCount: StateFlow<Int> = _blockedCount.asStateFlow()

    /** The origin whose policy is currently applied to the runtime. */
    private val _activeOrigin = MutableStateFlow<Origin?>(null)
    val activeOrigin: StateFlow<Origin?> = _activeOrigin.asStateFlow()

    /**
     * Synchronous snapshot of persisted policy. [onLoadRequest] runs on the UI
     * thread and cannot suspend, so the ViewModel keeps this current from its
     * DataStore collector.
     */
    @Volatile
    var policies: Map<Origin, JsPolicy> = emptyMap()

    private var readerPort: WebExtension.Port? = null

    /** URL we were on when reader mode was entered, so Back can restore it. */
    private var readerSourceUrl: String? = null

    init {
        session.open(runtime)
        installReaderExtension()
        wireDelegates()
    }

    // ---------------------------------------------------------------- navigation

    fun load(input: String) {
        val normalized = normalizeToUrl(input)
        val url = if (stripTrackingParams) {
            AdBlocking.stripTrackingParams(normalized) ?: normalized
        } else {
            normalized
        }
        readerSourceUrl = null
        _readerState.value = ReaderState.Unavailable
        session.load(GeckoSession.Loader().uri(url))
    }

    fun reload() {
        _readerState.value = ReaderState.Unavailable
        session.reload()
    }

    fun goBack() {
        // Reader mode is a rendered data: document, not a history entry we want
        // the user to have to step through. Exiting it is the first Back press.
        if (_readerState.value is ReaderState.Active) {
            exitReader()
            return
        }
        session.goBack()
    }

    fun goForward() = session.goForward()

    fun stop() = session.stop()

    // -------------------------------------------------------------------- reader

    /** Asks the content script to run the extraction chain and report back. */
    fun requestReaderExtraction() {
        val port = readerPort
        if (port == null) {
            Log.w(TAG, "extract requested but no reader port")
            _readerState.value = ReaderState.Failed("Reader extension is not connected yet.")
            return
        }
        readerSourceUrl = _currentUrl.value
        Log.d(TAG, "requesting extraction for ${_currentUrl.value}")
        port.postMessage(JSONObject().put("command", "extract"))
    }

    fun exitReader() {
        val back = readerSourceUrl ?: return
        readerSourceUrl = null
        _readerState.value = ReaderState.Unavailable
        session.load(GeckoSession.Loader().uri(back))
    }

    /** Renders reader HTML into the session as an in-memory document. */
    fun showReaderDocument(html: String, article: ReaderArticle) {
        Log.d(TAG, "rendering reader doc: ${article.source} ${article.textLength} chars")
        val source = readerSourceUrl ?: _currentUrl.value
        _readerState.value = ReaderState.Active(article, source)

        // The String overload of Loader.data() builds an *unencoded* data: URI.
        // Reader CSS is full of hex colours, and the first '#' terminates the URI
        // as a fragment — the document silently truncates mid-stylesheet and
        // renders blank. The byte[] overload base64-encodes instead, so it is
        // safe for arbitrary content.
        session.load(
            GeckoSession.Loader().data(html.toByteArray(Charsets.UTF_8), "text/html"),
        )
    }

    /** Reverts scroll locks and strips fixed overlays on the live page. */
    fun runCosmeticCleanup() {
        readerPort?.postMessage(JSONObject().put("command", "cleanup"))
    }

    // ----------------------------------------------------------------- extension

    private fun installReaderExtension() {
        runtime.webExtensionController
            .ensureBuiltIn(EXTENSION_LOCATION, EXTENSION_ID)
            .accept(
                { extension ->
                    if (extension == null) return@accept

                    // GeckoView only intercepts connectNative() for contexts that
                    // have a MessageDelegate registered under this exact nativeApp
                    // name. Without one it falls through to the desktop native-
                    // manifest lookup, which fails on Android with
                    // "Native manifests are not supported on android".
                    //
                    // The port is opened by background.js, so the delegate belongs
                    // on the extension itself. The session-scoped variant below
                    // only covers content scripts, which are not allowed to open
                    // native ports at all.
                    Log.d(TAG, "registering message delegate for '$NATIVE_APP'")
                    extension.setMessageDelegate(messageDelegate, NATIVE_APP)
                    session.webExtensionController
                        .setMessageDelegate(extension, messageDelegate, NATIVE_APP)
                },
                { error -> Log.e(TAG, "Reader extension failed to install", error) },
            )
    }

    private val portDelegate = object : WebExtension.PortDelegate {
        override fun onPortMessage(message: Any, port: WebExtension.Port) {
            val json = message as? JSONObject
            if (json == null) {
                Log.w(TAG, "port message was not JSON: ${message.javaClass.name}")
                return
            }
            Log.d(TAG, "port message: ${json.optString("type")} len=${json.length()}")
            when (json.optString("type")) {
                "probe" -> {
                    val readerable = json.optBoolean("readerable")
                    val length = json.optInt("estimatedLength")
                    // Never downgrade an active reader view from a background probe.
                    if (_readerState.value !is ReaderState.Active) {
                        _readerState.value = if (readerable) {
                            ReaderState.Available(length)
                        } else {
                            ReaderState.Unavailable
                        }
                    }
                }

                "article" -> {
                    Log.d(TAG, "article payload received")
                    val article = ReaderArticle.fromJson(json)
                    if (article == null) {
                        _readerState.value =
                            ReaderState.Failed("No article body found on this page.")
                        return
                    }
                    onArticleExtracted?.invoke(article)
                }

                "error" -> {
                    val message = json.optString("message").ifBlank { "Extraction failed." }
                    _readerState.value = if (json.optBoolean("gated")) {
                        ReaderState.ServerGated(
                            publisher = _activeOrigin.value?.value.orEmpty(),
                            message = message,
                        )
                    } else {
                        ReaderState.Failed(message)
                    }
                }
            }
        }

        override fun onDisconnect(port: WebExtension.Port) {
            if (port == readerPort) readerPort = null
        }
    }

    private val messageDelegate = object : WebExtension.MessageDelegate {
        override fun onConnect(port: WebExtension.Port) {
            Log.d(TAG, "reader port connected")
            port.setDelegate(portDelegate)
            readerPort = port
        }
    }

    /** Set by the ViewModel; receives a successful extraction for rendering. */
    var onArticleExtracted: ((ReaderArticle) -> Unit)? = null

    // ----------------------------------------------------------------- delegates

    private fun wireDelegates() {
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny> {
                // target="_blank" links (Google News story cards, most aggregator
                // feeds) would otherwise need a second session. This browser is
                // deliberately single-session, so fold them into the current one
                // rather than dropping them on the floor.
                if (request.target ==
                    GeckoSession.NavigationDelegate.TARGET_WINDOW_NEW
                ) {
                    load(request.uri)
                    return GeckoResult.deny()
                }

                // Rewrite in-page link clicks that carry click-tracking IDs.
                // Redirects are left alone: rewriting mid-chain breaks sign-in
                // and consent flows that round-trip through query state.
                if (stripTrackingParams && !request.isRedirect) {
                    val cleaned = AdBlocking.stripTrackingParams(request.uri)
                    if (cleaned != null) {
                        applyPolicyFor(cleaned)
                        // Terminates: the reissued URL has no tracking params, so
                        // the next pass through here strips nothing and allows.
                        session.load(GeckoSession.Loader().uri(cleaned))
                        return GeckoResult.deny()
                    }
                }
                applyPolicyFor(request.uri)
                return GeckoResult.allow()
            }

            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                url?.let {
                    _currentUrl.value = it
                    _activeOrigin.value = Origin.from(it)
                }
            }

            /**
             * `window.open()` from script lands here rather than in
             * [onLoadRequest]. GeckoView forbids handing back the session that
             * requested the popup, and returning null silently blocks it — which
             * is what breaks OAuth flows and aggregator story cards.
             *
             * So: deny the popup, then load its target in the current session.
             * Google's sign-in degrades to a full-page redirect flow, which works.
             */
            override fun onNewSession(
                session: GeckoSession,
                uri: String,
            ): GeckoResult<GeckoSession>? {
                load(uri)
                return GeckoResult.fromValue(null)
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                _canGoBack.value = canGoBack
            }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                _canGoForward.value = canGoForward
            }
        }

        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                _loading.value = true
                _progress.value = 0
                _blockedCount.value = 0
                if (_readerState.value !is ReaderState.Active) {
                    _readerState.value = ReaderState.Unavailable
                }
            }

            override fun onProgressChange(session: GeckoSession, progress: Int) {
                _progress.value = progress
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                _loading.value = false
                _progress.value = 100
                if (success && policyFor(_activeOrigin.value) == JsPolicy.ALLOW_WITH_CLEANUP) {
                    runCosmeticCleanup()
                }
            }
        }

        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                _title.value = title.orEmpty()
            }
        }

        // Without this delegate, ETP still blocks — but silently. Counting is
        // what makes the claim "ads and trackers are blocked" checkable rather
        // than asserted, both in the UI and in a logcat trace.
        session.contentBlockingDelegate = object : ContentBlocking.Delegate {
            override fun onContentBlocked(
                session: GeckoSession,
                event: ContentBlocking.BlockEvent,
            ) {
                val count = _blockedCount.value + 1
                _blockedCount.value = count
                Log.d(TAG, "blocked #$count cat=${event.antiTrackingCategory} ${event.uri}")
            }
        }
    }

    // -------------------------------------------------------------------- policy

    fun policyFor(origin: Origin?): JsPolicy =
        origin?.let { policies[it] } ?: JsPolicy.DEFAULT

    /**
     * Resolves the policy for [url] and pushes it onto the runtime before the
     * load commits. See the class doc for why this is global rather than
     * per-session.
     */
    private fun applyPolicyFor(url: String) {
        val policy = policyFor(Origin.from(url))
        val enabled = policy.scriptsEnabled
        if (runtime.settings.javaScriptEnabled != enabled) {
            runtime.settings.javaScriptEnabled = enabled
        }
    }

    /**
     * Re-applies policy to the page currently loaded. Called when the user
     * changes a site's setting so the change takes effect without a manual
     * reload.
     */
    fun reapplyPolicyAndReload() {
        applyPolicyFor(_currentUrl.value)
        session.reload()
    }

    fun close() {
        readerPort?.disconnect()
        readerPort = null
        session.close()
    }
}

/**
 * Treats input as a URL when it plausibly is one, and as a search query
 * otherwise. Bare hosts (`example.com`) get https:// prepended.
 */
internal fun normalizeToUrl(input: String): String {
    val trimmed = input.trim()
    if (trimmed.isEmpty()) return "about:blank"
    if (trimmed.startsWith("about:") || trimmed.startsWith("data:")) return trimmed
    if (trimmed.matches(Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://.*"))) return trimmed

    val looksLikeHost = !trimmed.contains(' ') &&
        trimmed.contains('.') &&
        !trimmed.startsWith(".") &&
        !trimmed.endsWith(".")
    if (looksLikeHost) return "https://$trimmed"

    val encoded = java.net.URLEncoder.encode(trimmed, "UTF-8")
    return "https://duckduckgo.com/?q=$encoded"
}
