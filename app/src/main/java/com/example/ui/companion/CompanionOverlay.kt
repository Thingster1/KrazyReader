package com.example.ui.companion

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.db.BookEntity
import com.example.data.db.BookmarkEntity
import com.example.data.db.ChapterStatEntity
import com.example.data.db.ReadingSessionEntity
import com.example.model.BookFormat
import com.example.model.Locator
import com.example.model.TocEntry
import com.example.services.dictionary.DictionaryDefinition
import com.example.services.dictionary.DictionaryEngine
import com.example.ui.components.CoverImage
import com.example.ui.components.MetadataLinkText
import com.example.ui.components.MetadataShelfField
import com.example.ui.components.MetadataShelfLinksRow
import com.example.ui.components.ShelfLinkQuery
import kotlinx.serialization.json.Json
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
    extractedImageNames: List<String>,
    recentSessions: List<ReadingSessionEntity>,
    dictionaryEngine: DictionaryEngine,
    initialDictQuery: String = "",
    initialTab: CompanionTab = if (isInsideReader) CompanionTab.BOOKMARKS else CompanionTab.LIBRARY_STATS,
    onNavigateToLocator: (Locator) -> Unit,
    onDeleteBookmark: (Long) -> Unit,
    onOpenBook: (BookEntity) -> Unit,
    onOpenShelf: (ShelfLinkQuery) -> Unit,
    onLongPressDictResult: (DictionaryDefinition) -> Unit,
    onDismiss: () -> Unit
) {
    var selectedTab by remember(initialTab) { mutableStateOf(initialTab) }
    var selectedChildBook by remember { mutableStateOf<BookEntity?>(null) }
    var librarySearchQuery by remember { mutableStateOf("") }
    var dictQuery by remember(initialDictQuery) { mutableStateOf(initialDictQuery) }
    var dictResults by remember { mutableStateOf<List<DictionaryDefinition>>(emptyList()) }

    LaunchedEffect(dictQuery) {
        dictResults = if (dictQuery.isNotBlank()) dictionaryEngine.lookup(dictQuery) else emptyList()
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
            // Header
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
                        else "Telemetry, Bookmarks & Lexicon",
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
                    val childChapters = if (child.id == currentBook?.id && tocEntries.isNotEmpty()) {
                        tocEntries.mapIndexed { idx, toc ->
                            ChapterStatEntity(
                                bookId = child.id,
                                chapterIndex = idx,
                                title = toc.title,
                                wordCount = toc.wordCount,
                                estimatedPages = toc.estimatedPages.coerceAtLeast(1),
                                progressFraction = if (child.progressFraction >= (idx + 1f) / tocEntries.size) 1f else 0f
                            )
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
                    LazyColumn(
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        if (bookmarks.isEmpty()) {
                            item {
                                Text(
                                    "No bookmarks or highlights yet. Select text or tap Bookmark while reading.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            items(bookmarks, key = { it.id }) { bm ->
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            val loc = runCatching {
                                                Json.decodeFromString<Locator>(bm.locatorJson)
                                            }.getOrDefault(Locator())
                                            onNavigateToLocator(loc)
                                            onDismiss()
                                        }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            Icons.Default.Bookmark,
                                            contentDescription = "Bookmark",
                                            tint = MaterialTheme.colorScheme.secondary
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(bm.chapterTitle, style = MaterialTheme.typography.titleSmall)
                                            if (bm.excerpt.isNotBlank()) {
                                                Text(
                                                    "\"${bm.excerpt}\"",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            if (bm.note.isNotBlank()) {
                                                Text(
                                                    bm.note,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                        }
                                        IconButton(onClick = { onDeleteBookmark(bm.id) }) {
                                            Icon(Icons.Default.Delete, contentDescription = "Delete bookmark")
                                        }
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
                                Card(modifier = Modifier.fillMaxWidth()) {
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
                            label = { Text("Query StarDict / slob / MDict / Babylon") },
                            leadingIcon = { Icon(Icons.Default.Translate, contentDescription = null) },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("dictionary_query_input")
                        )
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            if (dictResults.isEmpty() && dictQuery.isNotBlank()) {
                                item {
                                    Text(
                                        "No entry found for \"$dictQuery\". Try \"folio\", \"palimpsest\", \"reflow\", or import a StarDict/slob/MDict/BGL file.",
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                }
                            } else {
                                items(dictResults) { def ->
                                    Card(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .combinedClickable(
                                                onClick = {},
                                                onLongClick = { onLongPressDictResult(def) }
                                            )
                                            .testTag("dict_result_card")
                                    ) {
                                        Column(modifier = Modifier.padding(14.dp)) {
                                            Text(
                                                "${def.headword}  •  ${def.format.name}",
                                                style = MaterialTheme.typography.titleSmall,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                            Spacer(Modifier.height(4.dp))
                                            Text(def.definition, style = MaterialTheme.typography.bodyMedium)
                                            Spacer(Modifier.height(4.dp))
                                            Text(
                                                "Source: ${def.sourceName} (long-press for actions)",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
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
                        .sortedByDescending { it.progressFraction } // arranged by competency/progress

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
                        // Single-column Parent list arranged by competency with 2:3 FIT_XY covers
                        items(filtered, key = { it.id }) { book ->
                            val fmt = runCatching { BookFormat.valueOf(book.format) }.getOrDefault(BookFormat.EPUB)
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selectedChildBook = book }
                                    .testTag("companion_parent_book_${book.id}"),
                                shape = RoundedCornerShape(14.dp)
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
                    Surface(
                        color = MaterialTheme.colorScheme.primary,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.clickable { onOpenBook() }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.MenuBook, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Open in Reader", color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }

        // 6 Most Important Quick Stats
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
                Card(modifier = Modifier.fillMaxWidth()) {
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
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
