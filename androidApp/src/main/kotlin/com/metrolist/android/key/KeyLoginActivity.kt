package com.metrolist.android.key

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.metrolist.android.R
import com.metrolist.android.ui.screens.AuthData
import com.metrolist.android.ui.screens.LoginJsInterface
import com.metrolist.android.ui.screens.LoginNavigationAction
import com.metrolist.android.ui.screens.awaitLoginAuthData
import com.metrolist.android.ui.screens.configureForLogin
import com.metrolist.android.ui.screens.disposeLoginWebView
import com.metrolist.android.ui.screens.loginNavigationAction
import com.metrolist.android.xray.MouseMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * CT07 fork: YouTube sign-in page for the keypad build, which has no Compose login screen. Runs in its own `:login`
 * process (Chromium cannot unload; the process exits when this screen closes) and only extracts the session: cookie and
 * ytcfg from music.youtube.com go back to [KeyActivity], which checks accounts and saves the credentials in the main
 * process. The firmware cursor is on while this screen is shown (Google's forms do not work with D-pad focus).
 * Left soft key: finish sign-in on music.youtube.com; right soft key: back.
 */
class KeyLoginActivity : Activity() {
    companion object {
        /** Sign-in page of one channel (account choice); without it the Google sign-in starts from clean cookies. */
        const val EXTRA_URL = "url"
        const val RESULT_COOKIE = "cookie"
        const val RESULT_VISITOR_DATA = "visitorData"
        const val RESULT_DATA_SYNC_ID = "dataSyncId"
        const val RESULT_AUTH_USER = "authUser"

        private const val SIGN_IN_URL = "https://accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fmusic.youtube.com"

        private fun isMusicUrl(url: String?): Boolean =
            url?.let(Uri::parse)?.let { it.scheme == "https" && it.host == "music.youtube.com" } == true
    }

    private val scope = MainScope()
    private val js = LoginJsInterface()
    private var extracting = false
    private var onYouTubeMusic = false
    private lateinit var web: WebView
    private lateinit var status: TextView
    private lateinit var leftKey: TextView

    @SuppressLint("JavascriptInterface")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web =
            WebView(this).apply {
                settings.configureForLogin(WebSettings.getDefaultUserAgent(this@KeyLoginActivity))
                // Popups (window.open) load in this view; the navigation rules below still apply.
                settings.setSupportMultipleWindows(false)
                webViewClient = Client()
                addJavascriptInterface(js, "Android")
            }
        status =
            TextView(this).apply {
                setTextColor(Color.WHITE)
                setBackgroundColor(0xCC000000.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                gravity = Gravity.CENTER
                setPadding(16, 16, 16, 16)
            }
        leftKey = softKey(Gravity.START)
        val bar =
            LinearLayout(this).apply {
                setBackgroundColor(Color.BLACK)
                addView(leftKey, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(
                    softKey(Gravity.END).apply { setText(R.string.back) },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                )
            }
        val page =
            FrameLayout(this).apply {
                addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                addView(
                    status,
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER),
                )
            }
        setContentView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(page, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
                addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            },
        )
        showStatus(getString(R.string.keypad_login_loading))
        updateSoftKeys()
        val channelUrl = intent.getStringExtra(EXTRA_URL)
        if (channelUrl != null) {
            web.loadUrl(channelUrl)
        } else {
            // A new sign-in starts clean; this also drops the cookies of an account signed out in the Key UI.
            CookieManager.getInstance().removeAllCookies {
                runCatching { WebStorage.getInstance().deleteAllData() }
                if (!isDestroyed) web.loadUrl(SIGN_IN_URL)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        MouseMode.addSelf(this)
    }

    override fun onPause() {
        MouseMode.removeSelf(this)
        super.onPause()
    }

    override fun onDestroy() {
        scope.cancel()
        CookieManager.getInstance().flush()
        web.disposeLoginWebView()
        super.onDestroy()
        // This process only hosts the sign-in WebView; leaving it would keep Chromium (~45 MB) resident.
        Handler(Looper.getMainLooper()).post { Process.killProcess(Process.myPid()) }
    }

    override fun onKeyUp(
        keyCode: Int,
        event: KeyEvent,
    ): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SOFT_LEFT -> {
                if (canFinishManually()) onMusicPage(web.url)
                return true
            }

            KeyEvent.KEYCODE_BACK -> {
                if (!extracting && web.canGoBack()) web.goBack() else finish()
                return true
            }
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onKeyDown(
        keyCode: Int,
        event: KeyEvent,
    ): Boolean =
        keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_SOFT_LEFT || keyCode == KeyEvent.KEYCODE_BACK ||
            super.onKeyDown(keyCode, event)

    private fun softKey(side: Int) =
        TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = side or Gravity.CENTER_VERTICAL
            setPadding(8, 6, 8, 6)
        }

    private fun canFinishManually() = !extracting && onYouTubeMusic

    private fun updateSoftKeys() {
        leftKey.text = if (canFinishManually()) getString(R.string.complete_sign_in) else ""
    }

    private fun showStatus(text: String?) {
        status.text = text
        status.visibility = if (text.isNullOrEmpty()) TextView.GONE else TextView.VISIBLE
    }

    private fun fail(message: String) {
        extracting = false
        showStatus(null)
        updateSoftKeys()
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    /** Single-page navigation into YouTube Music may never finish a page load, so the left soft key can finish it too. */
    private fun onMusicPage(url: String?) {
        if (!isMusicUrl(url) || extracting) return
        extracting = true
        updateSoftKeys()
        showStatus(getString(R.string.keypad_login_loading))
        scope.launch {
            val auth = extractAuthData() ?: return@launch fail(getString(R.string.authentication_data_extraction_failed))
            setResult(
                RESULT_OK,
                Intent()
                    .putExtra(RESULT_COOKIE, auth.cookie)
                    .putExtra(RESULT_VISITOR_DATA, auth.visitorData)
                    .putExtra(RESULT_DATA_SYNC_ID, auth.dataSyncId)
                    .putExtra(RESULT_AUTH_USER, auth.authUser),
            )
            finish()
        }
    }

    private suspend fun extractAuthData(): AuthData? {
        val cookie = CookieManager.getInstance().getCookie(web.url)
        val visitor = CompletableDeferred<String?>()
        val dataSyncId = CompletableDeferred<String?>()
        val authUser = CompletableDeferred<String?>()
        js.onVisitorDataReceived = { if (!visitor.isCompleted) visitor.complete(it) }
        js.onDataSyncIdReceived = { if (!dataSyncId.isCompleted) dataSyncId.complete(it) }
        js.onAuthUserReceived = { if (!authUser.isCompleted) authUser.complete(it) }
        return try {
            web.loadUrl("javascript:Android.onRetrieveVisitorData(window.yt && window.yt.config_ ? window.yt.config_.VISITOR_DATA : null)")
            web.loadUrl("javascript:Android.onRetrieveDataSyncId(window.yt && window.yt.config_ ? window.yt.config_.DATASYNC_ID : null)")
            web.loadUrl("javascript:Android.onRetrieveAuthUser(window.yt && window.yt.config_ ? window.yt.config_.SESSION_INDEX : null)")
            awaitLoginAuthData(cookie, visitor, dataSyncId, authUser)
        } finally {
            js.onVisitorDataReceived = null
            js.onDataSyncIdReceived = null
            js.onAuthUserReceived = null
        }
    }

    private inner class Client : WebViewClient() {
        override fun onPageFinished(
            view: WebView,
            url: String?,
        ) {
            if (!extracting) showStatus(null)
            onYouTubeMusic = isMusicUrl(url)
            updateSoftKeys()
            onMusicPage(url)
        }

        override fun doUpdateVisitedHistory(
            view: WebView,
            url: String?,
            isReload: Boolean,
        ) {
            super.doUpdateVisitedHistory(view, url, isReload)
            onYouTubeMusic = isMusicUrl(url)
            updateSoftKeys()
        }

        override fun onReceivedError(
            view: WebView,
            request: WebResourceRequest?,
            error: WebResourceError,
        ) {
            super.onReceivedError(view, request, error)
            if (request?.isForMainFrame == true) fail(getString(R.string.page_load_failed_with_error, error.description))
        }

        override fun shouldOverrideUrlLoading(
            view: WebView,
            request: WebResourceRequest,
        ): Boolean {
            if (!request.isForMainFrame) return false
            val uri = request.url
            return loginNavigationAction(uri.toString(), uri.scheme, isPopup = false) != LoginNavigationAction.LOAD_IN_CURRENT_WEBVIEW
        }
    }
}
