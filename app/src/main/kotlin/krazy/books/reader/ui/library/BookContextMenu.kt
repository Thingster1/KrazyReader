package krazy.books.reader.ui.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import krazy.books.reader.data.db.BookEntity
import krazy.books.reader.data.db.BookStatus
import krazy.books.reader.data.db.resolvedSeriesNumber
import krazy.books.reader.model.BookFormat
import krazy.books.reader.ui.components.CoverImage
import krazy.books.reader.ui.components.KrazyContextMenu
import krazy.books.reader.ui.components.KrazyContextMenuItem

@Composable
fun BookContextMenu(
    book: BookEntity,
    onDismiss: () -> Unit,
    onBookInfo: () -> Unit,
    onEdit: () -> Unit,
    onStatusSelected: (BookStatus) -> Unit,
    onAddToShelf: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    var statusExpanded by remember { mutableStateOf(false) }
    val format = runCatching { BookFormat.valueOf(book.format) }.getOrDefault(BookFormat.EPUB)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.5f))
            .clickable { onDismiss() }
            .padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .clickable(enabled = false) {}
                .testTag("book_context_menu"),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                // Header: cover on the left; metadata lines aligned beside it, truncated on overflow.
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    CoverImage(
                        uriString = book.uriString,
                        format = format,
                        cacheKey = book.coverCacheKey,
                        coverPath = book.coverPath,
                        contentDescription = book.title,
                        modifier = Modifier.width(78.dp)
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(max = 128.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = book.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        HeaderMetadataLine("Author", book.author)
                        val seriesNumber = book.resolvedSeriesNumber()
                        HeaderMetadataLine(
                            "Series",
                            book.series.ifBlank { "Standalone" } +
                                if (book.series.isNotBlank() && seriesNumber.isNotBlank()) " #$seriesNumber" else ""
                        )
                        HeaderMetadataLine("Genre", book.genre)
                        HeaderMetadataLine("Publisher", book.publisher)
                        HeaderMetadataLine("Year", book.year)
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    KrazyContextMenuItem(
                        label = "Book Info",
                        onClick = onBookInfo,
                        leadingIcon = { Icon(Icons.Default.Info, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                        modifier = Modifier.testTag("book_menu_info"),
                        large = true
                    )
                    KrazyContextMenuItem(
                        label = "Edit",
                        onClick = onEdit,
                        leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                        modifier = Modifier.testTag("book_menu_edit"),
                        large = true
                    )
                    Box {
                        KrazyContextMenuItem(
                            label = "Status: ${book.status.label}",
                            onClick = { statusExpanded = true },
                            leadingIcon = { Icon(Icons.Default.Bookmark, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                            modifier = Modifier.testTag("book_menu_status"),
                            large = true
                        )
                        KrazyContextMenu(
                            expanded = statusExpanded,
                            onDismissRequest = { statusExpanded = false }
                        ) {
                            BookStatus.entries.forEach { option ->
                                KrazyContextMenuItem(
                                    label = option.label,
                                    selected = option == book.status,
                                    onClick = {
                                        statusExpanded = false
                                        onStatusSelected(option)
                                    },
                                    modifier = Modifier.testTag("book_menu_status_${option.name.lowercase()}"),
                                    large = true
                                )
                            }
                        }
                    }
                    KrazyContextMenuItem(
                        label = "Add to Shelf",
                        onClick = onAddToShelf,
                        leadingIcon = { Icon(Icons.Default.LibraryAdd, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                        modifier = Modifier.testTag("book_menu_add_to_shelf"),
                        large = true
                    )
                    KrazyContextMenuItem(
                        label = "Share",
                        onClick = onShare,
                        leadingIcon = { Icon(Icons.Default.Share, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
                        modifier = Modifier.testTag("book_menu_share"),
                        large = true
                    )
                    KrazyContextMenuItem(
                        label = "Delete",
                        onClick = onDelete,
                        leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                        modifier = Modifier.testTag("book_menu_delete"),
                        large = true
                    )
                }
            }
        }
    }
}

@Composable
fun DeleteBookConfirmDialog(
    bookTitle: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .clickable { onDismiss() }
            .padding(20.dp),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = false) {}
                .testTag("delete_book_confirm_dialog"),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text(
                    "Delete Book",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.heightIn(min = 10.dp))
                Text(
                    "Are you sure you want to delete $bookTitle?",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.heightIn(min = 16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("delete_book_cancel")
                    ) { Text("No") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = onConfirm,
                        modifier = Modifier.testTag("delete_book_confirm")
                    ) { Text("Yes") }
                }
            }
        }
    }
}

@Composable
private fun HeaderMetadataLine(label: String, value: String) {
    if (value.isBlank()) return
    Text(
        text = "$label: $value",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth()
    )
}
