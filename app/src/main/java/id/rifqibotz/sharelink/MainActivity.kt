package id.rifqibotz.sharelink

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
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
        private const val PREF_EXPORT = "export"
        private const val KEY_TREE_URI = "tree_uri"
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
                val uri = data.data!!
                val rw = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                val flags = (data.flags and rw).let { if (it != 0) it else rw }
                try {
                    contentResolver.takePersistableUriPermission(uri, flags)
                    val prevRaw = exportPrefs().getString(KEY_TREE_URI, null)
                    if (prevRaw != null && prevRaw != uri.toString()) {
                        runCatching { contentResolver.releasePersistableUriPermission(Uri.parse(prevRaw), rw) }
                    }
                    exportPrefs().edit().putString(KEY_TREE_URI, uri.toString()).apply()
                    notifyFolderResult(true, folderLabel(uri), "")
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

    private fun exportPrefs() = getSharedPreferences(PREF_EXPORT, Context.MODE_PRIVATE)

    private fun savedTreeUri(): Uri? {
        val raw = exportPrefs().getString(KEY_TREE_URI, null) ?: return null
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        val ok = contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
        if (!ok) {
            exportPrefs().edit().remove(KEY_TREE_URI).apply()
            return null
        }
        return uri
    }

    private fun folderLabel(uri: Uri): String {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
            ?: return uri.lastPathSegment ?: "Folder pilihan"
        if (uri.authority == "com.android.externalstorage.documents") {
            val idx = docId.indexOf(':')
            if (idx >= 0) {
                val vol = docId.substring(0, idx)
                val sub = docId.substring(idx + 1).trim('/')
                val root = if (vol == "primary") "Penyimpanan Internal" else "Kartu SD ($vol)"
                return if (sub.isEmpty()) root else "$root/$sub"
            }
        }
        val name = runCatching {
            val docUri = DocumentsContract.buildDocumentUriUsingTree(uri, docId)
            contentResolver.query(docUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
        return name?.takeIf { it.isNotBlank() } ?: docId
    }

    private fun notifyFolderResult(ok: Boolean, label: String, err: String) {
        val js = "window.onAndroidExportFolder && window.onAndroidExportFolder($ok, ${JSONObject.quote(label)}, ${JSONObject.quote(err)})"
        web.post { web.evaluateJavascript(js, null) }
    }

    private fun findChildDoc(treeUri: Uri, parentDocId: String, name: String): Uri? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        contentResolver.query(childrenUri, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                if (c.getString(1) == name) {
                    return DocumentsContract.buildDocumentUriUsingTree(treeUri, c.getString(0))
                }
            }
        }
        return null
    }

    private fun writeToTreeFolder(treeUri: Uri, name: String, content: String, overwrite: Boolean) {
        val parentDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (overwrite) {
            val existing = findChildDoc(treeUri, parentDocId, name)
            if (existing != null) {
                val wrote = runCatching {
                    contentResolver.openOutputStream(existing, "wt")!!.use { it.write(bytes) }
                }.isSuccess
                if (wrote) return
                runCatching { DocumentsContract.deleteDocument(contentResolver, existing) }
            }
        }
        val docUri = DocumentsContract.createDocument(contentResolver, parentDocUri, "application/json", name)
            ?: throw IllegalStateException("Gagal membuat file di folder pilihan.")
        contentResolver.openOutputStream(docUri, "w")!!.use { it.write(bytes) }
    }

    private fun writeToDownloads(name: String, content: String, overwrite: Boolean) {
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (overwrite) {
            val sel = "${MediaStore.Downloads.DISPLAY_NAME}=? AND ${MediaStore.Downloads.RELATIVE_PATH} LIKE ?"
            val args = arrayOf(name, "${Environment.DIRECTORY_DOWNLOADS}%")
            val existingId = contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Downloads._ID),
                sel,
                args,
                null
            )?.use { c -> if (c.moveToFirst()) c.getLong(0) else null }
            if (existingId != null) {
                val existingUri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, existingId)
                val wrote = runCatching {
                    contentResolver.openOutputStream(existingUri, "wt")!!.use { it.write(bytes) }
                }.isSuccess
                if (wrote) return
                runCatching { contentResolver.delete(existingUri, null, null) }
            }
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "application/json")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Gagal membuat file di folder Download.")
        contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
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
        fun getExportFolder(): String = savedTreeUri()?.let { folderLabel(it) } ?: ""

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
                        savedTreeUri()?.let { prev ->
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
        fun clearExportFolder(): Boolean {
            val raw = exportPrefs().getString(KEY_TREE_URI, null)
            if (raw != null) {
                runCatching {
                    val rw = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    contentResolver.releasePersistableUriPermission(Uri.parse(raw), rw)
                }
            }
            exportPrefs().edit().remove(KEY_TREE_URI).apply()
            return true
        }

        @JavascriptInterface
        fun saveExportFile(name: String, content: String, overwrite: Boolean, autoMode: Boolean): String {
            val tree = savedTreeUri()
            return try {
                val where = if (tree != null) {
                    writeToTreeFolder(tree, name, content, overwrite)
                    folderLabel(tree)
                } else {
                    writeToDownloads(name, content, overwrite)
                    "Folder Download"
                }
                runOnUiThread {
                    val msg = if (autoMode) "Cadangan otomatis tersimpan di $where: $name" else "Tersimpan di $where: $name"
                    Toast.makeText(this@MainActivity, msg, if (autoMode) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show()
                }
                JSONObject().put("ok", true).put("where", where).toString()
            } catch (e: Exception) {
                JSONObject().put("ok", false).put("error", e.message ?: "Gagal menyimpan file.").toString()
            }
        }

        @JavascriptInterface
        fun saveFile(name: String, content: String): Boolean = try {
            val res = JSONObject(saveExportFile(name, content, false, false))
            res.optBoolean("ok", false)
        } catch (e: Exception) {
            false
        }
    }
}
