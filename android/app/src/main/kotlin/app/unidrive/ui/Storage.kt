package app.unidrive.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.unidrive.AppModel
import app.unidrive.engine.DriveUsage

private fun typeColor(c: String) = CategoryColors[c] ?: CategoryColors.getValue("Other")

/**
 * A bar for one drive: UniDrive's own files by type, then everything else on the account
 * (Gmail, Photos, …), then what's free. Unlimited drives show only the first two.
 */
@Composable
fun DriveMeter(d: DriveUsage, modifier: Modifier = Modifier) {
    val total = d.total
    val used = d.used ?: 0L
    val ours = d.unidriveBytes.coerceAtMost(used.coerceAtLeast(d.unidriveBytes))
    val other = (used - ours).coerceAtLeast(0)
    val whole = (total ?: (ours + other)).coerceAtLeast(1L)
    val free = if (total == null) 0L else (total - ours - other).coerceAtLeast(0)
    val grey = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
    Row(modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
        @Composable fun seg(bytes: Long, color: Color) { if (bytes > 0) Box(Modifier.weight(bytes.toFloat() / whole).fillMaxSize().background(color)) }
        d.byType.entries.sortedByDescending { it.value }.forEach { seg(it.value, typeColor(it.key)) }
        seg(other, grey)
        if (free > 0) Box(Modifier.weight(free.toFloat() / whole).fillMaxSize())
    }
}

@Composable
private fun Legend(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Text(text, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun StorageScreen(model: AppModel) {
    val u = model.usage
    if (u == null) { Box(Modifier.fillMaxSize(), Alignment.Center) { Text("Nothing to show yet.", color = MaterialTheme.colorScheme.onSurfaceVariant) }; return }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Your pool", style = MaterialTheme.typography.titleMedium)
                Text(
                    u.poolTotal.let { pt -> if (pt == null) "${fmtBytes(u.poolUsed)} used on connected drives"
                    else "${fmtBytes(u.poolUsed)} of ${fmtBytes(pt)} used · ${fmtBytes(u.poolFree ?: 0)} free" },
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text("${u.files} file${if (u.files == 1) "" else "s"} · ${fmtBytes(u.storedBytes)} stored with UniDrive",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (u.byType.isNotEmpty()) {
            item { Text("By type", style = MaterialTheme.typography.titleMedium) }
            items(u.byType, key = { it.category }) { t ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(typeColor(t.category)))
                    Text(t.category, Modifier.weight(1f))
                    Text("${t.files} · ${fmtBytes(t.bytes)}", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        item { Text("Drives", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 6.dp)) }
        items(u.drives, key = { it.id }) { d ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(d.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (d.status != "ok") Text(d.message.ifEmpty { "Can't reach this drive right now." }, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                else {
                    DriveMeter(d)
                    Text(
                        (d.total.let { t -> if (t == null) "${fmtBytes(d.used ?: 0)} used" else "${fmtBytes(d.used ?: 0)} of ${fmtBytes(t)}" }) +
                            " · UniDrive ${fmtBytes(d.unidriveBytes)}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (u.largest.isNotEmpty()) {
            item { Text("Largest files", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 6.dp)) }
            items(u.largest, key = { it.first }) { (path, size) ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(path.removePrefix("/"), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                    Text(fmtBytes(size), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        item { Legend(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f), "Grey in a bar: other things on the account (Gmail, Photos…)") }
    }
}
