package krazy.books.reader.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import krazy.books.reader.services.dictionary.DictionaryDefinition
import krazy.books.reader.services.dictionary.LoadedDictionaryInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class DictionaryPage(
    val key: String,
    val sourceName: String,
    val definitions: List<DictionaryDefinition>
)

/**
 * Shows one dictionary at a time. Definitions belonging to the same dictionary
 * are stacked vertically (and scroll), while arrow taps or a horizontal swipe
 * move to the next/previous dictionary.
 *
 * The caller must provide a bounded height (e.g. a weighted Box or a fixed
 * height container) because the pager fills the remaining vertical space.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DictionaryPager(
    results: List<DictionaryDefinition>,
    modifier: Modifier = Modifier,
    dictionaries: List<LoadedDictionaryInfo> = emptyList(),
    emptyText: String = "No offline definition found.",
    onSaveDefinition: ((DictionaryDefinition) -> Unit)? = null,
    saveLabel: String = "Save",
    testTagPrefix: String = "dict_result"
) {
    val pages = remember(results) {
        results.groupBy { it.sourceId.ifBlank { it.sourceName } }
            .values
            .map { defs ->
                DictionaryPage(
                    key = defs.first().sourceId.ifBlank { defs.first().sourceName },
                    sourceName = defs.first().sourceName.ifBlank { "Dictionary" },
                    definitions = defs
                )
            }
    }

    if (pages.isEmpty()) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Text(
                text = emptyText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }

    val pagerState = rememberPagerState(pageCount = { pages.size })
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var copiedKey by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(copiedKey) {
        if (copiedKey != null) {
            delay(1400)
            copiedKey = null
        }
    }

    Column(modifier = modifier) {
        val activePage = pages[pagerState.currentPage.coerceIn(0, pages.lastIndex)]
        val info = remember(activePage.key, activePage.sourceName, dictionaries) {
            dictionaries.firstOrNull { it.id == activePage.key }
                ?: dictionaries.firstOrNull { it.name == activePage.sourceName }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                enabled = pagerState.currentPage > 0,
                onClick = {
                    scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) }
                },
                modifier = Modifier.testTag("${testTagPrefix}_prev")
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Previous dictionary")
            }
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = activePage.sourceName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val meta = buildList {
                    val count = activePage.definitions.size
                    add("$count definition${if (count == 1) "" else "s"}")
                    info?.author?.takeIf { it.isNotBlank() }?.let { add(it) }
                    info?.language?.takeIf { it.isNotBlank() }?.let { add(it) }
                }.joinToString(" • ")
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!info?.description.isNullOrBlank()) {
                    Text(
                        text = info!!.description,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            IconButton(
                enabled = pagerState.currentPage < pages.lastIndex,
                onClick = {
                    scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) }
                },
                modifier = Modifier.testTag("${testTagPrefix}_next")
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Next dictionary")
            }
        }

        if (pages.size > 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                repeat(pages.size) { index ->
                    val selected = index == pagerState.currentPage
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 3.dp)
                            .size(if (selected) 8.dp else 6.dp)
                            .background(
                                color = if (selected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.outlineVariant,
                                shape = CircleShape
                            )
                    )
                }
            }
        }

        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            key = { pages[it].key }
        ) { index ->
            val page = pages[index]
            val scrollState = rememberScrollState()
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                page.definitions.forEachIndexed { defIndex, definition ->
                    val key = "${definition.sourceId}:${definition.headword}:$defIndex"
                    DefinitionBlock(
                        definition = definition,
                        copied = copiedKey == key,
                        onCopy = {
                            clipboard.setText(
                                AnnotatedString("${definition.headword}: ${definition.definition}")
                            )
                            copiedKey = key
                        },
                        onSave = onSaveDefinition?.let { save -> { save(definition) } },
                        saveLabel = saveLabel,
                        testTag = "${testTagPrefix}_${definition.sourceId}_$defIndex"
                    )
                    if (defIndex < page.definitions.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun DefinitionBlock(
    definition: DictionaryDefinition,
    copied: Boolean,
    onCopy: () -> Unit,
    onSave: (() -> Unit)?,
    saveLabel: String,
    testTag: String
) {
    Column(modifier = Modifier.fillMaxWidth().testTag(testTag)) {
        Text(
            text = definition.headword,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = definition.definition,
            style = MaterialTheme.typography.bodyMedium,
            lineHeight = 21.sp
        )
        Spacer(Modifier.height(4.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onCopy) {
                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (copied) "Copied" else "Copy")
            }
            if (onSave != null) {
                TextButton(onClick = onSave) {
                    Icon(Icons.Default.BookmarkAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(saveLabel)
                }
            }
        }
    }
}
