package app.tally.core.safety

import java.io.File
import java.util.zip.ZipFile

/** 把 APK（zip）里每个文件条目读成解压后的字节，按包内顺序；压缩（DEFLATED）的会解压，不压缩（STORED）的原样读。 */
object ApkZipReader {
    /** 读不了（不是 zip、文件不存在）时抛 IOException，调用方当作不合格。 */
    fun read(apk: File): Map<String, ByteArray> = ZipFile(apk).use { zip ->
        val result = LinkedHashMap<String, ByteArray>()
        for (entry in zip.entries()) {
            if (entry.isDirectory) continue
            result[entry.name] = zip.getInputStream(entry).use { it.readBytes() }
        }
        result
    }
}
