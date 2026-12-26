package app.unidrive.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.unidrive.R

/** A white card with a hairline border: the basic surface for grouped content. */
@Composable
fun UniCard(padding: PaddingValues = PaddingValues(16.dp), spacing: Dp = 0.dp, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(padding), verticalArrangement = Arrangement.spacedBy(spacing), content = content)
    }
}

/** Small caps label above a group. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) =
    Text(text.uppercase(), modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

enum class Tone { Neutral, Ok, Warn, Bad, Info }

@Composable
private fun toneColors(t: Tone): Pair<Color, Color> = LocalUni.current.let {
    when (t) {
        Tone.Neutral -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
        Tone.Ok -> it.okBg to it.okText
        Tone.Warn -> it.warnBg to it.warnText
        Tone.Bad -> it.badBg to it.badText
        Tone.Info -> it.infoBg to it.infoText
    }
}

/** A small rounded status label: "Connected", "Paused", "Sign-in expired". */
@Composable
fun Badge(text: String, tone: Tone = Tone.Neutral) {
    val (bg, fg) = toneColors(tone)
    Text(text, Modifier.clip(RoundedCornerShape(12.dp)).background(bg).padding(horizontal = 9.dp, vertical = 3.dp), style = MaterialTheme.typography.labelSmall, color = fg, maxLines = 1)
}

/** A tinted banner with an icon: warnings, tips, update notices. */
@Composable
fun Note(text: String, tone: Tone, @DrawableRes icon: Int, modifier: Modifier = Modifier, title: String? = null, onClick: (() -> Unit)? = null, trailing: @Composable RowScope.() -> Unit = {}) {
    val (bg, fg) = toneColors(tone)
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(bg).let { if (onClick != null) it.clickable(onClick = onClick) else it }.padding(14.dp, 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Ic(icon, tint = fg, size = 20.dp)
        Column(Modifier.weight(1f)) {
            if (title != null) Text(title, style = MaterialTheme.typography.titleSmall, color = fg)
            Text(text, style = MaterialTheme.typography.bodySmall, color = fg)
        }
        trailing()
    }
}

/** The square colour key for an account. */
@Composable
fun AccountDot(index: Int, size: Dp = 10.dp) = Box(Modifier.size(size).clip(RoundedCornerShape(size * 0.3f)).background(accountColor(index)))

/** A bar split into coloured parts (fractions of the whole); the rest is the empty track. */
@Composable
fun Meter(parts: List<Pair<Float, Color>>, modifier: Modifier = Modifier, height: Dp = 10.dp) {
    Row(modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(height / 2)).background(MaterialTheme.colorScheme.surfaceVariant), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        val shown = parts.filter { it.first > 0.002f }
        shown.forEach { (f, c) -> Box(Modifier.weight(f.coerceAtMost(1f)).fillMaxHeight().background(c)) }
        val rest = 1f - shown.sumOf { it.first.toDouble() }.toFloat()
        if (rest > 0.002f) Spacer(Modifier.weight(rest))
    }
}

/** A list row: icon or tile, title, optional subtitle, optional trailing content. */
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    leading: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(14.dp))
            .let { if (onClick != null) it.clickable(onClickLabel = onClickLabel, onClick = onClick) else it }.padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        leading?.invoke()
        Column(Modifier.weight(1f)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = titleColor)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        trailing()
    }
}

/** An outlined icon in a row's leading slot. */
@Composable
fun RowIcon(@DrawableRes id: Int, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) = Ic(id, tint = tint, size = 22.dp)

/** A square tick box that matches the design (the whole row is the touch target, not this). */
@Composable
fun TickBox(checked: Boolean, enabled: Boolean = true) {
    val on = MaterialTheme.colorScheme.primary
    Box(
        Modifier.size(24.dp).clip(RoundedCornerShape(7.dp))
            .background(if (checked) on else MaterialTheme.colorScheme.surface)
            .border(2.dp, if (checked) on else MaterialTheme.colorScheme.outline, RoundedCornerShape(7.dp))
            .let { if (enabled) it else it.background(Color.Transparent) },
        Alignment.Center,
    ) { if (checked) Ic(R.drawable.ic_check, tint = MaterialTheme.colorScheme.onPrimary, size = 16.dp) }
}

/** A row that toggles a tick box; for picking accounts. */
@Composable
fun TickRow(checked: Boolean, onChange: (Boolean) -> Unit, title: String, subtitle: String? = null, enabled: Boolean = true, leading: (@Composable () -> Unit)? = null, badge: (@Composable () -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).clip(RoundedCornerShape(14.dp))
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        leading?.invoke()
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                badge?.invoke()
            }
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        TickBox(checked, enabled)
    }
}

/** A screen's top bar: a big title (or a back arrow and a smaller one) and actions on the right. */
@Composable
fun ScreenTitle(title: String, modifier: Modifier = Modifier, onBack: (() -> Unit)? = null, inset: Dp = 20.dp, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().padding(start = if (onBack != null) 4.dp else inset, end = if (inset < 20.dp) 0.dp else 8.dp, top = 12.dp, bottom = 4.dp).heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) IconButton(onBack) { Ic(R.drawable.ic_back, description = "Back") }
        Text(
            title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = if (onBack != null) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
        )
        actions()
    }
}

/** The colour tile that stands for a file (its extension) or a folder. */
@Composable
fun KindTile(isDir: Boolean, name: String, category: String?, size: Dp = 44.dp) {
    val c = if (isDir) MaterialTheme.colorScheme.primary else LocalCategoryColors.current.let { it[category] ?: it.getValue("Other") }
    Box(Modifier.size(size).clip(RoundedCornerShape(12.dp)).background(c.copy(alpha = if (LocalUni.current.dark) 0.18f else 0.12f)), Alignment.Center) {
        if (isDir) Ic(R.drawable.ic_folder, tint = c, size = size * 0.48f)
        else {
            val ext = name.substringAfterLast('.', "").uppercase().take(4)
            if (ext.isEmpty() || ext == name.uppercase()) Ic(R.drawable.ic_file, tint = c, size = size * 0.48f)
            else Text(ext, style = MaterialTheme.typography.labelSmall, color = c, maxLines = 1)
        }
    }
}

/** System / Light / Dark style picker. */
@Composable
fun <T> Segmented(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Row(Modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(3.dp)) {
        options.forEach { (v, label) ->
            val on = v == selected
            Box(
                Modifier.heightIn(min = 36.dp).clip(RoundedCornerShape(10.dp)).background(if (on) MaterialTheme.colorScheme.surface else Color.Transparent)
                    .clickable(role = Role.RadioButton, onClickLabel = label) { onSelect(v) }.padding(horizontal = 12.dp),
                Alignment.Center,
            ) { Text(label, style = MaterialTheme.typography.labelMedium, color = if (on) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
fun HSpace(w: Dp) = Spacer(Modifier.width(w))
