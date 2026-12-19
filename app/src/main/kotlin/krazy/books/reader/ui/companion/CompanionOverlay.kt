package krazy.books.reader.ui.companion

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import krazy.books.reader.data.db.BookEntity
import krazy.books.reader.data.db.BookmarkEntity
import krazy.books.reader.data.db.ChapterStatEntity
import krazy.books.reader.data.db.ReadingSessionEntity
import krazy.books.reader.engine.reflowable.ChapterMeasurement
import krazy.books.reader.engine.reflowable.ContrastAndTexture
import krazy.books.reader.engine.reflowable.MarkdownBlock
import krazy.books.reader.engine.reflowable.MarkdownRenderer
import krazy.books.reader.engine.reflowable.MeasuredTocEntry
import krazy.books.reader.model.BookFormat
import krazy.books.reader.model.Locator
import krazy.books.reader.model.TocEntry
import krazy.books.reader.services.dictionary.DictionaryDefinition
import krazy.books.reader.services.dictionary.DictionaryEngine
import krazy.books.reader.services.sync.CloudSyncManager
import krazy.books.reader.ui.components.CoverImage
import krazy.books.reader.ui.components.DictionaryPager
import krazy.books.reader.ui.components.KrazyTooltipIconButton
import krazy.books.reader.ui.components.MetadataLinkText
import krazy.books.reader.ui.components.MetadataShelfField
import krazy.books.reader.ui.components.MetadataShelfLinksRow
import krazy.books.reader.ui.components.ShelfLinkQuery
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

