package com.rootfiles.app.fs

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import com.rootfiles.app.App
import com.rootfiles.app.data.SafPlace
import com.rootfiles.app.data.Store
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** External Storage Access Framework trees mounted via ACTION_OPEN_DOCUMENT_TREE. */
object SafFs : FileSystem {
    private const val MAX_DOC_IDS = 512
    private val PROJECTION = arrayOf(
        Document.COLUMN_DOCUMENT_ID,
        Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE,
        Document.COLUMN_SIZE,
        Document.COLUMN_LAST_MODIFIED,
    )

    private val docIds = ArchiveFs.lruMap<String, String>(MAX_DOC_IDS)

    private val resolver: ContentResolver get() = App.instance.contentResolver

    private fun placeFor(path: String): Pair<SafPlace, String> {
        val (id, rel) = Paths.splitSaf(path)
        val place = Store.safPlaces().firstOrNull { it.id == id }
            ?: throw IOException("That storage location is no longer saved")
        return place to rel
    }

    private fun treeUri(place: SafPlace): Uri = Uri.parse(place.uri)

    private fun docUri(tree: Uri, docId: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, docId)

    private fun cacheKey(id: String, rel: String) = "$id/$rel"

    private fun evict(id: String, rel: String) {
        val prefix = cacheKey(id, rel)
        synchronized(docIds) {
            docIds.keys.removeAll { it == prefix || it.startsWith("$prefix/") }
        }
    }

    fun forget(id: String? = null) = synchronized(docIds) {
        if (id == null) docIds.clear() else docIds.keys.removeAll { it.startsWith("$id/") }
    }

    private fun findDocId(place: SafPlace, rel: String): String? {
        val tree = treeUri(place)
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        if (rel.isEmpty()) return rootId
        val key = cacheKey(place.id, rel)
        synchronized(docIds) { docIds[key] }?.let { return it }

        var currentId = rootId
        val segments = rel.split('/').filter { it.isNotEmpty() }
        val built = StringBuilder()
        for (segment in segments) {
            if (built.isNotEmpty()) built.append('/')
            built.append(segment)
            val segKey = cacheKey(place.id, built.toString())
            val cached = synchronized(docIds) { docIds[segKey] }
            if (cached != null) {
                currentId = cached
                continue
            }
            val found = findChildId(tree, currentId, segment) ?: return null
            synchronized(docIds) { docIds[segKey] = found }
            currentId = found
        }
        return currentId
    }

