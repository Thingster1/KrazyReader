package krazy.libmobi

import java.io.File
import java.io.IOException

/**
 * Direct JNI bridge to libmobi. The packaged .so files export symbols for
 * `krazy.libmobi.MobiNative` (`nativeOpen`, `nativeClose`, `nativeMetadata`,
 * `nativeExtractParts`), so this class/package name and method names must stay exact.
 */
class MobiNative private constructor(private var handle: Long) : AutoCloseable {

    class Metadata internal constructor(fields: Array<String?>?) {
        val title: String = fields.at(0)
        val author: String = fields.at(1)
        val publisher: String = fields.at(2)
        val subject: String = fields.at(3)
        val date: String = fields.at(4)
        val description: String = fields.at(5)
        val language: String = fields.at(6)
        val coverExtension: String = fields.at(7)

        private companion object {
            fun Array<String?>?.at(index: Int): String {
                val arr = this ?: return ""
                if (index !in arr.indices) return ""
                return arr[index] ?: ""
            }
        }
    }

    class Part internal constructor(
        val kind: String,
        val uid: Long,
        val type: Int,
        val extension: String,
        val mimeType: String,
        val file: File,
        val size: Long
    ) {
        fun isMarkup(): Boolean = kind == "markup"

        fun isFlow(): Boolean = kind == "flow"

        fun isResource(): Boolean = kind == "resource"
    }

    constructor(file: File) : this(file.absolutePath)

    constructor(path: String) : this(
        nativeOpen(path).also { opened ->
            if (opened == 0L) throw IOException("libmobi could not open $path")
        }
    )

    @Synchronized
    fun metadata(coverFile: File?): Metadata {
        val current = handle
        if (current == 0L) throw IOException("libmobi handle is closed")
        val coverPath = coverFile?.absolutePath
        return Metadata(nativeMetadata(current, coverPath))
    }

    @Synchronized
    fun extractParts(dir: File): List<Part> {
        val current = handle
        if (current == 0L) throw IOException("libmobi handle is closed")
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("cannot create $dir")
        }
        val rows = nativeExtractParts(current, dir.absolutePath) ?: return emptyList()
        val parts = ArrayList<Part>(rows.size)
        for (row in rows) {
            if (row == null) continue
            val fields = row.split('\t')
            if (fields.size < 7) continue
            val uid = fields[1].toLongOrNull() ?: continue
            val type = fields[2].toIntOrNull() ?: continue
            val size = fields[6].toLongOrNull() ?: continue
            parts.add(
                Part(
                    kind = fields[0],
                    uid = uid,
                    type = type,
                    extension = fields[3],
                    mimeType = fields[4],
                    file = File(dir, fields[5]),
                    size = size
                )
            )
        }
        return parts
    }

    @Synchronized
    fun isValid(): Boolean = handle != 0L

    @Synchronized
    override fun close() {
        if (handle != 0L) {
            nativeClose(handle)
            handle = 0L
        }
    }

    companion object {
        init {
            System.loadLibrary("mobi_jni")
        }

        @JvmStatic
        private external fun nativeOpen(path: String): Long

        @JvmStatic
        private external fun nativeClose(handle: Long)

        @JvmStatic
        private external fun nativeMetadata(handle: Long, coverPath: String?): Array<String?>?

        @JvmStatic
        private external fun nativeExtractParts(handle: Long, dir: String): Array<String?>?
    }
}