enum class CompanionTab(val label: String) {
    BOOKMARKS("Bookmarks & Notes"),
    IMAGES("Images"),
    DICTIONARY("Dictionary"),
    LIBRARY_STATS("Library Overview")
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CompanionOverlay(
    isInsideReader: Boolean,
    currentBook: BookEntity?,
    allBooks: List<BookEntity>,
    bookmarks: List<BookmarkEntity>,
    chapterStats: List<ChapterStatEntity>,
    tocEntries: List<TocEntry>,
    measuredTocEntries: List<MeasuredTocEntry> = emptyList(),
    chapterMeasurements: List<ChapterMeasurement> = emptyList(),
    extractedImageNames: List<String>,
    recentSessions: List<ReadingSessionEntity>,
    dictionaryEngine: DictionaryEngine,
    initialDictQuery: String = "",
    initialTab: CompanionTab = if (isInsideReader) CompanionTab.BOOKMARKS else CompanionTab.LIBRARY_STATS,
    onNavigateToLocator: (Locator) -> Unit,
    onDeleteBookmark: (Long) -> Unit,
    onSaveMarkdownNote: (String) -> Unit = {},
    onSaveMarkdownNoteWithMeta: ((bookId: Long, existingId: Long?, title: String, notePayload: String, highlightHex: Long) -> Unit)? = null,
    onImportNotionMarkdown: ((bookId: Long, markdownText: String) -> Unit)? = null,
    onOpenBook: (BookEntity) -> Unit,
    onOpenShelf: (ShelfLinkQuery) -> Unit,
    onLongPressDictResult: (DictionaryDefinition) -> Unit,
    onDismiss: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var selectedTab by remember(initialTab) { mutableStateOf(initialTab) }
    var selectedChildBook by remember { mutableStateOf<BookEntity?>(null) }
    var librarySearchQuery by remember { mutableStateOf("") }
    var dictQuery by remember(initialDictQuery) { mutableStateOf(initialDictQuery) }
    var dictResults by remember { mutableStateOf<List<DictionaryDefinition>>(emptyList()) }
    val loadedDictionaries by dictionaryEngine.loadedDictionaries.collectAsState()

    var noteTargetBook by remember(currentBook, allBooks) {
        mutableStateOf(currentBook ?: allBooks.firstOrNull())
    }
    var showBookPickerMenu by remember { mutableStateOf(false) }

    fun defaultNoteTitleFor(target: BookEntity?): String {
        val ts = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        val titlePart = target?.title?.ifBlank { "Notes" } ?: "Notes"
        val authorPart = target?.author?.ifBlank { "Reader" } ?: "Reader"
        return "$titlePart - $authorPart - $ts"
    }

    var editingNoteId by remember { mutableStateOf<Long?>(null) }
    var noteTitle by remember(noteTargetBook?.id) { mutableStateOf(defaultNoteTitleFor(noteTargetBook)) }
    val editorLines = remember { mutableStateListOf("") }
    var activeEditLine by remember { mutableIntStateOf(0) }
    var noteBgHex by remember { mutableStateOf<Long?>(null) }
    var noteTextHex by remember { mutableStateOf<Long?>(null) }
    var noteHighlightHex by remember { mutableStateOf(0xFFDBEAFEL) }
    var showNotionImportModal by remember { mutableStateOf(false) }
    var notionImportInput by remember { mutableStateOf("") }
    var noteNotice by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(dictQuery) {
        delay(180)
        dictResults = if (dictQuery.isNotBlank()) dictionaryEngine.lookup(dictQuery) else emptyList()
    }

    BackHandler {
        if (selectedChildBook != null) selectedChildBook = null else onDismiss()
    }

    val availableTabs = if (isInsideReader) {
        CompanionTab.entries
    } else {
        listOf(CompanionTab.LIBRARY_STATS, CompanionTab.BOOKMARKS, CompanionTab.DICTIONARY)
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .testTag("companion_overlay"),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = {
                        if (selectedChildBook != null) selectedChildBook = null else onDismiss()
                    },
                    modifier = Modifier.testTag("companion_back_button")
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = selectedChildBook?.title ?: "Reader Companion",
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (selectedChildBook != null) "Per-Book & Chapter Breakdown"
                        else if (isInsideReader) currentBook?.title ?: "Active Session"
                        else "Telemetry, Markdown Notes & Lexicon",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (selectedChildBook == null) {
                val tabIndex = availableTabs.indexOf(selectedTab).coerceAtLeast(0)
                ScrollableTabRow(selectedTabIndex = tabIndex, edgePadding = 12.dp) {
                    availableTabs.forEach { tab ->
                        Tab(
                            selected = selectedTab == tab,
                            onClick = { selectedTab = tab },
                            text = { Text(tab.label) },
                            modifier = Modifier.testTag("companion_tab_${tab.name.lowercase()}")
                        )
                    }
                }
            }

            when {
                selectedChildBook != null -> {
                    val child = selectedChildBook!!
                    val childChapters = if (child.id == currentBook?.id) {
                        when {
                            chapterMeasurements.isNotEmpty() -> chapterMeasurements.map { m ->
                                val fallbackTitle = tocEntries
                                    .firstOrNull { it.locator.chapterIndex == m.chapterIndex }
                                    ?.title
                                    ?: "Chapter ${m.chapterIndex + 1}"
                                ChapterStatEntity(
                                    bookId = child.id,
                                    chapterIndex = m.chapterIndex,
                                    title = m.title.ifBlank { fallbackTitle },
                                    wordCount = m.wordCount,
                                    estimatedPages = m.estimatedPages.coerceAtLeast(1),
                                    progressFraction = if (child.progressFraction >=
                                        (m.chapterIndex + 1f) / chapterMeasurements.size.coerceAtLeast(1)
                                    ) 1f else 0f
                                )
                            }
                            measuredTocEntries.isNotEmpty() -> measuredTocEntries
                                .distinctBy { it.chapterIndex }
                                .map { m ->
                                    ChapterStatEntity(
                                        bookId = child.id,
                                        chapterIndex = m.chapterIndex,
                                        title = m.entry.title,
                                        wordCount = m.wordCount,
                                        estimatedPages = m.pages.coerceAtLeast(1),
                                        progressFraction = if (child.progressFraction >=
                                            (m.chapterIndex + 1f) / measuredTocEntries.size.coerceAtLeast(1)
                                        ) 1f else 0f
                                    )
                                }
                            tocEntries.isNotEmpty() -> tocEntries.mapIndexed { idx, toc ->
                                ChapterStatEntity(
                                    bookId = child.id,
                                    chapterIndex = idx,
                                    title = toc.title,
                                    wordCount = toc.wordCount,
                                    estimatedPages = toc.estimatedPages.coerceAtLeast(1),
                                    progressFraction = if (child.progressFraction >= (idx + 1f) / tocEntries.size) 1f else 0f
                                )
                            }
                            else -> chapterStats
                        }
                    } else chapterStats
                    CompanionBookChildDetail(
                        book = child,
                        chapters = childChapters,
                        onOpenBook = { onOpenBook(child) },
                        onOpenShelf = onOpenShelf
                    )
                }

                selectedTab == CompanionTab.BOOKMARKS -> {
                    val activeBook = currentBook ?: noteTargetBook
                    val surfaceColor = noteBgHex?.let { Color(it) } ?: MaterialTheme.colorScheme.surface
                    val rawInk = noteTextHex?.let { Color(it) } ?: MaterialTheme.colorScheme.onSurface
                    val safeInk = ContrastAndTexture.enforceContrastHsl(rawInk, surfaceColor, 4.5f)
                    val noteBodyText = editorLines.joinToString("\n").trim()

                    val bgSwatches = listOf<Long?>(null, 0xFFFFFFFFL, 0xFFF1F5F9L, 0xFFEFF6FFL, 0xFF0F172AL)
                    val inkSwatches = listOf<Long?>(null, 0xFF0B57D0L, 0xFF0F172AL, 0xFF1E3A8AL, 0xFFE2E8F0L)
                    val hlSwatches = listOf(0xFFDBEAFEL, 0xFFBFDBFEL, 0xFFC7D2FEL, 0xFFE0E7FFL, 0xFFE2E8F0L)

                    LazyColumn(
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        item {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = surfaceColor,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (!isInsideReader && currentBook == null && allBooks.isNotEmpty()) {
                                        Box {
                                            OutlinedButton(
                                                onClick = { showBookPickerMenu = true },
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                Text(
                                                    text = "Book: ${activeBook?.title ?: "Select book"}",
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            DropdownMenu(
                                                expanded = showBookPickerMenu,
                                                onDismissRequest = { showBookPickerMenu = false }
                                            ) {
                                                allBooks.filter { !it.isMissing }.forEach { bk ->
                                                    DropdownMenuItem(
                                                        text = { Text("${bk.title} — ${bk.author}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                                        onClick = {
                                                            noteTargetBook = bk
                                                            if (editingNoteId == null) {
                                                                noteTitle = defaultNoteTitleFor(bk)
                                                            }
                                                            showBookPickerMenu = false
                                                        }
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    OutlinedTextField(
                                        value = noteTitle,
                                        onValueChange = { noteTitle = it },
                                        singleLine = true,
                                        label = { Text("Note Title") },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("markdown_note_title_input")
                                    )

                                    // Per-note background, text, and highlight customization strip
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("BG", style = MaterialTheme.typography.labelSmall, color = safeInk)
                                        bgSwatches.forEach { hex ->
                                            Box(
                                                modifier = Modifier
                                                    .size(22.dp)
                                                    .clip(CircleShape)
                                                    .background(hex?.let { Color(it) } ?: MaterialTheme.colorScheme.surface)
                                                    .border(
                                                        width = if (noteBgHex == hex) 2.dp else 1.dp,
                                                        color = if (noteBgHex == hex) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                                        shape = CircleShape
                                                    )
                                                    .clickable { noteBgHex = hex }
                                            )
                                        }
                                        Spacer(Modifier.width(4.dp))
                                        Text("Ink", style = MaterialTheme.typography.labelSmall, color = safeInk)
                                        inkSwatches.forEach { hex ->
                                            Box(
                                                modifier = Modifier
                                                    .size(22.dp)
                                                    .clip(CircleShape)
                                                    .background(hex?.let { Color(it) } ?: MaterialTheme.colorScheme.onSurface)
                                                    .border(
                                                        width = if (noteTextHex == hex) 2.dp else 1.dp,
                                                        color = if (noteTextHex == hex) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                                        shape = CircleShape
                                                    )
                                                    .clickable { noteTextHex = hex }
                                            )
                                        }
                                        Spacer(Modifier.width(4.dp))
                                        Text("HL", style = MaterialTheme.typography.labelSmall, color = safeInk)
                                        hlSwatches.forEach { hex ->
                                            Box(
                                                modifier = Modifier
                                                    .size(22.dp)
                                                    .clip(CircleShape)
                                                    .background(Color(hex))
                                                    .border(
                                                        width = if (noteHighlightHex == hex) 2.dp else 1.dp,
                                                        color = if (noteHighlightHex == hex) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                                        shape = CircleShape
                                                    )
                                                    .clickable { noteHighlightHex = hex }
                                            )
                                        }
                                    }

                                    // Single Unified Inline Obsidian/Notion/OneNote Live Markdown Canvas
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = surfaceColor,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .defaultMinSize(minHeight = 148.dp)
                                            .testTag("markdown_note_input")
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(12.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            editorLines.forEachIndexed { idx, lineText ->
                                                if (idx == activeEditLine) {
                                                    BasicTextField(
                                                        value = lineText,
                                                        onValueChange = { updated ->
                                                            if (updated.contains('\n')) {
                                                                val parts = updated.split('\n')
                                                                editorLines[idx] = parts.first()
                                                                var insertAt = idx + 1
                                                                for (pIdx in 1 until parts.size) {
                                                                    editorLines.add(insertAt, parts[pIdx])
                                                                    insertAt++
                                                                }
                                                                activeEditLine = (idx + parts.size - 1).coerceIn(0, editorLines.lastIndex)
                                                            } else {
                                                                editorLines[idx] = updated
                                                            }
                                                        },
                                                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                                                            color = safeInk,
                                                            fontFamily = FontFamily.Monospace
                                                        ),
                                                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .defaultMinSize(minHeight = 28.dp)
                                                            .padding(vertical = 2.dp)
                                                            .testTag("inline_md_active_line"),
                                                        decorationBox = { inner ->
                                                            if (lineText.isEmpty() && editorLines.size == 1) {
                                                                Text(
                                                                    "# Heading, ## Sub, > Quote, - Bullet",
                                                                    style = MaterialTheme.typography.bodyMedium,
                                                                    color = safeInk.copy(alpha = 0.45f)
                                                                )
                                                            }
                                                            inner()
                                                        }
                                                    )
                                                } else {
                                                    val parsedBlocks = remember(lineText) {
                                                        MarkdownRenderer.parseParagraphBlocks(lineText)
                                                    }
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .defaultMinSize(minHeight = 26.dp)
                                                            .clickable { activeEditLine = idx }
                                                            .padding(vertical = 2.dp)
                                                            .testTag("inline_md_rendered_line_$idx")
                                                    ) {
                                                        if (lineText.isBlank()) {
                                                            Spacer(Modifier.height(14.dp))
                                                        } else {
                                                            MarkdownBlocksPreview(
                                                                blocks = parsedBlocks,
                                                                customInkColor = safeInk
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable {
                                                        editorLines.add("")
                                                        activeEditLine = editorLines.lastIndex
                                                    }
                                                    .padding(top = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(
                                                    Icons.Default.Add,
                                                    contentDescription = null,
                                                    tint = safeInk.copy(alpha = 0.6f),
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Spacer(Modifier.width(4.dp))
                                                Text(
                                                    "Tap line to edit • Add paragraph",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = safeInk.copy(alpha = 0.6f)
                                                )
                                            }
                                        }
                                    }

                                    noteNotice?.let { msg ->
                                        Text(
                                            msg,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Button(
                                            enabled = noteBodyText.isNotBlank() && (activeBook != null || onSaveMarkdownNoteWithMeta == null),
                                            onClick = {
                                                val meta = CloudSyncManager.NoteStyleMeta(
                                                    title = noteTitle.trim(),
                                                    bgColorHex = noteBgHex,
                                                    textColorHex = noteTextHex,
                                                    highlightColorHex = noteHighlightHex
                                                )
                                                val encoded = CloudSyncManager.encodeNotePayload(meta, noteBodyText)
                                                val targetId = activeBook?.id
                                                if (targetId != null && onSaveMarkdownNoteWithMeta != null) {
                                                    onSaveMarkdownNoteWithMeta(
                                                        targetId,
                                                        editingNoteId,
                                                        noteTitle.ifBlank { defaultNoteTitleFor(activeBook) },
                                                        encoded,
                                                        noteHighlightHex
                                                    )
                                                } else {
                                                    onSaveMarkdownNote(encoded)
                                                }
                                                editingNoteId = null
                                                noteTitle = defaultNoteTitleFor(activeBook)
                                                editorLines.clear()
                                                editorLines.add("")
                                                activeEditLine = 0
                                            },
                                            modifier = Modifier.testTag("save_markdown_note_button")
                                        ) {
                                            Text(if (editingNoteId != null) "Update" else "Save")
                                        }
                                        if (noteBodyText.isNotBlank() || editingNoteId != null) {
                                            OutlinedButton(onClick = {
                                                editingNoteId = null
                                                noteTitle = defaultNoteTitleFor(activeBook)
                                                editorLines.clear()
                                                editorLines.add("")
                                                activeEditLine = 0
                                            }) {
                                                Text("Clear")
                                            }
                                        }
                                        Spacer(Modifier.weight(1f))
                                        KrazyTooltipIconButton(
                                            tooltip = "Copy Notion .md export",
                                            onClick = {
                                                val md = CloudSyncManager.exportNotesAsNotionMarkdown(
                                                    bookTitle = activeBook?.title ?: "Krazy Reader",
                                                    author = activeBook?.author ?: "Reader",
                                                    bookmarks = bookmarks
                                                )
                                                clipboard.setText(AnnotatedString(md))
                                                noteNotice = "Notion Markdown copied to clipboard"
                                            },
                                            modifier = Modifier.testTag("export_notion_md_button")
                                        ) {
                                            Icon(Icons.Default.ContentCopy, contentDescription = "Export Notion Markdown", tint = safeInk)
                                        }
                                        KrazyTooltipIconButton(
                                            tooltip = "Copy OneNote HTML export",
                                            onClick = {
                                                val html = CloudSyncManager.exportNotesAsOneNoteHtml(
                                                    bookTitle = activeBook?.title ?: "Krazy Reader",
                                                    author = activeBook?.author ?: "Reader",
                                                    bookmarks = bookmarks
                                                )
                                                clipboard.setText(AnnotatedString(html))
                                                noteNotice = "OneNote HTML copied to clipboard"
                                            },
                                            modifier = Modifier.testTag("export_onenote_html_button")
                                        ) {
                                            Icon(Icons.Default.Download, contentDescription = "Export OneNote HTML", tint = safeInk)
                                        }
                                        if (onImportNotionMarkdown != null && activeBook != null) {
                                            KrazyTooltipIconButton(
                                                tooltip = "Import Notion .md notes",
                                                onClick = { showNotionImportModal = true },
                                                modifier = Modifier.testTag("import_notion_md_button")
                                            ) {
                                                Icon(Icons.Default.UploadFile, contentDescription = "Import Notion Markdown", tint = safeInk)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (bookmarks.isEmpty()) {
                            item {
                                Text(
                                    "No notes or bookmarks saved yet.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            items(bookmarks, key = { it.id }) { bm ->
                                val (meta, body) = remember(bm.note) { CloudSyncManager.decodeNotePayload(bm.note) }
                                val rowTitle = meta.title.ifBlank { bm.chapterTitle }.ifBlank { "Note" }
                                val rowBg = meta.bgColorHex?.let { Color(it) } ?: MaterialTheme.colorScheme.surface
                                val rowInk = ContrastAndTexture.enforceContrastHsl(
                                    meta.textColorHex?.let { Color(it) } ?: MaterialTheme.colorScheme.onSurface,
                                    rowBg,
                                    4.5f
                                )
                                val snippet = body.ifBlank { bm.excerpt }.replace('\n', ' ')

                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = rowBg,
                                    border = BorderStroke(1.dp, Color(bm.highlightColorHex)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 56.dp, max = 72.dp)
                                        .clickable {
                                            if (bm.isBookmark) {
                                                val loc = runCatching {
                                                    Json.decodeFromString<Locator>(bm.locatorJson)
                                                }.getOrDefault(Locator())
                                                onNavigateToLocator(loc)
                                                onDismiss()
                                            } else {
                                                editingNoteId = bm.id
                                                noteTitle = rowTitle
                                                noteBgHex = meta.bgColorHex
                                                noteTextHex = meta.textColorHex
                                                noteHighlightHex = meta.highlightColorHex ?: bm.highlightColorHex
                                                editorLines.clear()
                                                val splitLines = body.split('\n')
                                                if (splitLines.isEmpty()) editorLines.add("") else editorLines.addAll(splitLines)
                                                activeEditLine = editorLines.lastIndex.coerceAtLeast(0)
                                            }
                                        }
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            if (bm.isBookmark) Icons.Default.Bookmark else Icons.Default.Edit,
                                            contentDescription = if (bm.isBookmark) "Bookmark" else "Edit Note",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                rowTitle,
                                                style = MaterialTheme.typography.titleSmall,
                                                color = rowInk,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (snippet.isNotBlank()) {
                                                Text(
                                                    snippet,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = rowInk.copy(alpha = 0.78f),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                        IconButton(
                                            onClick = { onDeleteBookmark(bm.id) },
                                            modifier = Modifier.size(40.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Delete,
                                                contentDescription = "Delete note",
                                                tint = rowInk.copy(alpha = 0.75f),
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (showNotionImportModal && activeBook != null && onImportNotionMarkdown != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.45f))
                                .clickable { showNotionImportModal = false }
                                .padding(20.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = false) {},
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text("Import Notion Markdown", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                    OutlinedTextField(
                                        value = notionImportInput,
                                        onValueChange = { notionImportInput = it },
                                        minLines = 4,
                                        maxLines = 8,
                                        label = { Text("Paste .md content") },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(onClick = { showNotionImportModal = false }, modifier = Modifier.weight(1f)) {
                                            Text("Cancel")
                                        }
                                        Button(
                                            enabled = notionImportInput.isNotBlank(),
                                            onClick = {
                                                onImportNotionMarkdown(activeBook.id, notionImportInput)
                                                notionImportInput = ""
                                                showNotionImportModal = false
                                                noteNotice = "Notion notes imported"
                                            },
                                            modifier = Modifier.weight(1f)
                                        ) { Text("Import") }
                                    }
                                }
                            }
                        }
                    }
                }

                selectedTab == CompanionTab.IMAGES -> {
                    LazyColumn(
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        if (extractedImageNames.isEmpty()) {
                            item {
                                Text(
                                    "No embedded images indexed for this title.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            items(extractedImageNames) { imgName ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Default.Image, contentDescription = null)
                                        Spacer(Modifier.width(12.dp))
                                        Text(imgName, style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                            }
                        }
                    }
                }

                selectedTab == CompanionTab.DICTIONARY -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        OutlinedTextField(
                            value = dictQuery,
                            onValueChange = { dictQuery = it },
                            label = { Text("Search dictionaries") },
                            leadingIcon = { Icon(Icons.Default.Translate, contentDescription = null) },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("dictionary_query_input")
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        ) {
                            DictionaryPager(
                                results = dictResults,
                                modifier = Modifier.fillMaxSize(),
                                dictionaries = loadedDictionaries,
                                emptyText = if (dictQuery.isBlank()) {
                                    "Type a word to look it up in your installed dictionaries."
                                } else {
                                    "No entry found for \"$dictQuery\". Try another spelling or import a dictionary file."
                                },
                                onSaveDefinition = if (isInsideReader) {
                                    { def -> onLongPressDictResult(def) }
                                } else {
                                    null
                                },
                                saveLabel = "Actions",
                                testTagPrefix = "companion_dict"
                            )
                        }
                    }
                }

                selectedTab == CompanionTab.LIBRARY_STATS -> {
                    val totalTimeMin = allBooks.sumOf { it.readingTimeMs } / 60_000L
                    val totalPagesRead = allBooks.sumOf { it.pagesRead }
                    val completedCount = allBooks.count { it.progressFraction >= 0.98f }
                    val filtered = allBooks
                        .filter { !it.isMissing }
                        .filter {
                            librarySearchQuery.isBlank() ||
                                it.title.contains(librarySearchQuery, ignoreCase = true) ||
                                it.author.contains(librarySearchQuery, ignoreCase = true)
                        }
                        .sortedByDescending { it.progressFraction }

                    LazyColumn(
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        item {
                            OutlinedTextField(
                                value = librarySearchQuery,
                                onValueChange = { librarySearchQuery = it },
                                label = { Text("Search reading history & books") },
                                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("companion_library_search")
                            )
                        }
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                TelemetryStatCard("Books", "${allBooks.size}", Modifier.weight(1f))
                                TelemetryStatCard("Read Time", "${totalTimeMin}m", Modifier.weight(1f))
                                TelemetryStatCard("Pages", "$totalPagesRead", Modifier.weight(1f))
                                TelemetryStatCard("Finished", "$completedCount", Modifier.weight(1f))
                            }
                        }
                        items(filtered, key = { it.id }) { book ->
                            val fmt = runCatching { BookFormat.valueOf(book.format) }.getOrDefault(BookFormat.EPUB)
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selectedChildBook = book }
                                    .testTag("companion_parent_book_${book.id}")
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    CoverImage(
                                        uriString = book.uriString,
                                        format = fmt,
                                        cacheKey = book.coverCacheKey,
                                        contentDescription = book.title,
                                        modifier = Modifier.width(64.dp)
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            book.title,
                                            style = MaterialTheme.typography.titleMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        MetadataLinkText(
                                            label = "",
                                            field = MetadataShelfField.AUTHOR,
                                            value = book.author,
                                            onOpenShelf = onOpenShelf
                                        )
                                        Spacer(Modifier.height(6.dp))
                                        LinearProgressIndicator(
                                            progress = { book.progressFraction.coerceIn(0f, 1f) },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            "${(book.progressFraction * 100).roundToInt()}% • ${book.readingTimeMs / 60_000}m • ${book.pagesRead}/${book.totalPages}p • ${book.format}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun MarkdownBlocksPreview(
    blocks: List<MarkdownBlock>,
    modifier: Modifier = Modifier,
    customInkColor: Color? = null
) {
    val ink = customInkColor ?: MaterialTheme.colorScheme.onSurface
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        blocks.forEach { block ->
            when (block) {
                is MarkdownBlock.Heading -> {
                    val style = when (block.level) {
                        1 -> MaterialTheme.typography.headlineSmall
                        2 -> MaterialTheme.typography.titleLarge
                        else -> MaterialTheme.typography.titleMedium
                    }
                    Text(
                        block.text,
                        style = style,
                        fontWeight = FontWeight.Bold,
                        color = customInkColor ?: MaterialTheme.colorScheme.primary
                    )
                }
                is MarkdownBlock.BlockQuote -> {
                    Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .fillMaxHeight()
                                .background(MaterialTheme.colorScheme.primary)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            block.text,
                            style = MaterialTheme.typography.bodyMedium,
                            fontStyle = FontStyle.Italic,
                            color = ink.copy(alpha = 0.85f)
                        )
                    }
                }
                is MarkdownBlock.Bullet -> {
                    Row(modifier = Modifier.fillMaxWidth().padding(start = 6.dp)) {
                        Text("•  ", fontWeight = FontWeight.Bold, color = customInkColor ?: MaterialTheme.colorScheme.primary)
                        Text(block.text, style = MaterialTheme.typography.bodyMedium, color = ink, modifier = Modifier.weight(1f))
                    }
                }
                is MarkdownBlock.Code -> {
                    Text(
                        block.code,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = ink.copy(alpha = 0.8f),
                        modifier = Modifier.padding(4.dp)
                    )
                }
                is MarkdownBlock.Paragraph -> {
                    Text(block.text, style = MaterialTheme.typography.bodyMedium, color = ink)
                }
            }
        }
    }
}

@Composable
private fun CompanionBookChildDetail(
    book: BookEntity,
    chapters: List<ChapterStatEntity>,
    onOpenBook: () -> Unit,
    onOpenShelf: (ShelfLinkQuery) -> Unit
) {
    val fmt = runCatching { BookFormat.valueOf(book.format) }.getOrDefault(BookFormat.EPUB)
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                CoverImage(
                    uriString = book.uriString,
                    format = fmt,
                    cacheKey = book.coverCacheKey,
                    contentDescription = book.title,
                    modifier = Modifier.width(96.dp)
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(book.title, style = MaterialTheme.typography.headlineSmall)
                    MetadataShelfLinksRow(
                        author = book.author,
                        series = book.series,
                        genre = book.genre,
                        publisher = book.publisher,
                        year = book.year,
                        tagsCsv = book.tagsCsv,
                        onOpenShelf = onOpenShelf
                    )
                    Spacer(Modifier.height(4.dp))
                    Button(onClick = onOpenBook) {
                        Icon(Icons.Default.MenuBook, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Open in Reader")
                    }
                }
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TelemetryStatCard("Progress", "${(book.progressFraction * 100).roundToInt()}%", Modifier.weight(1f))
                TelemetryStatCard("Pages", "${book.pagesRead}/${book.totalPages}", Modifier.weight(1f))
                TelemetryStatCard("Chapters", "${book.totalChapters}", Modifier.weight(1f))
            }
            Spacer(Modifier.height(6.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TelemetryStatCard("Time", "${book.readingTimeMs / 60_000}m", Modifier.weight(1f))
                TelemetryStatCard("Format", book.format, Modifier.weight(1f))
                TelemetryStatCard("Size", "${(book.fileSizeBytes / 1024).coerceAtLeast(1)} KB", Modifier.weight(1f))
            }
        }

        item {
            Text("Chapter Breakdown", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        }
        if (chapters.isEmpty()) {
            item {
                Text(
                    "Open the book to measure chapter breakdowns.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            items(chapters, key = { it.chapterIndex }) { ch ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(ch.title, style = MaterialTheme.typography.titleSmall)
                            Text(
                                "${ch.estimatedPages} pages • ${ch.wordCount} words • ${ch.readingTimeMs / 1000}s",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            "${(ch.progressFraction * 100).roundToInt()}%",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TelemetryStatCard(label: String, value: String, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(modifier = Modifier.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
