package krazy.books.reader.ui.library

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import krazy.books.reader.data.db.BookStatus
import krazy.books.reader.data.db.MetadataValueCount
import krazy.books.reader.data.db.ShelfEntity
import krazy.books.reader.ui.components.MetadataShelfField
import krazy.books.reader.ui.components.ShelfLinkQuery

data class ShelfBatchEditRequest(
    val field: MetadataShelfField? = null,
    val status: BookStatus? = null,
    val oldValue: String? = null,
    val title: String
)

private val SHELF_STATUS_ORDER = listOf(BookStatus.FINISHED, BookStatus.READING, BookStatus.TO_BE_READ)
private val SHELF_FIELD_ORDER = listOf(
    MetadataShelfField.AUTHOR,
    MetadataShelfField.SERIES,
    MetadataShelfField.GENRE,
    MetadataShelfField.TAG,
    MetadataShelfField.PUBLISHER,
    MetadataShelfField.YEAR
)

private fun MetadataShelfField.shelfTitle(): String = if (this == MetadataShelfField.TAG) "Tags" else label

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ShelfMenuSheet(
    activeShelfLink: ShelfLinkQuery?,
    activeStatus: BookStatus?,
    activeCustomShelfId: Long?,
    shelves: List<ShelfEntity>,
    counts: Map<MetadataShelfField, List<MetadataValueCount>>,
    onSelectAll: () -> Unit,
    onSelectStatus: (BookStatus) -> Unit,
    onSelectShelfLink: (ShelfLinkQuery) -> Unit,
    onSelectCustomShelf: (Long) -> Unit,
    onCreateShelf: (String) -> Unit,
    onBatchEdit: (ShelfBatchEditRequest) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    var openField by remember { mutableStateOf<MetadataShelfField?>(null) }
    var showCreate by remember { mutableStateOf(false) }
    var newShelfName by remember { mutableStateOf("") }

    Surface(
        modifier = modifier
            .fillMaxSize()
            .testTag("shelf_menu_sheet"),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (openField != null) {
                        IconButton(onClick = { openField = null }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to shelves")
                        }
                    }
                    Text(
                        text = openField?.let { "Shelves · ${it.shelfTitle()}" } ?: "Shelves",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Close shelves")
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(bottom = 6.dp))

                if (openField == null) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .testTag("shelf_parent_list"),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        item(key = "all_books") {
                            ShelfRow(
                                label = "All Books",
                                selected = activeShelfLink == null &&
                                    activeStatus == null &&
                                    activeCustomShelfId == null,
                                onClick = {
                                    onSelectAll()
                                    onDismiss()
                                }
                            )
                        }
                        item(key = "ff") { HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp)) }
                        items(SHELF_STATUS_ORDER, key = { "status_${it.name}" }) { status ->
                            ShelfRow(
                                label = status.label,
                                selected = activeStatus == status,
                                onClick = {
                                    onSelectStatus(status)
                                    onDismiss()
                                },
                                onLongClick = {
                                    onBatchEdit(
                                        ShelfBatchEditRequest(
                                            status = status,
                                            title = "Change status for all books"
                                        )
                                    )
                                },
                                modifier = Modifier.testTag("shelf_status_${status.name.lowercase()}")
                            )
                        }
                        item(key = "mf") { HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp)) }
                        items(SHELF_FIELD_ORDER, key = { "field_${it.name}" }) { field ->
                            ShelfRow(
                                label = field.shelfTitle(),
                                selected = activeShelfLink?.field == field,
                                onClick = { openField = field },
                                onLongClick = {
                                    onBatchEdit(
                                        ShelfBatchEditRequest(
                                            field = field,
                                            oldValue = null,
                                            title = "Set ${field.shelfTitle()} for all books"
                                        )
                                    )
                                },
                                modifier = Modifier.testTag("shelf_parent_${field.name.lowercase()}"),
                                trailingCount = counts[field]?.sumOf { it.count }?.takeIf { it > 0 }
                            )
                        }
                        if (shelves.isNotEmpty()) {
                            item(key = "cf") { HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp)) }
                            items(shelves, key = { "custom_${it.id}" }) { shelf ->
                                ShelfRow(
                                    label = shelf.name,
                                    selected = activeCustomShelfId == shelf.id,
                                    onClick = {
                                        onSelectCustomShelf(shelf.id)
                                        onDismiss()
                                    }
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = { showCreate = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .testTag("shelf_create_button")
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Create new shelf")
                    }
                } else {
                    val field = openField!!
                    val values = counts[field].orEmpty()
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .testTag("shelf_child_list"),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (values.isEmpty()) {
                            item {
                                Text(
                                    "No ${field.shelfTitle().lowercase()} values yet.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }
                        items(values, key = { "val_${it.value}" }) { tuple ->
                            ShelfRow(
                                label = tuple.value,
                                trailingText = "${tuple.count}",
                                selected = activeShelfLink?.field == field &&
                                    activeShelfLink.value.equals(tuple.value, ignoreCase = true),
                                onClick = {
                                    onSelectShelfLink(ShelfLinkQuery(field, tuple.value))
                                    onDismiss()
                                },
                                onLongClick = {
                                    onBatchEdit(
                                        ShelfBatchEditRequest(
                                            field = field,
                                            oldValue = tuple.value,
                                            title = "Change ${field.shelfTitle()} \"${tuple.value}\""
                                        )
                                    )
                                },
                                modifier = Modifier.testTag("shelf_child_${field.name.lowercase()}_${tuple.value.hashCode()}")
                            )
                        }
                    }
                }
            }
    }

    if (showCreate) {
        InAppModalShell(title = "Create Shelf", onDismiss = { showCreate = false }) {
            OutlinedTextField(
                value = newShelfName,
                onValueChange = { newShelfName = it },
                label = { Text("Shelf title") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("create_shelf_title_input")
            )
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        if (newShelfName.isNotBlank()) {
                            onCreateShelf(newShelfName.trim())
                            newShelfName = ""
                            showCreate = false
                        }
                    },
                    modifier = Modifier.weight(1f).testTag("create_shelf_confirm")
                ) { Text("Create") }
                TextButton(
                    onClick = {
                        newShelfName = ""
                        showCreate = false
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("Cancel") }
            }
        }
    }
}

