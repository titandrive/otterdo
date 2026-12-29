package io.github.titandrive.otterdo

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp

/** This app's own colours, shown until a theme has been read from OpenTodo. */
object OwnTheme {
    const val SAME = "Same as OpenTodo"
    val LIGHT = Swatch(0xffeff1f5.toInt(), 0xffe6e9ef.toInt(), 0xff4c4f69.toInt(), listOf(0xff8839ef.toInt(), 0xfffe640b.toInt(), 0xff1e66f5.toInt()))
    val DARK = Swatch(0xff24273a.toInt(), 0xff1e2030.toInt(), 0xffcad3f5.toInt(), listOf(0xffc6a0f6.toInt(), 0xfff5a97f.toInt(), 0xff8aadf4.toInt()))
}

/** A row that opens something: a title over a note, a picture before them, and what is set and a chevron, or [action], after. */
@Composable
fun NavRow(title: String, subtitle: String?, leading: (@Composable () -> Unit)? = null, enabled: Boolean = true, value: String? = null, action: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    val tick = rememberHaptic()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled) { tick(); onClick() }
            .alpha(if (enabled) 1f else 0.38f)
            .padding(vertical = 8.dp),
    ) {
        leading?.let {
            it()
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = noteColor(), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        value?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(end = 8.dp)) }
        action?.invoke() ?: Icon(painterResource(R.drawable.ic_chevron_right), null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
    }
}

/** A theme in miniature: its page colour, a line of text, and three of its colours as dots. */
@Composable
fun ThemeSwatch(s: Swatch?, modifier: Modifier = Modifier.size(width = 46.dp, height = 38.dp)) {
    val shape = RoundedCornerShape(10.dp)
    if (s == null) {
        Box(modifier.clip(shape).background(MaterialTheme.colorScheme.background))
        return
    }
    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier
            .clip(shape)
            .background(Color(s.page))
            .border(1.dp, Color(s.edge), shape)
            .padding(6.dp),
    ) {
        Box(Modifier.fillMaxWidth().height(5.dp).clip(CircleShape).background(Color(s.text).copy(alpha = 0.7f)))
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            s.dots.forEach { Box(Modifier.size(8.dp).clip(CircleShape).background(Color(it))) }
        }
    }
}

/** A bottom sheet to tick any of [options] ([id] to name). [onChange] gets the ones not ticked after each tap; the sheet stays. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChecksSheet(title: String, options: List<Pair<String, String>>, hidden: Set<String>, icon: (String) -> Int?, onDismiss: () -> Unit, onChange: (Set<String>) -> Unit) {
    val tick = rememberHaptic()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        // As in PickerSheet: what is left of a scroll at its ends stays here, or the sheet bounces.
        val keepScroll = remember {
            object : NestedScrollConnection {
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) = available
                override suspend fun onPostFling(consumed: Velocity, available: Velocity) = available
            }
        }
        val accent = MaterialTheme.colorScheme.primary
        val every = options.none { it.first in hidden }
        Column(Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.75f).dp).padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text(
                    stringResource(if (every) R.string.menu_none else R.string.menu_every),
                    style = MaterialTheme.typography.labelLarge, color = accent,
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { tick(); onChange(if (every) options.mapTo(HashSet()) { it.first } else emptySet()) }
                        .padding(horizontal = 12.dp, vertical = 14.dp),
                )
            }
            Column(
                Modifier
                    .weight(1f, fill = false)
                    .nestedScroll(keepScroll)
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 24.dp),
            ) {
                for ((id, name) in options) {
                    val on = id !in hidden
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .toggleable(on, role = Role.Checkbox) { tick(); onChange(if (on) hidden + id else hidden - id) }
                            .padding(horizontal = 12.dp),
                    ) {
                        icon(id)?.let {
                            Icon(painterResource(it), null, tint = noteColor(), modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(14.dp))
                        }
                        Text(name, style = MaterialTheme.typography.bodyLarge, color = if (on) MaterialTheme.colorScheme.onSurface else noteColor(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (on) Icon(painterResource(R.drawable.ic_check), null, tint = accent, modifier = Modifier.padding(start = 12.dp).size(22.dp))
                    }
                }
            }
        }
    }
}

/** A bottom sheet listing [options], the picked one highlighted and ticked. Tapping one picks it and closes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> PickerSheet(
    title: String,
    options: List<T>,
    selected: T,
    name: (T) -> String,
    detail: (T) -> String? = { null },
    leading: (@Composable (T) -> Unit)? = null,
    onDismiss: () -> Unit,
    onSelect: (T) -> Unit,
) {
    val tick = rememberHaptic()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        // The title fixed, the options scrolling below it. The list keeps whatever scroll or fling
        // is left over at its ends: passed on, it moved the sheet, which snapped back, so it bounced.
        val keepScroll = remember {
            object : NestedScrollConnection {
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) = available
                override suspend fun onPostFling(consumed: Velocity, available: Velocity) = available
            }
        }
        val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.75f).dp
        Column(Modifier.heightIn(max = maxHeight).padding(horizontal = 16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .weight(1f, fill = false)
                    .nestedScroll(keepScroll)
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 24.dp),
            ) {
                options.forEach { option ->
                    val on = option == selected
                    val accent = MaterialTheme.colorScheme.primary
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(if (on) accent.copy(alpha = 0.14f) else Color.Transparent)
                            .border(2.dp, if (on) accent else Color.Transparent, RoundedCornerShape(16.dp))
                            .clickable { tick(); onSelect(option) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        leading?.let {
                            it(option)
                            Spacer(Modifier.width(12.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                name(option),
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (on) accent else MaterialTheme.colorScheme.onSurface,
                            )
                            detail(option)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = noteColor()) }
                        }
                        if (on) Icon(painterResource(R.drawable.ic_check), "Selected", tint = accent, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

/**
 * The theme's part of the Appearance card: the theme, light or dark or as the phone is. The themes are the server's and
 * the account's own; the first choice, and the one until another is made, is whatever OpenTodo
 * itself is set to ([follow]). [light] and [dark] are the variants in use.
 */
