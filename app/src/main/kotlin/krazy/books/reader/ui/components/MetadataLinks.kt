package krazy.books.reader.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

enum class MetadataShelfField(val label: String) {
    AUTHOR("Author"),
    SERIES("Series"),
    GENRE("Genre"),
    PUBLISHER("Publisher"),
    YEAR("Year"),
    TAG("Tag")
}

data class ShelfLinkQuery(
    val field: MetadataShelfField,
    val value: String
)

/**
 * Global Rule #5:
 * Author, genre, year, publisher, series, and tags are clickable links to Books shelves
 * wherever they are displayed, with zero solid pill fills.
 */
@Composable
fun MetadataLinkText(
    label: String,
    field: MetadataShelfField,
    value: String,
    onOpenShelf: (ShelfLinkQuery) -> Unit,
    modifier: Modifier = Modifier
) {
    if (value.isBlank()) return
    Text(
        text = if (label.isBlank()) value else "$label: $value",
        style = MaterialTheme.typography.bodyMedium.copy(
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Medium,
            textDecoration = TextDecoration.Underline
        ),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clickable { onOpenShelf(ShelfLinkQuery(field, value)) }
            .padding(vertical = 2.dp)
            .testTag("shelf_link_${field.name.lowercase()}")
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MetadataShelfLinksRow(
    author: String,
    series: String,
    genre: String,
    publisher: String,
    year: String,
    tagsCsv: String,
    onOpenShelf: (ShelfLinkQuery) -> Unit,
    modifier: Modifier = Modifier
) {
    val links = buildList {
        if (author.isNotBlank()) add(ShelfLinkQuery(MetadataShelfField.AUTHOR, author))
        if (series.isNotBlank()) add(ShelfLinkQuery(MetadataShelfField.SERIES, series))
        if (genre.isNotBlank()) add(ShelfLinkQuery(MetadataShelfField.GENRE, genre))
        if (publisher.isNotBlank()) add(ShelfLinkQuery(MetadataShelfField.PUBLISHER, publisher))
        if (year.isNotBlank()) add(ShelfLinkQuery(MetadataShelfField.YEAR, year))
        tagsCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { tag ->
            add(ShelfLinkQuery(MetadataShelfField.TAG, tag))
        }
    }

    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        links.forEach { link ->
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = Color.Transparent,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .clickable { onOpenShelf(link) }
                    .testTag("shelf_chip_${link.field.name.lowercase()}")
            ) {
                Text(
                    text = "${link.field.label}: ${link.value}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }
    }
}
