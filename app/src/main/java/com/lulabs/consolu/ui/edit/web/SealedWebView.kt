package com.lulabs.consolu.ui.edit.web

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Message
import android.util.Log
import android.view.View
import android.view.KeyEvent
import android.view.inputmethod.CompletionInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.TextAttribute
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger

/*
 * Consolu 0.3 "Edit" (lane editor-host): the sealed WebView that hosts the CodeMirror page (EDITOR_CONTRACT D-2, D-3).
 *  - Settings exactly per D-3 (listed in [SETTINGS_REPORT] and in the design notes).
 *  - The page comes from the APK (assets/editor/editor.html) through loadDataWithBaseURL with the opaque base
 *    https://editor.consolu.invalid/ (".invalid" never resolves). It needs no requests at all: EVERY request that still
 *    reaches [shouldInterceptRequest] gets an empty 403 and is counted ([blocked]) — except the page's own data: main-frame
 *    document, once per [loadEditor] (RC14-E01: WebView 156/157 route it through the interceptor); no navigation, no new windows.
 *  - No addJavascriptInterface: the only channel is the WebMessagePort in [EditorBridge] (D-4).
 *  - Counters (blocked requests, render-process losses) go to logcat under [LOG_TAG] as numbers only — never a URL, never
 *    content. That is the QA path for "0 requests reach the interceptor" on a device (adb logcat -s ConsoluEditor).
 * Created over a [MutableContextWrapper] so the screen can keep one instance across a theme / language recreate.
 * ime05 (0.5, NEXT_0.5 P02-W): the only 0.5 change to the seal is [onCreateInputConnection]. The WebView still builds its
 * own InputConnection and EditorInfo; the IME reaches that connection through [GuardedConnection], which forwards every call
 * unchanged and, for an Enter that arrives while a composing span is open, ends the composition first (finishComposingText,
 * decided by the pure [ImeGuard]). No new channel to the page, nothing added to the page; the ConsoluIme log lines carry
 * kinds, booleans and counters only (see ImeGuard's header).
 */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
class SealedWebView(val wrapper: MutableContextWrapper, bg: Int) : WebView(wrapper) {
    /** Page events, main thread. */
    interface Events {
        fun onPageFinished(view: SealedWebView)
        /** The renderer died or was killed for memory; this view is dead and must be replaced (never reused). */
        fun onRenderGone(view: SealedWebView, crashed: Boolean)
        /** RC14-E01: the page itself failed to load (main-frame error); this view must be replaced. */
        fun onLoadFailed(view: SealedWebView) { }
    }

    var events: Events? = null
    /** Requests answered with the empty 403 (should stay 0). */
    val blocked = AtomicInteger()
    /** Navigations / window opens refused. */
    val refusedNav = AtomicInteger()
    @Volatile var dead = false
        private set
    private var pageFinishedOnce = false
    /**
     * RC14-E01: newer WebViews (156/157 measured) route loadDataWithBaseURL's own main-frame document (a data: URL) through
     * shouldInterceptRequest. Exactly that one request, armed by [loadEditor] and consumed on first match, is let through
     * (null = WebView loads the in-memory data: URL; no network). Everything else still gets the empty 403.
     */
    @Volatile private var mainDocArmed = false
    /** Main-frame documents let through (should be 0 or 1 per page; logged with the counters). */
    val mainDocPassed = AtomicInteger()
    /** ime05: Enter / guard counters across this view's input connections (numbers only; logged once by [destroySealed]). */
    val imeTotals = ImeGuard.Totals()
    private var imeTotalsLogged = false
    @Volatile private var mainFrameFailed = false

