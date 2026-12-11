package com.example.vu.android.empowerplant

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.example.vu.android.BuildConfig
import com.example.vu.android.MyApplication
import com.example.vu.android.MyBaseActivity
import com.example.vu.android.R
import io.sentry.ISpan
import io.sentry.Sentry
import io.sentry.SpanStatus

/**
 * The Empower Plant React web store in a [WebView]. It demos `options.webViewTracing`: the SDK
 * writes the app's current trace as `sentry-trace` / `baggage` `<meta>` tags, and the page's
 * `@sentry/react` pageload continues it. One trace runs from the app through the web page to the
 * backend.
 */
class WebStoreActivity : MyBaseActivity() {

    companion object {
        /** The host allowed to receive the app's trace, see `MyApplication`. */
        const val HOST = "empower-plant.com"

        /**
         * Open `/products` (not `/`) so the products page is the web pageload. Only the pageload
         * continues the injected trace, and it fetches /products from the backend.
         */
        private const val PATH = "products"

        private const val TAG = "WebStore"
    }

    private lateinit var webView: WebView

    /** Spans the WebView load. The web pageload continues from it. */
    private var loadSpan: ISpan? = null
    private var loadFinished = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_web_store)
        setSupportActionBar(findViewById(R.id.web_store_toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        Sentry.setAttribute("screen", "web_store")

        webView = findViewById(R.id.webview_store)
        // The store is a React app that keeps its state in web storage.
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.webViewClient = StoreWebViewClient()

        val url = storeUrl()
        Log.i(TAG, "Loading web store: $url")
        // loadUrl() injects the active span. The SDK has just bound this activity's ui.load, so a
        // child started right before the load is the one the web pageload nests under.
        loadSpan = Sentry.getSpan()?.startChild("ui.webview.load", "webview/empower-plant")
        loadSpan?.setData("url", url)
        webView.loadUrl(url)
    }

    /** Goes back to the running store instead of recreating it. */
    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    override fun onPause() {
        // The user left. Not in onDestroy only: Android may call that seconds later, and the page
        // could finish loading until then.
        if (isFinishing) cancelLoad()
        super.onPause()
    }

    override fun onDestroy() {
        // Before super, which makes the SDK finish this activity's ui.load.
        cancelLoad()
        super.onDestroy()
        webView.destroy()
    }

    /**
     * Same query the React Native and iOS demos use: Flask backend, SE, and the app's user, so web
     * events are attributed to the same user.
     */
    private fun storeUrl(): String =
        Uri.Builder()
            .scheme("https")
            .authority(HOST)
            .appendPath(PATH)
            .appendQueryParameter("backend", "flask")
            .appendQueryParameter("se", BuildConfig.SE)
            .appendQueryParameter("userEmail", MyApplication.userEmail)
            .build()
            .toString()

    /**
     * Ends the load once. Later navigations inside the page no-op.
     *
     * The React app fetches /products and renders the list after the page has loaded, which the web
     * pageload shows. Time to full display ends here too, so it marks the page shell, not the
     * product list.
     */
    private fun finishLoad(status: SpanStatus, error: String? = null) {
        if (loadFinished) return
        loadFinished = true
        findViewById<View>(R.id.web_store_progress).visibility = View.GONE
        if (error != null) {
            Log.e(TAG, "Web store failed to load: $error")
            loadSpan?.setData("error", error)
        }
        loadSpan?.finish(status)
        Sentry.reportFullyDisplayed()
    }

    /** Ends the load if the page hasn't finished loading. The screen was never fully displayed. */
    private fun cancelLoad() {
        if (loadFinished) return
        loadFinished = true
        loadSpan?.finish(SpanStatus.CANCELLED)
    }

    private inner class StoreWebViewClient : WebViewClient() {

        override fun onPageFinished(view: WebView, url: String) {
            // Also called after a failed load, which has finished the span by then.
            finishLoad(SpanStatus.OK)
        }

        // The non-deprecated overload needs API 23 and also reports subresources. By default it
        // calls this one for the main page only.
        @Deprecated("Deprecated in Java")
        override fun onReceivedError(
            view: WebView, errorCode: Int, description: String?, failingUrl: String?
        ) {
            finishLoad(SpanStatus.INTERNAL_ERROR, description ?: "error $errorCode")
        }

        override fun onReceivedHttpError(
            view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse
        ) {
            if (request.isForMainFrame) {
                finishLoad(SpanStatus.INTERNAL_ERROR, "HTTP ${errorResponse.statusCode}")
            }
        }
    }
}