    private fun findChildId(tree: Uri, parentDocId: String, name: String): String? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentDocId)
        resolver.query(childrenUri, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            val idIdx = c.getColumnIndex(Document.COLUMN_DOCUMENT_ID)
            val nameIdx = c.getColumnIndex(Document.COLUMN_DISPLAY_NAME)
            while (c.moveToNext()) {
                if (idIdx >= 0 && nameIdx >= 0 && c.getString(nameIdx) == name) {
                    return c.getString(idIdx)
                }
            }
        }
        return null
    }

    private fun requireDocId(place: SafPlace, rel: String, path: String): String =
        findDocId(place, rel) ?: throw FileNotFoundException("Not found: ${Paths.name(path)}")

    private fun <T> guard(place: SafPlace, block: () -> T): T = try {
        block()
    } catch (e: SecurityException) {
        throw IOException("Permission to access ${place.name} was lost. Open it again from Other storage to grant access.", e)
    } catch (e: IllegalArgumentException) {
        throw IOException(e.message ?: "Could not access ${place.name}", e)
    } catch (e: UnsupportedOperationException) {
        throw IOException("This storage provider does not support that operation", e)
    }

    override fun list(dir: String): List<FileEntry> {
        val (place, rel) = placeFor(dir)
        return guard(place) {
            val tree = treeUri(place)
            val docId = requireDocId(place, rel, dir)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            val out = ArrayList<FileEntry>()
            resolver.query(childrenUri, PROJECTION, null, null, null)?.use { c ->
                val idIdx = c.getColumnIndex(Document.COLUMN_DOCUMENT_ID)
                val nameIdx = c.getColumnIndex(Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = c.getColumnIndex(Document.COLUMN_MIME_TYPE)
                val sizeIdx = c.getColumnIndex(Document.COLUMN_SIZE)
                val modIdx = c.getColumnIndex(Document.COLUMN_LAST_MODIFIED)
                while (c.moveToNext()) {
                    val name = if (nameIdx >= 0) c.getString(nameIdx) else null
                    val childId = if (idIdx >= 0) c.getString(idIdx) else null
                    if (name.isNullOrEmpty() || childId.isNullOrEmpty() || !Paths.isSafeEntryName(name)) continue
                    val mime = if (mimeIdx >= 0) c.getString(mimeIdx) else null
                    val isDir = mime == Document.MIME_TYPE_DIR
                    val size = if (!isDir && sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else -1L
                    val modified = if (modIdx >= 0 && !c.isNull(modIdx)) c.getLong(modIdx) else 0L
                    val childRel = if (rel.isEmpty()) name else "$rel/$name"
                    synchronized(docIds) { docIds[cacheKey(place.id, childRel)] = childId }
                    out.add(FileEntry(name, Paths.child(dir, name), isDir, size, modified))
                }
            } ?: throw IOException("Could not list ${Paths.name(dir)}")
            out
        }
    }

    override fun stat(path: String): FileEntry? {
        val (place, rel) = placeFor(path)
        if (rel.isEmpty()) return FileEntry(place.name, path, isDir = true)
        return guard(place) {
            val tree = treeUri(place)
            val docId = findDocId(place, rel) ?: return@guard null
            try {
                resolver.query(docUri(tree, docId), PROJECTION, null, null, null)?.use { c ->
                    if (!c.moveToFirst()) {
                        evict(place.id, rel)
                        return@use null
                    }
                    val nameIdx = c.getColumnIndex(Document.COLUMN_DISPLAY_NAME)
                    val mimeIdx = c.getColumnIndex(Document.COLUMN_MIME_TYPE)
                    val sizeIdx = c.getColumnIndex(Document.COLUMN_SIZE)
                    val modIdx = c.getColumnIndex(Document.COLUMN_LAST_MODIFIED)
                    val rawName = if (nameIdx >= 0) c.getString(nameIdx) else null
                    val name = rawName?.takeIf { Paths.isSafeEntryName(it) } ?: Paths.name(path)
                    val isDir = mimeIdx >= 0 && c.getString(mimeIdx) == Document.MIME_TYPE_DIR
                    val size = if (!isDir && sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else -1L
                    val modified = if (modIdx >= 0 && !c.isNull(modIdx)) c.getLong(modIdx) else 0L
                    FileEntry(name, path, isDir, size, modified)
                }
            } catch (_: FileNotFoundException) {
                evict(place.id, rel)
                null
            }
        }
    }

    override fun read(path: String): InputStream {
        val (place, rel) = placeFor(path)
        return guard(place) {
            val docId = requireDocId(place, rel, path)
            resolver.openInputStream(docUri(treeUri(place), docId))
                ?: throw IOException("Could not open ${Paths.name(path)}")
        }
    }

    override fun write(path: String): OutputStream {
        val (place, rel) = placeFor(path)
        if (rel.isEmpty()) throw IOException("Cannot write to a root folder")
        return guard(place) {
            val tree = treeUri(place)
            val existingId = findDocId(place, rel)
            val targetUri = if (existingId != null) {
                docUri(tree, existingId)
            } else {
                val parentPath = Paths.parent(path) ?: throw IOException("Invalid path")
                val (_, parentRel) = Paths.splitSaf(parentPath)
                val parentId = requireDocId(place, parentRel, parentPath)
                val name = Paths.name(path)
                val ext = name.substringAfterLast('.', "").lowercase()
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
                val created = DocumentsContract.createDocument(resolver, docUri(tree, parentId), mime, name)
                    ?: throw IOException("Could not create $name")
                val newId = DocumentsContract.getDocumentId(created)
                synchronized(docIds) { docIds[cacheKey(place.id, rel)] = newId }
                created
            }
            val mode = if (existingId != null) "wt" else "w"
            resolver.openOutputStream(targetUri, mode)
                ?: throw IOException("Could not write ${Paths.name(path)}")
        }
    }

    override fun mkdir(path: String) {
        val (place, rel) = placeFor(path)
        if (rel.isEmpty()) return
        guard(place) {
            val existing = stat(path)
            if (existing?.isDir == true) return@guard
            val parentPath = Paths.parent(path) ?: throw IOException("Invalid path")
            val (_, parentRel) = Paths.splitSaf(parentPath)
            val tree = treeUri(place)
            val parentId = requireDocId(place, parentRel, parentPath)
            val created = DocumentsContract.createDocument(resolver, docUri(tree, parentId), Document.MIME_TYPE_DIR, Paths.name(path))
                ?: throw IOException("Could not create ${Paths.name(path)}")
            synchronized(docIds) { docIds[cacheKey(place.id, rel)] = DocumentsContract.getDocumentId(created) }
        }
    }

    override fun delete(path: String) {
        val (place, rel) = placeFor(path)
        if (rel.isEmpty()) throw IOException("Refusing to delete a mounted storage root")
        guard(place) {
            val docId = findDocId(place, rel) ?: return@guard
            if (!DocumentsContract.deleteDocument(resolver, docUri(treeUri(place), docId))) {
                throw IOException("Could not delete ${Paths.name(path)}")
            }
            evict(place.id, rel)
        }
    }

    override fun rename(from: String, to: String) {
        val (fromPlace, fromRel) = placeFor(from)
        val (toPlace, toRel) = placeFor(to)
        if (fromPlace.id != toPlace.id) throw IOException("Can't rename across different storage providers")
        if (fromRel.isEmpty() || toRel.isEmpty()) throw IOException("Can't rename the root folder")
        guard(fromPlace) {
            val tree = treeUri(fromPlace)
            val docId = requireDocId(fromPlace, fromRel, from)
            val fromParent = Paths.parent(from) ?: throw IOException("Invalid source")
            val toParent = Paths.parent(to) ?: throw IOException("Invalid destination")
            val newName = Paths.name(to)
            if (fromParent == toParent) {
                DocumentsContract.renameDocument(resolver, docUri(tree, docId), newName)
                    ?: throw IOException("Could not rename ${Paths.name(from)}")
            } else {
                val (_, fromParentRel) = Paths.splitSaf(fromParent)
                val (_, toParentRel) = Paths.splitSaf(toParent)
                val fromParentId = requireDocId(fromPlace, fromParentRel, fromParent)
                val toParentId = requireDocId(fromPlace, toParentRel, toParent)
                val moved = DocumentsContract.moveDocument(
                    resolver, docUri(tree, docId), docUri(tree, fromParentId), docUri(tree, toParentId),
                ) ?: throw IOException("Could not move ${Paths.name(from)}")
                if (Paths.name(from) != newName) {
                    DocumentsContract.renameDocument(resolver, moved, newName)
                        ?: throw IOException("Could not rename ${Paths.name(from)}")
                }
            }
            evict(fromPlace.id, fromRel)
            evict(toPlace.id, toRel)
        }
    }
}
