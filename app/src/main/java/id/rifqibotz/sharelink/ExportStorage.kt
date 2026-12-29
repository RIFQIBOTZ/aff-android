package id.rifqibotz.sharelink

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.widget.Toast
import org.json.JSONObject

object ExportStorage {
    private const val PREF_EXPORT = "export"
    private const val KEY_TREE_URI = "tree_uri"
    private val mainHandler = Handler(Looper.getMainLooper())

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREF_EXPORT, Context.MODE_PRIVATE)

    fun savedTreeUri(context: Context): Uri? {
        val raw = prefs(context).getString(KEY_TREE_URI, null) ?: return null
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        val ok = context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
        if (!ok) {
            prefs(context).edit().remove(KEY_TREE_URI).apply()
            return null
        }
        return uri
    }

    fun saveTreeUri(context: Context, uri: Uri, flags: Int): String {
        val cr = context.contentResolver
        val rw = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val effectiveFlags = (flags and rw).let { if (it != 0) it else rw }
        cr.takePersistableUriPermission(uri, effectiveFlags)
        val prevRaw = prefs(context).getString(KEY_TREE_URI, null)
        if (prevRaw != null && prevRaw != uri.toString()) {
            runCatching { cr.releasePersistableUriPermission(Uri.parse(prevRaw), rw) }
        }
        prefs(context).edit().putString(KEY_TREE_URI, uri.toString()).apply()
        return folderLabel(context, uri)
    }

    fun clearExportFolder(context: Context): Boolean {
        val raw = prefs(context).getString(KEY_TREE_URI, null)
        if (raw != null) {
            runCatching {
                val rw = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                context.contentResolver.releasePersistableUriPermission(Uri.parse(raw), rw)
            }
        }
        prefs(context).edit().remove(KEY_TREE_URI).apply()
        return true
    }

    fun getExportFolder(context: Context): String =
        savedTreeUri(context)?.let { folderLabel(context, it) } ?: ""

    fun folderLabel(context: Context, uri: Uri): String {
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
            context.contentResolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()
        return name?.takeIf { it.isNotBlank() } ?: docId
    }

    private fun findChildDoc(context: Context, treeUri: Uri, parentDocId: String, name: String): Uri? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        context.contentResolver.query(childrenUri, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                if (c.getString(1) == name) {
                    return DocumentsContract.buildDocumentUriUsingTree(treeUri, c.getString(0))
                }
            }
        }
        return null
    }

    private fun writeToTreeFolder(context: Context, treeUri: Uri, name: String, content: String, overwrite: Boolean) {
        val cr = context.contentResolver
        val parentDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (overwrite) {
            val existing = findChildDoc(context, treeUri, parentDocId, name)
            if (existing != null) {
                val wrote = runCatching {
                    cr.openOutputStream(existing, "wt")!!.use { it.write(bytes) }
                }.isSuccess
                if (wrote) return
                runCatching { DocumentsContract.deleteDocument(cr, existing) }
            }
        }
        val docUri = DocumentsContract.createDocument(cr, parentDocUri, "application/json", name)
            ?: throw IllegalStateException("Gagal membuat file di folder pilihan.")
        cr.openOutputStream(docUri, "w")!!.use { it.write(bytes) }
    }

    private fun writeToDownloads(context: Context, name: String, content: String, overwrite: Boolean) {
        val cr = context.contentResolver
        val bytes = content.toByteArray(Charsets.UTF_8)
        if (overwrite) {
            val sel = "${MediaStore.Downloads.DISPLAY_NAME}=? AND ${MediaStore.Downloads.RELATIVE_PATH} LIKE ?"
            val args = arrayOf(name, "${Environment.DIRECTORY_DOWNLOADS}%")
            val existingId = cr.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Downloads._ID),
                sel,
                args,
                null
            )?.use { c -> if (c.moveToFirst()) c.getLong(0) else null }
            if (existingId != null) {
                val existingUri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, existingId)
                val wrote = runCatching {
                    cr.openOutputStream(existingUri, "wt")!!.use { it.write(bytes) }
                }.isSuccess
                if (wrote) return
                runCatching { cr.delete(existingUri, null, null) }
            }
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "application/json")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }
        val uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Gagal membuat file di folder Download.")
        cr.openOutputStream(uri)!!.use { it.write(bytes) }
    }

    fun saveExportFile(
        context: Context,
        name: String,
        content: String,
        overwrite: Boolean,
        autoMode: Boolean
    ): String {
        val appCtx = context.applicationContext
        val tree = savedTreeUri(appCtx)
        return try {
            val where = if (tree != null) {
                writeToTreeFolder(appCtx, tree, name, content, overwrite)
                folderLabel(appCtx, tree)
            } else {
                writeToDownloads(appCtx, name, content, overwrite)
                "Folder Download"
            }
            mainHandler.post {
                val msg = if (autoMode) "Cadangan otomatis tersimpan di $where: $name" else "Tersimpan di $where: $name"
                Toast.makeText(appCtx, msg, if (autoMode) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show()
            }
            JSONObject().put("ok", true).put("where", where).toString()
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", e.message ?: "Gagal menyimpan file.").toString()
        }
    }
}
