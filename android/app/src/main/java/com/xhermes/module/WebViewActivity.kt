package com.xhermes.module

import android.app.Activity
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient

class WebViewActivity : Activity() {
    private var webView: WebView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        XLog.i("WebViewActivity started successfully.")

        try {
            if (ConfigManager.enableWebViewDebugging) {
                WebView.setWebContentsDebuggingEnabled(true)
                XLog.i("WebViewActivity - WebView debugging enabled.")
            }

            val wv = WebView(this).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.databaseEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                settings.setSupportZoom(false)
                settings.builtInZoomControls = false
                settings.displayZoomControls = false
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                        return false
                    }
                }
                webChromeClient = WebChromeClient()

                try {
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                } catch (_: Throwable) {}

                setOnTouchListener { _, event ->
                    event.pointerCount > 1
                }

                val url = ConfigManager.webViewUrl.trim()
                if (url.isNotEmpty()) {
                    XLog.i("WebViewActivity - Loading URL: $url")
                    loadUrl(url)
                } else {
                    val fallbackHtml = """
                        <html>
                        <body style='background:#1C1B1F;color:#E6E1E5;display:flex;flex-direction:column;align-items:center;justify-content:center;height:100vh;margin:0;font-family:sans-serif;'>
                            <h2 style='color:#D0BCFF;'>XHermes WebView</h2>
                            <p style='color:#CAC4D0;'>Yönlendirilecek sayfa ayarlanmadı.</p>
                        </body>
                        </html>
                    """.trimIndent()
                    loadDataWithBaseURL("file:///android_asset/", fallbackHtml, "text/html", "UTF-8", null)
                }
            }
            webView = wv
            setContentView(wv)
            XLog.i("WebViewActivity - Layout set to WebView.")
        } catch (t: Throwable) {
            XLog.e("WebViewActivity - Failed to initialize layout", t)
        }
    }

    override fun onResume() {
        super.onResume()
        try {
            webView?.onResume()
            webView?.resumeTimers()
        } catch (_: Throwable) {}
    }

    override fun onPause() {
        try {
            webView?.onPause()
            webView?.pauseTimers()
        } catch (_: Throwable) {}
        super.onPause()
    }

    override fun onBackPressed() {
        val wv = webView
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        try {
            webView?.let { wv ->
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.stopLoading()
                wv.destroy()
            }
            webView = null
        } catch (_: Throwable) {}
        super.onDestroy()
    }
}