    init {
        WebView.setWebContentsDebuggingEnabled(debuggable(context))
        val s = settings
        s.javaScriptEnabled = true
        s.allowFileAccess = false
        s.allowContentAccess = false
        legacyOff(s)
        s.blockNetworkLoads = true
        s.blockNetworkImage = true
        s.domStorageEnabled = false
        s.setGeolocationEnabled(false)
        s.javaScriptCanOpenWindowsAutomatically = false
        s.setSupportMultipleWindows(false)
        s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        s.cacheMode = WebSettings.LOAD_NO_CACHE
        s.safeBrowsingEnabled = false
        s.textZoom = 100
        s.setSupportZoom(false)
        s.builtInZoomControls = false
        s.displayZoomControls = false
        s.mediaPlaybackRequiresUserGesture = true
        if (Build.VERSION.SDK_INT >= 33) s.isAlgorithmicDarkeningAllowed = false // the page themes itself (setTheme)
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        overScrollMode = View.OVER_SCROLL_NEVER
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        isLongClickable = true // text selection handles (the page draws its own selection)
        setBackgroundColor(bg)
        webViewClient = Client()
        webChromeClient = Chrome()
    }

    /** The deprecated (still honoured on older WebViews) switches, all off. */
    @Suppress("DEPRECATION")
    private fun legacyOff(s: WebSettings) {
        s.allowFileAccessFromFileURLs = false
        s.allowUniversalAccessFromFileURLs = false
        s.databaseEnabled = false
        s.saveFormData = false
    }

    /** D-2: the sealed page from the APK. [html] is the asset's text. */
    fun loadEditor(html: String) {
        pageFinishedOnce = false
        mainFrameFailed = false
        mainDocArmed = true
        loadDataWithBaseURL(BASE_URL, html, "text/html", "utf-8", null)
    }

    /**
     * ime05 (NEXT_0.5 P02-W): the WebView builds its InputConnection and fills [outAttrs] exactly as before (EditorInfo is
     * only read — inputType / imeOptions for the content-free `ic on` line — never changed). A null (Chromium's first,
     * delayed answer, or nothing editable focused) is returned as is; a connection is handed to the IME wrapped in
     * [GuardedConnection]. Chromium calls this on the UI thread (also from its IME proxy view).
     */
    override fun onCreateInputConnection(outAttrs: EditorInfo?): InputConnection? {
        val ic = super.onCreateInputConnection(outAttrs)
        if (ic == null) { imeTotals.connection(false); return null }
        // ed10 (N-5): per-Enter / per-region lines only in a debuggable build; release keeps `ic on` + `totals`
        val guard = ImeGuard(imeTotals, perKey = debuggable(context)) { line -> Log.i(IME_TAG, line) }
        guard.opened(outAttrs?.inputType ?: 0, outAttrs?.imeOptions ?: 0)
        return GuardedConnection(ic, guard)
    }

    /**
     * ime05: the WebView's own InputConnection; InputConnectionWrapper forwards every call unchanged (not mutable). These
     * overrides only tell [guard] what the IME did, and before an Enter (key DOWN, a line-break commit, an Enter-type editor
     * action) end an open composition first: `super.finishComposingText()` goes straight to the WebView, then the Enter
     * itself is forwarded unchanged — never a second Enter, never a dropped one. The IME calls these on the WebView's IME
     * thread (getHandler() is the target's); [ImeGuard] is synchronized and never calls back. Nothing here reads, keeps or
     * logs text: only isEnterText's yes/no, and emptiness of a composing text / region.
     */
    private class GuardedConnection(target: InputConnection, private val guard: ImeGuard) : InputConnectionWrapper(target, false) {
        override fun sendKeyEvent(event: KeyEvent?): Boolean {
            if (event != null) {
                val a = event.action
                if (ImeGuard.isEnterKeyCode(event.keyCode) && (a == KeyEvent.ACTION_DOWN || a == KeyEvent.ACTION_UP)) {
                    if (guard.enterKey(a == KeyEvent.ACTION_DOWN) == ImeGuard.Act.FINISH_FIRST) super.finishComposingText()
                } else guard.otherKey()
            }
            return super.sendKeyEvent(event)
        }

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            if (!ImeGuard.isEnterText(text)) guard.commit()
            else if (guard.enterCommit() == ImeGuard.Act.FINISH_FIRST) super.finishComposingText()
            return super.commitText(text, newCursorPosition)
        }

