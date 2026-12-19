package krazy.books.reader.services.dictionary

/**
 * Registry-only records. Dictionary words, pointers and definitions are never
 * stored in SQLite; only metadata plus the source file URIs/paths are kept.
 */
internal data class DictionaryFileRef(
    val role: String,
    val uri: String,
    val name: String
)

internal data class DictionaryRecord(
    val id: String,
    val name: String,
    val format: String,
    val enabled: Boolean,
    val author: String,
    val description: String,
    val language: String,
    val entryCount: Int,
    val indexed: Boolean,
    val sortOrder: Int,
    val files: List<DictionaryFileRef>,
    val indexState: String = "",
    val sourceSize: Long = -1L,
    val sourceModified: Long = 0L
)
