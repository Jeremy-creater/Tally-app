package app.tally.data

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile

/**
 * 测试用的“文件夹提供者”：像手机上的文件管理器一样，用一个临时目录实现系统文件夹接口。
 * 文档 id：根目录是 “root”，文件就是文件名。和真机一样：新建已有的名字会得到 “x (1).json”；
 * 只有打开方式带 “t” 才清空旧内容（并记下每次的打开方式）。
 */
class TempDirDocumentsProvider : DocumentsProvider() {
    companion object {
        const val AUTHORITY = "app.tally.test.docs"
        const val ROOT_ID = "root"
        var root: File? = null
        var rootName = "Tally备份"
        val modes = mutableListOf<String>()
        val created = mutableListOf<String>()

        /** 像有的文件管理器一样不认带 “t” 的打开方式（抛 IllegalArgumentException）。 */
        var rejectTruncate = false

        private val ROOT_COLUMNS = arrayOf(Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_FLAGS)
        private val DOC_COLUMNS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS, Document.COLUMN_SIZE)
    }

    private fun dir(): File = root?.takeIf { it.isDirectory } ?: throw FileNotFoundException("root is gone")

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor =
        MatrixCursor(projection ?: ROOT_COLUMNS).apply { addRow(arrayOf<Any?>(ROOT_ID, ROOT_ID, rootName, Root.FLAG_SUPPORTS_CREATE)) }

    private fun MatrixCursor.addFile(file: File) {
        addRow(arrayOf<Any?>(file.name, file.name, "application/json", Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_WRITE, file.length()))
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val d = dir()
        val cursor = MatrixCursor(DOC_COLUMNS)
        if (documentId == ROOT_ID) {
            cursor.addRow(arrayOf<Any?>(ROOT_ID, rootName, Document.MIME_TYPE_DIR, Document.FLAG_DIR_SUPPORTS_CREATE, 0L))
        } else {
            val f = File(d, documentId)
            if (!f.isFile) throw FileNotFoundException(documentId)
            cursor.addFile(f)
        }
        return cursor
    }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        if (parentDocumentId != ROOT_ID) throw FileNotFoundException(parentDocumentId)
        val cursor = MatrixCursor(DOC_COLUMNS)
        dir().listFiles().orEmpty().sortedBy { it.name }.forEach { cursor.addFile(it) }
        return cursor
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        modes += mode
        val f = File(dir(), documentId)
        if (!f.isFile) throw FileNotFoundException(documentId)
        if (rejectTruncate && 't' in mode) throw IllegalArgumentException("unsupported mode: $mode")
        if (mode == "r") return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        // 只有带 “t” 才清空；"w" 留着旧内容的尾巴（真机上有的提供者就是这样）
        if ('t' in mode) RandomAccessFile(f, "rw").use { it.setLength(0) }
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_WRITE_ONLY)
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        if (parentDocumentId != ROOT_ID) throw FileNotFoundException(parentDocumentId)
        val d = dir()
        var name = displayName
        var n = 1
        while (File(d, name).exists()) {
            name = displayName.substringBeforeLast(".json") + " ($n).json"
            n++
        }
        File(d, name).createNewFile()
        created += name
        return name
    }

    override fun deleteDocument(documentId: String) {
        if (!File(dir(), documentId).delete()) throw FileNotFoundException(documentId)
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
        parentDocumentId == ROOT_ID && documentId != ROOT_ID
}