@Composable
fun ThemeRows(
    light: Skin?, dark: Skin?, follow: Boolean, mode: String, skins: List<Skin>, picking: Boolean, busy: Boolean, note: String?,
    onOpen: (Boolean) -> Unit, onChoose: (Family?) -> Unit, onMode: (String) -> Unit,
) {
    if (!Theme.supported) {
        Text("Themes need Android 12 or later.", style = MaterialTheme.typography.bodySmall, color = noteColor())
        return
    }
    // The side this page is in, which a theme's picture is drawn for.
    val night = isSystemInDarkTheme()
    val families = remember(skins) { Families.of(skins) }
    // The one in use: the pair as chosen, else the theme this side of the phone is showing (OpenTodo
    // may be set to one theme for light and another for dark).
    val showing = (if (night) dark else light) ?: light ?: dark
    val chosen = families.firstOrNull { it.isChosen(light?.key, dark?.key) }
        ?: showing?.let { s -> families.firstOrNull { it.light?.key == s.key || it.dark?.key == s.key } ?: Family(s.name, light, dark) }
    val options: List<Family?> = families + listOfNotNull(chosen?.takeIf { it !in families })
    val inUse = ((if (night) dark else light) ?: light ?: dark)?.let { Skins.swatch(it.tokens) } ?: if (night) OwnTheme.DARK else OwnTheme.LIGHT
    fun swatch(f: Family?): Swatch? = if (f == null) inUse else f.side(night)?.let { Skins.swatch(it.tokens) }
    fun detail(f: Family?): String = when {
        f == null -> listOfNotNull(light?.name, dark?.name).distinct().joinToString(" \u00b7 ").ifEmpty { if (busy) "Reading\u2026" else "Not read yet" }
        f.source == "instance" -> f.detail + ", from your server"
        else -> f.detail
    }
    NavRow(title = chosen?.name ?: if (busy) "Reading\u2026" else "Not read yet", subtitle = if (follow) "Theme, as in OpenTodo" else "Theme", leading = { ThemeSwatch(swatch(chosen)) }) { onOpen(true) }
    PillSegmented(listOf("system", "light", "dark"), mode, { it.replaceFirstChar(Char::uppercase) }) { onMode(it) }
    note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = noteColor(), modifier = Modifier.padding(top = 4.dp)) }

    if (picking) {
        PickerSheet(
            title = "Theme",
            options = options,
            selected = chosen,
            name = { it?.name ?: OwnTheme.SAME },
            detail = { detail(it) },
            leading = { ThemeSwatch(swatch(it)) },
            onDismiss = { onOpen(false) },
        ) { onChoose(it) }
    }
}

/** The choice of [FontRow] that is no font yet. */
private const val PICK = "pick"

/** The font's row of the Appearance card, for the look [context] has. [onUse] is told the kind chosen; [onPick] has another file picked. */
@Composable
fun FontRow(context: android.content.Context, note: String?, onPick: () -> Unit, onUse: (String) -> Unit) {
    val (kinds, kind) = remember(Fonts.version) { Fonts.kinds(context) to Fonts.kind(context) }
    var open by remember { mutableStateOf(false) }
    NavRow(title = Fonts.name(context, kind), subtitle = "Font", leading = {
        Box(
            Modifier.size(width = 46.dp, height = 38.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.Center,
        ) { Text("Aa", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary) }
    }) { open = true }
    note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    if (open) {
        PickerSheet(
            title = "Font",
            options = kinds + PICK,
            selected = kind,
            name = { if (it == PICK) "Custom font (Upload TTF or OTF)" else Fonts.name(context, it) },
            onDismiss = { open = false },
        ) {
            open = false
            if (it == PICK) onPick() else onUse(it)
        }
    }
}