        override fun commitText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean {
            if (!ImeGuard.isEnterText(text)) guard.commit()
            else if (guard.enterCommit() == ImeGuard.Act.FINISH_FIRST) super.finishComposingText()
            return super.commitText(text, newCursorPosition, textAttribute)
        }

        override fun performEditorAction(editorAction: Int): Boolean {
            if (ImeGuard.isEnterAction(editorAction) && guard.enterAction() == ImeGuard.Act.FINISH_FIRST) super.finishComposingText()
            return super.performEditorAction(editorAction)
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            guard.composingText(text.isNullOrEmpty())
            return super.setComposingText(text, newCursorPosition)
        }

        override fun setComposingText(text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean {
            guard.composingText(text.isEmpty())
            return super.setComposingText(text, newCursorPosition, textAttribute)
        }

        override fun setComposingRegion(start: Int, end: Int): Boolean {
            guard.composingRegion(start == end)
            return super.setComposingRegion(start, end)
        }

        override fun setComposingRegion(start: Int, end: Int, textAttribute: TextAttribute?): Boolean {
            guard.composingRegion(start == end)
            return super.setComposingRegion(start, end, textAttribute)
        }

        override fun finishComposingText(): Boolean {
            guard.finish()
            return super.finishComposingText()
        }

        override fun commitCompletion(text: CompletionInfo?): Boolean {
            guard.commit()
            return super.commitCompletion(text)
        }

        override fun replaceText(start: Int, end: Int, text: CharSequence, newCursorPosition: Int, textAttribute: TextAttribute?): Boolean {
            guard.replace()
            return super.replaceText(start, end, text, newCursorPosition, textAttribute)
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            guard.delete()
            return super.deleteSurroundingText(beforeLength, afterLength)
        }

        override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
            guard.delete()
            return super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
        }

        override fun setSelection(start: Int, end: Int): Boolean {
            guard.selection()
            return super.setSelection(start, end)
        }

