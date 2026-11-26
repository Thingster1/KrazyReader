package krazy.books.reader.model

import android.net.Uri
import kotlinx.serialization.Serializable

@Serializable
data class Locator(
    val progressFraction: Float = 0f,
    val chapterIndex: Int = 0,
    val pageIndex: Int = 0,
    val entryIndex: Int = 0,
    val cfi: String = "",
    val scrollOffsetRatio: Float = 0f,
    val audioPositionMs: Long = 0L,
    val chapterTitle: String = ""
)

@Serializable
data class TocEntry(
    val id: String,
    val title: String,
    val locator: Locator,
    val level: Int = 0,
    val thumbnailKey: String? = null,
    val wordCount: Int = 0,
    val estimatedPages: Int = 0
)

data class BookMetadata(
    val title: String,
    val author: String = "Unknown Author",
    val series: String = "",
    val genre: String = "",
    val publisher: String = "",
    val year: String = "",
    val tags: List<String> = emptyList(),
    val language: String = "",
    val description: String = "",
    val format: BookFormat,
    val totalChapters: Int = 1,
    val totalPages: Int = 1,
    val isFixedLayoutRfxl: Boolean = false,
    val hasEmbeddedCssFonts: Boolean = false
)

data class QuickStat(
    val label: String,
    val value: String
)

sealed class ReaderException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class UnsupportedFormat(msg: String) : ReaderException(msg)
    class CorruptArchive(msg: String, cause: Throwable? = null) : ReaderException(msg, cause)
    class OversizeOrTimeout(msg: String, cause: Throwable? = null) : ReaderException(msg, cause)
    class NativeParserFailure(msg: String, cause: Throwable? = null) : ReaderException(msg, cause)
    class NetworkFailure(msg: String, cause: Throwable? = null) : ReaderException(msg, cause)
    class SecurityBlocked(msg: String) : ReaderException(msg)
}

interface ViewerContract {
    suspend fun open(uri: Uri, locator: Locator?)
    suspend fun next(): Boolean
    suspend fun prev(): Boolean
    suspend fun goTo(locator: Locator)
    fun currentLocator(): Locator
    fun progressFraction(): Float
    fun toc(): List<TocEntry>
    fun applySettings()
    suspend fun selectedText(): String?
    fun release()
}
