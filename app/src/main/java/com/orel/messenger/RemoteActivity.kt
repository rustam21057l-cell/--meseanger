package com.orel.messenger

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.SslErrorHandler
import android.net.http.SslError
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast

/**
 * Remote UI shell. Web UI can be deployed independently; native Compose remains
 * available as a complete fallback for calls, media capture and other native flows.
 */
class RemoteActivity : Activity() {
    private lateinit var webView: WebView

    companion object {
        private const val APP_HOST = "rustam21057l-cell.github.io"
        private const val APP_URL = "https://rustam21057l-cell.github.io/--meseanger/"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(8, 19, 29)
        window.navigationBarColor = Color.rgb(8, 19, 29)

        webView = WebView(this)
        webView.setBackgroundColor(Color.rgb(8, 19, 29))
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            cacheMode = WebSettings.LOAD_NO_CACHE
            allowFileAccess = false
            allowContentAccess = true
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) safeBrowsingEnabled = true
        }
        webView.addJavascriptInterface(RemoteBridge(), "OrelAndroid")
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                if (uri.scheme == "https" && uri.host == APP_HOST && uri.path.orEmpty().startsWith("/--meseanger/")) return false
                if (uri.scheme == "http" || uri.scheme == "https") {
                    try { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                    catch (_: Exception) { Toast.makeText(this@RemoteActivity, "Не удалось открыть ссылку", Toast.LENGTH_SHORT).show() }
                }
                return true
            }

            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                handler.cancel()
                showError("Не удалось проверить защищённое соединение. Проверь дату, время и обновление Android System WebView.")
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) showError("Не удалось загрузить ОРЁЛ. Проверь интернет и попробуй ещё раз.")
            }

            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                showError("Android System WebView остановился. Обнови его и нажми «Повторить».")
                return true
            }
        }
        setContentView(webView)
        if (savedInstanceState == null) webView.loadUrl(APP_URL) else webView.restoreState(savedInstanceState)
    }

    private fun showError(message: String) {
        val safe = org.json.JSONObject.quote(message)
        val html = """<!doctype html><html lang="ru"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><body style="margin:0;background:#08131d;color:#eef7fb;font:16px system-ui;min-height:100vh;display:grid;place-items:center;text-align:center"><main style="padding:28px;max-width:360px"><h1>ОРЁЛ</h1><p id="msg"></p><button onclick="OrelAndroid.retry()" style="padding:13px 22px;border:0;border-radius:14px;background:#67dccb;color:#071820;font-weight:700">Повторить</button><p><button onclick="OrelAndroid.openNative()" style="padding:12px;border:1px solid #416070;border-radius:12px;background:#112332;color:white">Открыть полный режим</button></p></main><script>document.getElementById('msg').textContent=$safe;</script></body></html>"""
        webView.loadDataWithBaseURL(APP_URL, html, "text/html", "UTF-8", null)
    }

    inner class RemoteBridge {
        @JavascriptInterface fun openNative() {
            runOnUiThread { startActivity(Intent(this@RemoteActivity, MainActivity::class.java)) }
        }
        @JavascriptInterface fun retry() {
            runOnUiThread { webView.loadUrl(APP_URL) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        webView.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        webView.removeJavascriptInterface("OrelAndroid")
        webView.stopLoading()
        webView.destroy()
        super.onDestroy()
    }
}
