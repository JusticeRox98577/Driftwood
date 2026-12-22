package org.oceanlive.nova.dashcam

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import java.io.File

/**
 * Where clips go, as set in [DashcamSettings.storage]:
 *  - INTERNAL (the default for now): the car's own storage, in Nova's folder
 *    (/sdcard/Android/data/org.oceanlive.nova/files/Nova Dashcam/...). No permission needed; adb can pull it.
 *    Uninstalling Nova deletes it.
 *  - USB: a folder the owner picks once on the USB stick (Android's folder picker; Nova keeps the permission).
 * Either way Nova uses "Nova Dashcam/Loop" and "Nova Dashcam/Saved". Only files named like
 * [DashcamPlan.clipName] are ever deleted, and only in Loop.
 */
class DashcamStore(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(DashcamSettings.PREFS, Context.MODE_PRIVATE)
    private val resolver get() = app.contentResolver

    val treeUri: Uri? get() = prefs.getString(KEY_TREE, null)?.let(Uri::parse)
    val internal: Boolean get() = DashcamSettings.storage(app) == DashcamSettings.Storage.INTERNAL

    /** "the car's storage" or "the USB stick", for messages. */
    val label: String get() = if (internal) "the car's storage" else "the USB stick"

    /** The internal Loop or Saved folder, made if missing. */
    fun internalDir(saved: Boolean): File? = runCatching {
        val root = app.getExternalFilesDir(null) ?: app.filesDir
        File(File(root, BASE), if (saved) SAVED else LOOP).apply { mkdirs() }.takeIf { it.isDirectory }
    }.getOrNull()

    /** Remembers the folder the owner picked and keeps the permission across restarts. */
    fun setTree(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { resolver.takePersistableUriPermission(uri, flags) }
        prefs.edit().putString(KEY_TREE, uri.toString()).apply()
    }

    fun clearTree() {
        treeUri?.let { u -> runCatching { resolver.releasePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } }
        prefs.edit().remove(KEY_TREE).apply()
    }

    /** Whether the picked folder is there now (the stick may be unplugged). */
    fun available(): Boolean = runCatching {
        if (internal) internalDir(false) != null else treeUri?.let { root(it) != null } ?: false
    }.getOrDefault(false)

    private fun root(tree: Uri): Uri? {
        val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        return resolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { if (it.moveToFirst()) doc else null }
    }

    private fun children(tree: Uri, parent: Uri): Map<String, Pair<Uri, Long>> {
        val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        val out = HashMap<String, Pair<Uri, Long>>()
        resolver.query(kids, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0); val name = c.getString(1) ?: continue
                out[name] = DocumentsContract.buildDocumentUriUsingTree(tree, id) to (if (c.isNull(2)) 0L else c.getLong(2))
            }
        }
        return out
    }

    private fun dir(tree: Uri, parent: Uri, name: String): Uri? =
        children(tree, parent)[name]?.first
            ?: DocumentsContract.createDocument(resolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, name)

    /** The Loop or Saved folder, made if missing. */
    private fun folder(saved: Boolean): Pair<Uri, Uri>? {
        val tree = treeUri ?: return null
        val r = root(tree) ?: return null
        val base = dir(tree, r, BASE) ?: return null
        return tree to (dir(tree, base, if (saved) SAVED else LOOP) ?: return null)
    }

    /** Our clips in Loop or Saved, oldest first. */
    fun list(saved: Boolean): List<DashcamPlan.Clip> {
        if (internal) return DashcamPlan.clips(internalDir(saved)?.listFiles().orEmpty().filter { it.isFile }.associate { it.name to it.length() })
        val (tree, f) = folder(saved) ?: return emptyList()
        return DashcamPlan.clips(children(tree, f).mapValues { it.value.second })
    }

    /** An open clip file: its document (to delete it if the clip fails) and the descriptor to write. */
    class Open(val uri: Uri, val pfd: ParcelFileDescriptor)

    /** A new loop clip to write into, or null if the stick isn't there. The caller closes it. */
    fun create(name: String): Open? {
        if (internal) {
            val f = File(internalDir(false) ?: return null, name)
            if (f.exists()) return null   // never overwrite a clip (the recorder picks another second)
            val pfd = runCatching { ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_WRITE or
                ParcelFileDescriptor.MODE_CREATE) }.getOrNull() ?: return null
            return Open(Uri.fromFile(f), pfd)
        }
        val (_, f) = folder(false) ?: return null
        val doc = DocumentsContract.createDocument(resolver, f, "video/mp4", name) ?: return null
        val pfd = runCatching { resolver.openFileDescriptor(doc, "rw") }.getOrNull()
            ?: run { runCatching { DocumentsContract.deleteDocument(resolver, doc) }; return null }
        return Open(doc, pfd)
    }

    /** Whether a loop clip of this name is already on the car's storage. */
    fun internalHas(name: String) = internal && internalDir(false)?.let { File(it, name).exists() } == true

    /** Bytes of Saved clips on the car's storage. */
    fun internalSavedBytes(): Long = internalDir(true)?.listFiles().orEmpty().filter { it.isFile }.sumOf { it.length() }

    /** Deletes every file in the car's Saved folder (the owner asked, after copying them off). */
    fun clearInternalSaved(): Int = internalDir(true)?.listFiles().orEmpty().count { it.isFile && it.delete() }

    /** The car's Loop folder, not made if missing. */
    private fun loopDir() = File(File(app.getExternalFilesDir(null) ?: app.filesDir, BASE), LOOP)

    /** Bytes of loop clips on the car's storage. */
    fun internalLoopBytes(): Long = loopDir().listFiles().orEmpty().filter { it.isFile && DashcamPlan.startOf(it.name) != null }.sumOf { it.length() }

    /** Deletes our loop clips on the car's storage (not Saved): once recording has moved to a USB stick, or when the owner asks. */
    fun clearInternalLoop() {
        loopDir().listFiles()?.forEach { f -> if (f.isFile && DashcamPlan.startOf(f.name) != null) runCatching { f.delete() } }
    }

    /** Free bytes on the car's storage, from the folder (no clip open yet). */
    fun internalFreeBytes(): Long? = runCatching {
        val d = internalDir(false) ?: return null
        val st = android.system.Os.statvfs(d.path); st.f_bavail * st.f_bsize
    }.getOrNull()

    /** Deletes one document this class created (a clip that never recorded). */
    fun delete(uri: Uri) {
        if (uri.scheme == "file") { uri.path?.let { File(it).delete() }; return }
        DocumentsContract.deleteDocument(resolver, uri)
    }

    /** Deletes loop clips by name; only names that are ours. */
    fun deleteLoop(names: List<String>) {
        if (internal) {
            val d = internalDir(false) ?: return
            for (n in names) if (DashcamPlan.startOf(n) != null) runCatching { File(d, n).delete() }
            return
        }
        val (tree, f) = folder(false) ?: return
        val kids = children(tree, f)
        for (n in names) if (DashcamPlan.startOf(n) != null) kids[n]?.let { runCatching { DocumentsContract.deleteDocument(resolver, it.first) } }
    }

    /** Moves loop clips to Saved (copies, then deletes the loop copy, if the provider can't move). */
    fun save(names: List<String>): Int {
        if (internal) {
            val loop = internalDir(false) ?: return 0
            val saved = internalDir(true) ?: return 0
            return names.count { n ->
                val src = File(loop, n)
                DashcamPlan.startOf(n) != null && src.isFile &&
                    src.renameTo(File(saved, DashcamPlan.freeName(n) { File(saved, it).exists() }))   // never replace a saved clip
            }
        }
        val (tree, loop) = folder(false) ?: return 0
        val (_, saved) = folder(true) ?: return 0
        val kids = children(tree, loop)
        var n = 0
        for (name in names) {
            val src = kids[name]?.first ?: continue
            val moved = runCatching { DocumentsContract.moveDocument(resolver, src, loop, saved) != null }.getOrDefault(false)
            if (moved || copy(src, saved, name)) n++
        }
        return n
    }

    /**
     * Copies a clip into Saved under a temporary name, then gives it its own: a copy cut short (full stick, stick pulled)
     * never looks like a saved clip. The loop's clip is deleted only once the copy is whole.
     */
    private fun copy(src: Uri, toDir: Uri, name: String): Boolean {
        val part = runCatching { DocumentsContract.createDocument(resolver, toDir, "application/octet-stream", "$name.part") }.getOrNull() ?: return false
        val ok = runCatching {
            resolver.openInputStream(src)!!.use { i ->
                resolver.openFileDescriptor(part, "w")!!.use { fd ->
                    java.io.FileOutputStream(fd.fileDescriptor).let { o -> i.copyTo(o, 1 shl 20); o.fd.sync() }
                }
            }
            DocumentsContract.renameDocument(resolver, part, name) != null
        }.getOrDefault(false)
        runCatching { DocumentsContract.deleteDocument(resolver, if (ok) src else part) }
        return ok
    }

    /** Free bytes on the stick, read from an open file on it (the roots list isn't open to apps). */
    fun freeBytes(open: ParcelFileDescriptor): Long? = runCatching {
        val st = android.system.Os.fstatvfs(open.fileDescriptor)
        st.f_bavail * st.f_bsize
    }.getOrNull()

    companion object {
        const val BASE = "Nova Dashcam"
        const val LOOP = "Loop"
        const val SAVED = "Saved"
        private const val KEY_TREE = "tree"
    }
}
