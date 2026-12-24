package krazy.books.reader.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import krazy.books.reader.data.db.BookEntity
import krazy.books.reader.data.db.BookStatus
import krazy.books.reader.data.db.resolvedSeriesNumber
import krazy.books.reader.model.BookFormat
import krazy.books.reader.ui.components.BookDescriptionText
import krazy.books.reader.ui.components.CoverImage
import krazy.books.reader.ui.components.KrazyStatusDropdown
import krazy.books.reader.ui.components.MetadataLinkText
import krazy.books.reader.ui.components.MetadataShelfField
import krazy.books.reader.ui.components.SeriesAndNumberLink
import krazy.books.reader.ui.components.ShelfLinkQuery

@Composable
fun BookInfoFullScreen(
    book: BookEntity,
    onDismiss: () -> Unit,
    onOpenShelf: (ShelfLinkQuery) -> Unit,
    onStatusSelected: (BookStatus) -> Unit,
    onEdit: () -> Unit
) {
    BackHandler { onDismiss() }
    val format = runCatching { BookFormat.valueOf(book.format) }.getOrDefault(BookFormat.EPUB)

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .testTag("book_info_fullscreen"),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("book_info_back_button")
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to Library")
                }
                Text(
                    "Book Info",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(onClick = onEdit) { Text("Edit") }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CoverImage(
                    uriString = book.uriString,
                    format = format,
                    cacheKey = book.coverCacheKey,
                    coverPath = book.coverPath,
                    contentDescription = book.title,
                    modifier = Modifier.width(96.dp)
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = book.title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (book.author.isNotBlank()) {
                        Text(
                            text = book.author,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            BookInfoFieldRow("Title", book.title)
            BookInfoLinkRow("Author", MetadataShelfField.AUTHOR, book.author, onOpenShelf)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                BookInfoFieldLabel("Series")
                if (book.series.isBlank()) {
                    Text(
                        text = "Standalone",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    SeriesAndNumberLink(
                        series = book.series,
                        seriesNumber = book.resolvedSeriesNumber(),
                        onOpenShelf = onOpenShelf,
                        label = "",
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            BookInfoLinkRow("Genre", MetadataShelfField.GENRE, book.genre, onOpenShelf)
            BookInfoLinkRow("Publisher", MetadataShelfField.PUBLISHER, book.publisher, onOpenShelf)
            BookInfoLinkRow("Year", MetadataShelfField.YEAR, book.year, onOpenShelf)
            BookInfoFieldRow("Type", format.displayLabel)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                BookInfoFieldLabel("Status")
                KrazyStatusDropdown(
                    status = book.status,
                    onStatusSelected = onStatusSelected,
                    modifier = Modifier.padding(top = 1.dp)
                )
            }

            val tags = book.tagsCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (tags.isEmpty()) {
                BookInfoFieldRow("Tags", "—")
            } else {
                tags.forEach { tag ->
                    BookInfoLinkRow("Tag", MetadataShelfField.TAG, tag, onOpenShelf)
                }
            }

            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        "Description",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (book.description.isBlank()) {
                        Text(
                            "—",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        BookDescriptionText(markdown = book.description)
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun BookInfoFieldLabel(label: String) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun BookInfoFieldRow(label: String, value: String) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        BookInfoFieldLabel(label)
        Text(
            text = value.ifBlank { "—" },
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun BookInfoLinkRow(
    label: String,
    field: MetadataShelfField,
    value: String,
    onOpenShelf: (ShelfLinkQuery) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        BookInfoFieldLabel(label)
        if (value.isBlank()) {
            Text(
                text = "—",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            MetadataLinkText(
                label = "",
                field = field,
                value = value,
                onOpenShelf = onOpenShelf,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
