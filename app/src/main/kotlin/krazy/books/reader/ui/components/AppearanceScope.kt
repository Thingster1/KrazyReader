package krazy.books.reader.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

enum class ApplyScope(val label: String) {
    LIBRARY("Library"),
    READER("Reader"),
    BOTH("Both")
}

@Composable
fun ApplyScopeSelector(
    title: String,
    selected: ApplyScope,
    onSelect: (ApplyScope) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(title, style = MaterialTheme.typography.labelLarge)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ApplyScope.entries.forEach { scope ->
                KrazyOutlinedChip(
                    label = scope.label,
                    selected = selected == scope,
                    onClick = { onSelect(scope) }
                )
            }
        }
    }
}
