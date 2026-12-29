package id.rifqibotz.sharelink

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import org.json.JSONObject

class MainActivity : Activity() {

    companion object {
        private const val REQ_FILE_CHOOSER = 42
        private const val REQ_PICK_FOLDER = 43
    }

    private lateinit var web: WebView
    private var fileCb: ValueCallback<Array<Uri>>? = null
    private var first = true

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = 0xFF050D0B.toInt()
        window.navigationBarColor = 0xFF050D0B.toInt()

        web = WebView(this)
        web.setBackgroundColor(0xFF050D0B.toInt())
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        WebView.setWebContentsDebuggingEnabled(true)
        web.addJavascriptInterface(Bridge(), "AndroidBridge")

        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url ?: return false
                if (url.host == "rifqibotz.github.io") return false
                startActivity(Intent(Intent.ACTION_VIEW, url))
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                fileCb?.onReceiveValue(null)
                fileCb = filePathCallback
                return try {
                    val intent = fileChooserParams!!.createIntent()
                    // createIntent() tidak mengaktifkan pilih-banyak sendiri, jadi ditambahkan di sini
                    if (fileChooserParams.mode == FileChooserParams.MODE_OPEN_MULTIPLE) intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    startActivityForResult(intent, REQ_FILE_CHOOSER)
                    true
                } catch (e: Exception) {
                    fileCb = null
                    false
                }
            }
        }

        setContentView(web)
        web.clearCache(true) // cache HTTP saja; localStorage (data sesi) tidak tersentuh
        web.loadUrl(APP_URL)

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_FILE_CHOOSER) {
            fileCb?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data))
            fileCb = null
        } else if (requestCode == REQ_PICK_FOLDER) {
            if (resultCode == RESULT_OK && data?.data != null) {
                try {
                    val label = ExportStorage.saveTreeUri(this, data.data!!, data.flags)
                    notifyFolderResult(true, label, "")
                } catch (e: Exception) {
                    notifyFolderResult(false, "", "Gagal menyimpan izin folder.")
                }
            } else {
                notifyFolderResult(false, "", "")
            }
        } else {
            super.onActivityResult(requestCode, resultCode, data)
        }
    }

    override fun onResume() {
        super.onResume()
        BubbleService.instance?.onAppForeground(true)
        if (!first && BubbleService.dirty) {
            BubbleService.dirty = false
            web.reload() // ambil data terbaru hasil tap dari gelembung
        }
        first = false
    }

    override fun onPause() {
        super.onPause()
        BubbleService.instance?.onAppForeground(false)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    private fun notifyFolderResult(ok: Boolean, label: String, err: String) {
        val js = "window.onAndroidExportFolder && window.onAndroidExportFolder($ok, ${JSONObject.quote(label)}, ${JSONObject.quote(err)})"
        web.post { web.evaluateJavascript(js, null) }
    }

    inner class Bridge {
        @JavascriptInterface
        fun isBubbleEnabled(): Boolean = BubbleService.instance != null

        /** Muat ulang tampilan ke versi terbaru tanpa menghapus data (localStorage tidak disentuh). */
        @JavascriptInterface
        fun refreshApp() {
            runOnUiThread {
                web.clearCache(true)
                BubbleService.instance?.reloadEngine()
                web.loadUrl(APP_URL)
                Toast.makeText(this@MainActivity, "Memuat versi terbaru. Data tidak dihapus.", Toast.LENGTH_SHORT).show()
            }
        }

        @JavascriptInterface
        fun hasOverlayPermission(): Boolean = Settings.canDrawOverlays(this@MainActivity)

        @JavascriptInterface
        fun setBubble(on: Boolean): String {
            if (!on) {
                BubbleService.stop(this@MainActivity)
                return "off"
            }
            if (!Settings.canDrawOverlays(this@MainActivity)) {
                runOnUiThread {
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                    )
                }
                return "need_permission"
            }
            runOnUiThread { BubbleService.start(this@MainActivity) }
            return "on"
        }

        @JavascriptInterface
        fun getExportFolder(): String = ExportStorage.getExportFolder(this@MainActivity)

        @JavascriptInterface
        fun pickExportFolder() {
            runOnUiThread {
                try {
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                        addFlags(
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
                        )
                        ExportStorage.savedTreeUri(this@MainActivity)?.let { prev ->
                            runCatching {
                                val docUri = DocumentsContract.buildDocumentUriUsingTree(prev, DocumentsContract.getTreeDocumentId(prev))
                                putExtra(DocumentsContract.EXTRA_INITIAL_URI, docUri)
                            }
                        }
                    }
                    startActivityForResult(intent, REQ_PICK_FOLDER)
                } catch (e: Exception) {
                    notifyFolderResult(false, "", "Tidak bisa membuka pemilih folder.")
                }
            }
        }

        @JavascriptInterface
        fun clearExportFolder(): Boolean = ExportStorage.clearExportFolder(this@MainActivity)

        @JavascriptInterface
        fun saveExportFile(name: String, content: String, overwrite: Boolean, autoMode: Boolean): String =
            ExportStorage.saveExportFile(this@MainActivity, name, content, overwrite, autoMode)

        @JavascriptInterface
        fun saveFile(name: String, content: String): Boolean = try {
            val res = JSONObject(saveExportFile(name, content, false, false))
            res.optBoolean("ok", false)
        } catch (e: Exception) {
            false
        }
    }
}
