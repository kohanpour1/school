package ir.boshra.school

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.content.ContentValues
import android.provider.MediaStore
import android.webkit.JavascriptInterface
import android.widget.FrameLayout
import org.json.JSONObject
import java.net.URL
import java.net.HttpURLConnection
import android.util.Base64
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import ir.cafebazaar.poolakey.Connection
import ir.cafebazaar.poolakey.ConnectionState
import ir.cafebazaar.poolakey.Payment
import ir.cafebazaar.poolakey.config.PaymentConfiguration
import ir.cafebazaar.poolakey.config.SecurityCheck
import ir.cafebazaar.poolakey.request.PurchaseRequest

class MainActivity : AppCompatActivity() {
    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    private lateinit var payment: Payment
    private var paymentConnection: Connection? = null
    private var bazaarConnected = false

    companion object {
        private const val RSA_KEY =
            "MIHNMA0GCSqGSIb3DQEBAQUAA4G7ADCBtwKBrwCkgBPahw+mOn25Y0MgFQKpHDYkDzxEEmd1zU3YKj2E2w+puFbyVm2eFVIZAXknQiaS0ubjQPEDzAIwIX/p/G6ZTabgsLp70Kzxs9eH1KBpt5tTlIH0HGpbtGV50WK3uQ+A0VOPCV+jzxkp4lAY7frlgbvoz6wjGt1gUxnYDQROlVbC71cmWtYXq1H3bpMUyS+LQvOvkDpP4K9SeANlZvI1Jfir3eFRdt/Qruvw4CcCAwEAAQ=="
        const val SKU_ADMIN_UNLOCK = "admin_unlock"
        private const val PREFS = "boshra_billing"
        private const val KEY_UNLOCKED = "admin_unlocked"
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, true)
        val root = FrameLayout(this)
        webView = WebView(this)
        root.addView(
            webView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.setPadding(0, 0, 0, nav.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(root)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            useWideViewPort = true
            loadWithOverviewMode = true
        }
        webView.addJavascriptInterface(BazaarBridge(), "BazaarBridge")
        webView.addJavascriptInterface(SmsBridge(), "SmsBridge")
        webView.addJavascriptInterface(FileBridge(), "FileBridge")
        webView.addJavascriptInterface(SyncBridge(), "SyncBridge")
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                injectUnlockState()
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback
                val intent = fileChooserParams?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                }
                try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(intent, 1001)
                } catch (e: Exception) {
                    this@MainActivity.filePathCallback = null
                    return false
                }
                return true
            }
        }

        setupPoolakey()
        webView.loadUrl("file:///android_asset/www/index.html")
    }

    private fun setupPoolakey() {
        val securityCheck = SecurityCheck.Enable(rsaPublicKey = RSA_KEY)
        val paymentConfig = PaymentConfiguration(localSecurityCheck = securityCheck)
        payment = Payment(context = this, config = paymentConfig)
        paymentConnection = payment.connect {
            connectionSucceed {
                bazaarConnected = true
                queryOwnedPurchases()
            }
            connectionFailed {
                bazaarConnected = false
            }
            disconnected {
                bazaarConnected = false
            }
        }
    }

    private fun queryOwnedPurchases() {
        payment.getPurchasedProducts {
            querySucceed { list ->
                val owned = list.any { it.productId == SKU_ADMIN_UNLOCK }
                if (owned) setUnlocked(true)
                injectUnlockState()
            }
            queryFailed {
                injectUnlockState()
            }
        }
    }

    private fun isUnlocked(): Boolean =
        getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_UNLOCKED, false)

    private fun setUnlocked(v: Boolean) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_UNLOCKED, v).apply()
    }

    private fun injectUnlockState() {
        val unlocked = isUnlocked()
        val js = "window.__bazaarUnlocked=" + unlocked + ";" +
            "window.__bazaarConnected=" + bazaarConnected + ";" +
            "if(typeof window.onBazaarUnlock==='function'){try{window.onBazaarUnlock(" + unlocked + ");}catch(e){}}"
        webView.post {
            webView.evaluateJavascript(js, null)
        }
    }

    fun purchaseAdmin() {
        if (!bazaarConnected) {
            webView.post {
                webView.evaluateJavascript("if(typeof toast==='function')toast('بازار در دسترس نیست');", null)
            }
            return
        }
        if (isUnlocked()) {
            injectUnlockState()
            return
        }
        val request = PurchaseRequest(productId = SKU_ADMIN_UNLOCK)
        payment.purchaseProduct(activityResultRegistry, request) {
            purchaseSucceed {
                setUnlocked(true)
                injectUnlockState()
                webView.post {
                    webView.evaluateJavascript("if(typeof toast==='function')toast('خرید موفق — بخش ادمین باز شد');", null)
                }
            }
            purchaseCanceled {
                webView.post {
                    webView.evaluateJavascript("if(typeof toast==='function')toast('خرید لغو شد');", null)
                }
            }
            purchaseFailed {
                webView.post {
                    webView.evaluateJavascript("if(typeof toast==='function')toast('خطا در خرید');", null)
                }
            }
        }
    }

    inner class BazaarBridge {
        @JavascriptInterface
        fun isAdminUnlocked(): Boolean = isUnlocked()

        @JavascriptInterface
        fun isBazaarConnected(): Boolean = bazaarConnected

        @JavascriptInterface
        fun purchaseAdmin() {
            runOnUiThread { this@MainActivity.purchaseAdmin() }
        }

        @JavascriptInterface
        fun sku(): String = SKU_ADMIN_UNLOCK
    }

    inner class SmsBridge {
        @JavascriptInterface
        fun sendBulk(json: String) {
            Thread {
                var code = 0
                var body = ""
                try {
                    val req = JSONObject(json)
                    val conn = URL("https://api.sms.ir/v1/send/bulk").openConnection() as HttpURLConnection
                    conn.requestMethod = "POST"
                    conn.connectTimeout = 20000
                    conn.readTimeout = 20000
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    conn.setRequestProperty("Accept", "application/json")
                    conn.setRequestProperty("X-API-KEY", req.optString("apiKey"))
                    val out = JSONObject()
                    out.put("lineNumber", req.optLong("lineNumber"))
                    out.put("messageText", req.optString("messageText"))
                    out.put("mobiles", req.getJSONArray("mobiles"))
                    out.put("sendDateTime", JSONObject.NULL)
                    conn.outputStream.use { it.write(out.toString().toByteArray(Charsets.UTF_8)) }
                    code = conn.responseCode
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    body = stream?.bufferedReader(Charsets.UTF_8)?.readText() ?: ""
                    conn.disconnect()
                } catch (e: Exception) {
                    code = 0
                    body = JSONObject().put("status", 0).put("message", e.message ?: "network").toString()
                }
                val b64 = Base64.encodeToString(body.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                val js = "window.__smsDone&&window.__smsDone($code,'$b64')"
                webView.post { webView.evaluateJavascript(js, null) }
            }.start()
        }
    }


    @Deprecated("kept for file chooser")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == 1001) {
            val cb = filePathCallback
            filePathCallback = null
            if (resultCode == Activity.RESULT_OK && data != null) {
                val parsed = WebChromeClient.FileChooserParams.parseResult(resultCode, data)
                cb?.onReceiveValue(parsed ?: data.data?.let { arrayOf(it) })
            } else {
                cb?.onReceiveValue(null)
            }
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    inner class FileBridge {
        @JavascriptInterface
        fun saveAndOpen(name: String, b64: String, mime: String) {
            runOnUiThread {
                try {
                    val bytes = Base64.decode(b64, Base64.DEFAULT)
                    val safe = name.replace(Regex("[\\/:*?\"<>|]"), "_")
                    val type = if (mime.isBlank()) "application/vnd.ms-excel" else mime
                    val resolver = contentResolver
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, safe)
                        put(MediaStore.MediaColumns.MIME_TYPE, type)
                        if (Build.VERSION.SDK_INT >= 29) {
                            put(MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
                            put(MediaStore.MediaColumns.IS_PENDING, 1)
                        }
                    }
                    val collection = if (Build.VERSION.SDK_INT >= 29) {
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI
                    } else {
                        MediaStore.Files.getContentUri("external")
                    }
                    val uri = resolver.insert(collection, values) ?: throw Exception("insert")
                    resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: throw Exception("stream")
                    if (Build.VERSION.SDK_INT >= 29) {
                        values.clear()
                        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                        resolver.update(uri, values, null, null)
                    }
                    val view = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, type)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    try { startActivity(Intent.createChooser(view, "باز کردن فایل")) } catch (_: Exception) {}
                    webView.evaluateJavascript("if(typeof toast==='function')toast('فایل در پوشه دانلود ذخیره و باز شد');", null)
                } catch (e: Exception) {
                    webView.evaluateJavascript("if(typeof toast==='function')toast('خطا در ذخیره فایل');", null)
                }
            }
        }
    }


    inner class SyncBridge {
        @JavascriptInterface
        fun request(method: String, url: String, body: String, token: String): String {
            return try {
                val conn = (URL(url).openConnection() as HttpURLConnection)
                val m = if (method.isBlank()) "GET" else method.uppercase()
                conn.requestMethod = m
                conn.connectTimeout = 12000
                conn.readTimeout = 20000
                conn.setRequestProperty("Accept", "application/json")
                if (token.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer $token")
                if (body.isNotBlank() && m != "GET") {
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.readText().orEmpty()
                val b64 = Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                JSONObject().put("status", code).put("b64", b64).toString()
            } catch (e: Exception) {
                JSONObject().put("status", 0).put("error", e.message ?: "network").toString()
            }
        }
    }

    override fun onDestroy() {
        paymentConnection?.disconnect()
        super.onDestroy()
    }
}
