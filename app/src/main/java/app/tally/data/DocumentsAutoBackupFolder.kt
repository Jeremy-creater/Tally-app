package app.tally.data

import android.content.ContentResolver
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.FileNotFoundException
import java.io.IOException

/**
 * 查询一律用带 Bundle 的写法：文件夹提供者（DocumentsProvider）只认这种。
 * 用户在系统“选择文件夹”界面选的文件夹（tree URI），通过 DocumentsContract 读写（不需要任何额外权限）。
 * 文件夹被删、授权被收回时，各方法抛 [FileNotFoundException] 或 [SecurityException]。
 */
class DocumentsAutoBackupFolder(private val resolver: ContentResolver, private val tree: Uri) : AutoBackupFolder {
    private fun rootId(): String = folderCall { DocumentsContract.getTreeDocumentId(tree) }

    private fun documentUri(id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    /** 文件夹里的（文档 id, 文件名）。 */
    private fun children(): List<Pair<String, String>> = folderCall {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, rootId())
        val cursor = resolver.query(uri, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME), null as Bundle?, null)
            ?: throw FileNotFoundException("cannot list $tree")
        cursor.use { c ->
            // 按列名取：有的提供者不按要求的顺序返回列
            val idColumn = c.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
            val nameColumn = c.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
            buildList {
                while (c.moveToNext()) {
                    val id = c.getString(idColumn) ?: continue
                    val name = c.getString(nameColumn) ?: continue
                    add(id to name)
                }
            }
        }
    }

    override fun list(): List<String> = children().map { it.second }

    override fun write(name: String, bytes: ByteArray) {
        // 已有同名文件就覆盖它；另建的话系统会起名 “x (1).json”
        val existing = children().firstOrNull { it.second == name }?.first
        if (existing == null) {
            // 刚建的空文件：普通的 "w" 就行，有的提供者不认 "wt"
            writeWith(create(name), "w", bytes)
            return
        }
        val uri = documentUri(existing)
        // "wt"：覆盖时清空旧内容，新内容更短也不留旧的尾巴
        try {
            writeWith(uri, "wt", bytes)
            return
        } catch (e: FileNotFoundException) {
            // 有的提供者不认 "wt"：退回 "w"，再读回来核对长度
        }
        writeWith(uri, "w", bytes)
        if (sizeOf(uri) == bytes.size.toLong()) return
        // "w" 没清掉旧内容的尾巴：删掉重建再写一次，保证内容一字不差
        if (!folderCall { DocumentsContract.deleteDocument(resolver, uri) }) throw IOException("cannot replace $name")
        val fresh = create(name)
        writeWith(fresh, "w", bytes)
        if (sizeOf(fresh) != bytes.size.toLong()) throw IOException("$name was not written completely")
    }

    private fun create(name: String): Uri =
        folderCall { DocumentsContract.createDocument(resolver, documentUri(rootId()), MIME, name) }
            ?: throw FileNotFoundException("cannot create $name in $tree")

    private fun writeWith(uri: Uri, mode: String, bytes: ByteArray) {
        val out = folderCall { resolver.openOutputStream(uri, mode) } ?: throw FileNotFoundException("cannot open $uri")
        out.use { it.write(bytes) }
    }

    /** 读回文件的实际字节数（不信提供者报的大小）。 */
    private fun sizeOf(uri: Uri): Long {
        val input = folderCall { resolver.openInputStream(uri) } ?: throw FileNotFoundException("cannot read $uri")
        return input.use { s ->
            val buffer = ByteArray(8192)
            var total = 0L
            while (true) {
                val n = s.read(buffer)
                if (n < 0) break
                total += n
            }
            total
        }
    }

    override fun delete(name: String) {
        val id = children().firstOrNull { it.second == name }?.first ?: return
        if (!folderCall { DocumentsContract.deleteDocument(resolver, documentUri(id)) }) throw IOException("cannot delete $name")
    }

    override fun displayName(): String? = try {
        resolver.query(documentUri(rootId()), arrayOf(Document.COLUMN_DISPLAY_NAME), null as Bundle?, null)?.use { c ->
            val column = c.getColumnIndex(Document.COLUMN_DISPLAY_NAME)
            if (column >= 0 && c.moveToFirst()) c.getString(column) else null
        }
    } catch (e: SecurityException) {
        null
    } catch (e: IOException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    } catch (e: IllegalStateException) {
        null
    }

    /**
     * 系统和各家文件管理器在文件夹没了时抛的异常五花八门（IllegalArgumentException、IllegalStateException……），
     * 一律换成 [FileNotFoundException]；[SecurityException] 和其他 IOException 原样抛出。
     */
    private inline fun <T> folderCall(block: () -> T): T = try {
        block()
    } catch (e: IllegalArgumentException) {
        throw FileNotFoundException("$tree: ${e.message}").apply { initCause(e) }
    } catch (e: IllegalStateException) {
        throw FileNotFoundException("$tree: ${e.message}").apply { initCause(e) }
    } catch (e: UnsupportedOperationException) {
        throw FileNotFoundException("$tree: ${e.message}").apply { initCause(e) }
    }

    private companion object {
        const val MIME = "application/json"
    }
}