        override fun closeConnection() {
            guard.close()
            super.closeConnection()
        }
    }

    /** Count + log the counters (numbers only), then destroy. Safe to call twice. */
    fun destroySealed(reason: String) {
        if (!dead) Log.i(LOG_TAG, "webview $reason: blocked=${blocked.get()} refusedNav=${refusedNav.get()} mainDoc=${mainDocPassed.get()}")
        if (!imeTotalsLogged) { imeTotalsLogged = true; Log.i(IME_TAG, imeTotals.line()) }
        dead = true
        events = null
        try { stopLoading() } catch (_: Throwable) { }
        try { (parent as? android.view.ViewGroup)?.removeView(this) } catch (_: Throwable) { }
        try { destroy() } catch (_: Throwable) { }
        wrapper.baseContext = wrapper.applicationContext
    }

    private inner class Client : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            // RC14-E01: our own document only — main frame, GET, data: scheme, once per loadEditor().
            if (mainDocArmed && request.isForMainFrame && "GET".equals(request.method, ignoreCase = true) &&
                "data".equals(request.url?.scheme, ignoreCase = true)) {
                mainDocArmed = false
                mainDocPassed.incrementAndGet()
                return null
            }
            // Everything else: the page is inline, so any request at all is unexpected. Never logged by URL.
            blocked.incrementAndGet()
            return WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            refusedNav.incrementAndGet(); return true
        }

        @Deprecated("pre-24 overload; kept so no path can navigate")
        override fun shouldOverrideUrlLoading(view: WebView, url: String?): Boolean { refusedNav.incrementAndGet(); return true }

        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) { }

        override fun onPageFinished(view: WebView, url: String?) {
            if (dead || pageFinishedOnce) return
            pageFinishedOnce = true
            if (mainFrameFailed) events?.onLoadFailed(this@SealedWebView) else events?.onPageFinished(this@SealedWebView)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
            if (request.isForMainFrame) { mainFrameFailed = true; Log.i(LOG_TAG, "page load failed: code=${error.errorCode}") }
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
            if (request.isForMainFrame) { mainFrameFailed = true; Log.i(LOG_TAG, "page load failed: http=${errorResponse.statusCode}") }
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            // Never crash the app: report, and let the screen build a fresh view (this one can't be used again).
            val crashed = detail.didCrash()
            Log.i(LOG_TAG, "render process gone: crashed=$crashed blocked=${blocked.get()}")
            dead = true
            val ev = events
            events = null
            post { ev?.onRenderGone(this@SealedWebView, crashed) }
            return true
        }
    }

    private inner class Chrome : WebChromeClient() {
        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean {
            refusedNav.incrementAndGet(); return false
        }
        override fun onConsoleMessage(consoleMessage: android.webkit.ConsoleMessage?): Boolean = true // swallow: never logged
        override fun onJsAlert(view: WebView?, url: String?, message: String?, result: android.webkit.JsResult?): Boolean { result?.cancel(); return true }
        override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: android.webkit.JsResult?): Boolean { result?.cancel(); return true }
        override fun onJsPrompt(view: WebView?, url: String?, message: String?, defaultValue: String?, result: android.webkit.JsPromptResult?): Boolean { result?.cancel(); return true }
        override fun onJsBeforeUnload(view: WebView?, url: String?, message: String?, result: android.webkit.JsResult?): Boolean { result?.confirm(); return true }
        override fun onPermissionRequest(request: android.webkit.PermissionRequest?) { request?.deny() }
        override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: android.webkit.GeolocationPermissions.Callback?) {
            callback?.invoke(origin, false, false)
        }
        override fun onShowFileChooser(webView: WebView?, filePathCallback: android.webkit.ValueCallback<Array<Uri>>?,
                                       fileChooserParams: FileChooserParams?): Boolean { filePathCallback?.onReceiveValue(null); return true }
    }

    companion object {
        const val LOG_TAG = "ConsoluEditor"
        /** ime05: the content-free IME diagnostics (ImeGuard's lines: kinds, booleans, counters). */
        const val IME_TAG = "ConsoluIme"
        const val BASE_URL = "https://editor.consolu.invalid/"
        const val ORIGIN = "https://editor.consolu.invalid"
        const val ASSET = "editor/editor.html"

        /** Web contents debugging only in a debuggable build (tools/build_apk.sh refuses debuggable APKs, so: never shipped). */
        fun debuggable(c: Context): Boolean = (c.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

        /** Every D-3 setting with its value, for the lane report / QA (no runtime meaning). */
        val SETTINGS_REPORT = listOf(
            "javaScriptEnabled=true", "allowFileAccess=false", "allowContentAccess=false", "allowFileAccessFromFileURLs=false",
            "allowUniversalAccessFromFileURLs=false", "blockNetworkLoads=true", "blockNetworkImage=true", "domStorageEnabled=false",
            "databaseEnabled=false", "geolocationEnabled=false", "javaScriptCanOpenWindowsAutomatically=false",
            "supportMultipleWindows=false", "mixedContentMode=MIXED_CONTENT_NEVER_ALLOW", "cacheMode=LOAD_NO_CACHE",
            "saveFormData=false", "safeBrowsingEnabled=false", "textZoom=100", "supportZoom=false", "builtInZoomControls=false",
            "mediaPlaybackRequiresUserGesture=true", "algorithmicDarkeningAllowed=false (API 33+)",
            "importantForAutofill=NO_EXCLUDE_DESCENDANTS", "overScrollMode=NEVER", "webContentsDebugging=FLAG_DEBUGGABLE only",
            "addJavascriptInterface=never", "shouldInterceptRequest=empty 403 for every request (counted)",
            "shouldOverrideUrlLoading=true (refused)", "onCreateWindow=false (refused)", "JS alert/confirm/prompt=cancelled",
            "permission requests=denied", "file chooser=refused", "console messages=swallowed (never logged)",
            "onCreateInputConnection=the WebView's own, wrapped (ime05 GuardedConnection; EditorInfo unchanged)",
        )

        /** Reads the sealed page from the APK; null when this build has no editor bundle. */
        fun readAsset(ctx: Context): String? = try {
            ctx.assets.open(ASSET).use { String(it.readBytes(), Charsets.UTF_8) }
        } catch (_: java.io.IOException) { null }
    }
}
