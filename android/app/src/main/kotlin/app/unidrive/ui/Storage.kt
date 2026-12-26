package app.unidrive.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.unidrive.AppModel

@Composable
private fun typeColor(c: String): Color = LocalCategoryColors.current.let { it[c] ?: it.getValue("Other") }

@Composable
private fun Legend(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(8.dp).clip(RoundedCornerShape(2.dp)).background(color))
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun StorageScreen(model: AppModel) {
    val u = model.usage
    var showAll by rememberSaveable { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { ScreenTitle("Storage", inset = 4.dp) { RefreshAction(model) } }
        if (u == null) {
            item { Box(Modifier.fillMaxWidth().padding(top = 80.dp), Alignment.Center) { WorkingMark(64.dp, description = "Reading your drives") } }
            return@LazyColumn
        }
        item {
            UniCard(PaddingValues(18.dp), 10.dp) {
                val total = u.poolTotal
                if (total != null) {
                    Text("Free in your pool", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(fmtBytes(u.poolFree ?: 0), style = MaterialTheme.typography.headlineLarge)
                        Text("of ${fmtBytes(total)}", Modifier.padding(bottom = 5.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    Text("Stored in your pool", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(fmtBytes(u.poolUsed), style = MaterialTheme.typography.headlineLarge)
                }
                // One segment per account (its UniDrive files), then everything else Google holds.
                val whole = (total ?: u.poolUsed).coerceAtLeast(1).toFloat()
                val accounts = model.pool?.accounts.orEmpty()
                val ours = u.drives.map { d -> d.unidriveBytes / whole to accountColor(accounts.indexOfFirst { it.id == d.id }) }
                val other = (u.poolUsed - u.drives.sumOf { it.unidriveBytes }).coerceAtLeast(0) / whole
                Meter(ours + (other to MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)), height = 12.dp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    u.drives.forEach { d -> Legend(accountColor(accounts.indexOfFirst { it.id == d.id }), "Account ${accounts.indexOfFirst { it.id == d.id } + 1}") }
                    Legend(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f), "Other Google files")
                }
                Text(
                    "${u.files} file${if (u.files == 1) "" else "s"} · ${fmtBytes(u.storedBytes)} stored by UniDrive",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (u.byType.isNotEmpty()) {
            item { SectionLabel("By type", Modifier.padding(top = 4.dp)) }
            item {
                UniCard(PaddingValues(16.dp, 10.dp), 4.dp) {
                    val most = u.byType.maxOf { it.bytes }.coerceAtLeast(1).toFloat()
                    u.byType.forEach { t ->
                        Column(Modifier.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(typeColor(t.category)))
                                Text(t.category, Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text("${fmtBytes(t.bytes)} · ${t.files} file${if (t.files == 1) "" else "s"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Meter(listOf(t.bytes / most to typeColor(t.category)), height = 6.dp)
                        }
                    }
                }
            }
        }
        if (u.largest.isNotEmpty()) {
            item { SectionLabel("Largest files", Modifier.padding(top = 4.dp)) }
            item {
                UniCard(PaddingValues(6.dp)) {
                    (if (showAll) u.largest else u.largest.take(3)).forEach { (path, size) ->
                        val name = path.substringAfterLast('/')
                        ListRow(
                            name, subtitle = path.substringBeforeLast('/', "").removePrefix("/").ifEmpty { "My drive" },
                            leading = { KindTile(false, name, app.unidrive.engine.Categories.forName(name), 38.dp) },
                        ) { Text(fmtBytes(size), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Clip) }
                    }
                    if (u.largest.size > 3) TextButton({ showAll = !showAll }) { Text(if (showAll) "Show fewer" else "Show all ${u.largest.size}") }
                }
            }
        }
    }
}