@Composable
fun ShelfBatchEditDialog(
    request: ShelfBatchEditRequest,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var value by remember(request) { mutableStateOf("") }
    InAppModalShell(title = request.title, onDismiss = onDismiss) {
        if (request.status != null) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Choose the new status for these books:",
                    style = MaterialTheme.typography.bodyMedium
                )
                BookStatus.entries.forEach { status ->
                    OutlinedCustomButton(
                        label = status.label,
                        onClick = { onConfirm(status.name) },
                        modifier = Modifier.fillMaxWidth().testTag("batch_status_${status.name.lowercase()}")
                    )
                }
            }
        } else {
            val field = request.field
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = {
                        Text(
                            if (request.oldValue != null) {
                                "Change ${field?.shelfTitle().orEmpty()} \"${request.oldValue}\" to"
                            } else {
                                "New ${field?.shelfTitle().orEmpty()}"
                            }
                        )
                    },
                    placeholder = {
                        Text(
                            "Leave blank for " + when (field) {
                                MetadataShelfField.AUTHOR -> "Unknown Author"
                                MetadataShelfField.SERIES -> "Unknown Series"
                                MetadataShelfField.GENRE -> "Unknown Genre"
                                MetadataShelfField.PUBLISHER -> "Unknown Publisher"
                                MetadataShelfField.YEAR -> "Unknown Year"
                                MetadataShelfField.TAG -> "Unknown Tags"
                                null -> "Unknown"
                            }
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("batch_edit_input")
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onConfirm(value) },
                        modifier = Modifier.weight(1f).testTag("batch_edit_confirm")
                    ) { Text("Apply") }
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f)
                    ) { Text("Cancel") }
                }
            }
        }
    }
}

@Composable
private fun OutlinedCustomButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    androidx.compose.material3.OutlinedButton(onClick = onClick, modifier = modifier) {
        Text(label)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ShelfRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    trailingText: String? = null,
    trailingCount: Int? = null
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f) else Color.Transparent,
        border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (trailingCount != null) {
                Text(
                    "$trailingCount",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (trailingText != null) {
                Text(
                    trailingText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
