package io.github.titandrive.otterdo

import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/*
 * The parts the settings screen is built from, the same ones as the Obsidian widget's: a plain page
 * header, a card per topic with an icon tile, sliding pill pickers and a stepped slider. Colours are
 * the widget's own (Catppuccin Latte or Macchiato, with the system), the font the one chosen ([Fonts]).
 */

/** The app's theme: the page on base, cards on mantle, mauve as the accent. */
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val bg = colorResource(R.color.base)
    val card = colorResource(R.color.mantle)
    val accent = colorResource(R.color.accent_fill)
    val onAccent = colorResource(R.color.on_accent)
    val text = colorResource(R.color.text)
    val muted = colorResource(R.color.subtext0)
    val faint = colorResource(R.color.overlay0)
    val container = lerp(card, accent, 0.2f)
    val scheme = (if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()).copy(
        primary = accent, onPrimary = onAccent,
        primaryContainer = container, onPrimaryContainer = text,
        secondary = accent, onSecondary = onAccent,
        secondaryContainer = container, onSecondaryContainer = text,
        tertiary = colorResource(R.color.blue), onTertiary = onAccent,
        error = colorResource(R.color.red), onError = onAccent,
        background = bg, onBackground = text,
        surface = bg, onSurface = text,
        surfaceVariant = card, onSurfaceVariant = muted,
        surfaceContainerLowest = bg, surfaceContainerLow = card, surfaceContainer = card,
        surfaceContainerHigh = card, surfaceContainerHighest = card,
        outline = faint, outlineVariant = faint.copy(alpha = 0.5f),
    )
    val context = LocalContext.current
    val font = remember(Fonts.version) {
        when (Fonts.kind(context)) {
            Fonts.SYSTEM -> FontFamily.SansSerif
            Fonts.FILE -> FontFamily(Font(Fonts.file(context)!!))
            else -> FontFamily(listOf(400, 500, 600, 700).map { Font(R.font.inter_variable, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it))) })
        }
    }
    val size = remember(Fonts.version) { Prefs(context).fontSize / 100f }
    fun sized(s: TextStyle) = s.copy(fontFamily = font, fontSize = s.fontSize * size, lineHeight = s.lineHeight * size)
    val base = Typography()
    val type = Typography(
        displayLarge = sized(base.displayLarge), displayMedium = sized(base.displayMedium),
        displaySmall = sized(base.displaySmall), headlineLarge = sized(base.headlineLarge),
        headlineMedium = sized(base.headlineMedium), headlineSmall = sized(base.headlineSmall),
        titleLarge = sized(base.titleLarge), titleMedium = sized(base.titleMedium),
        titleSmall = sized(base.titleSmall), bodyLarge = sized(base.bodyLarge),
        bodyMedium = sized(base.bodyMedium), bodySmall = sized(base.bodySmall),
        labelLarge = sized(base.labelLarge), labelMedium = sized(base.labelMedium),
        labelSmall = sized(base.labelSmall),
    )
    MaterialTheme(colorScheme = scheme, typography = type, content = content)
}

/** A light tick on taps and slider steps, when touch feedback is on in the system. */
@Composable
fun rememberHaptic(): () -> Unit {
    val view = LocalView.current
    return { if (Prefs(view.context).haptics) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
}

/** Description text under a setting: softer than its label, so it never reads as a heading. */
@Composable
fun noteColor() = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)

/** The page's header: the title on the page's own background, with a back arrow before it, and with [onSettings] a cog at its end that opens the app's settings. */
@Composable
fun PageHeader(title: String, onSettings: (() -> Unit)? = null, onBack: () -> Unit) {
    val tick = rememberHaptic()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .heightIn(min = 56.dp)
            .padding(start = 4.dp, end = if (onSettings == null) 12.dp else 4.dp, top = 4.dp),
    ) {
        // Colours set outright: on a see-through page, the inherited text colour is black.
        IconButton(onClick = { tick(); onBack() }) {
            Icon(painterResource(R.drawable.ic_back), "Back", Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onBackground)
        }
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (onSettings != null) IconButton(onClick = { tick(); onSettings() }) {
            Icon(painterResource(R.drawable.ic_settings), "App settings", Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onBackground)
        }
    }
}

/** A settings card: an icon in a small tile and a title, then its settings. */
@Composable
fun SectionCard(title: String, icon: Int, action: (@Composable () -> Unit)? = null, content: @Composable () -> Unit) {
    PlainCard {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 4.dp)) {
            IconTile(icon)
            Spacer(Modifier.width(12.dp))
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            action?.invoke()
        }
        content()
    }
}

/** A card without a title, on a page that is about it alone. */
@Composable
fun PlainCard(content: @Composable () -> Unit) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        elevation = CardDefaults.cardElevation(0.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

/** A card of rows that open pages, under a heading. */
@Composable
fun RowsCard(title: String, content: @Composable () -> Unit) {
    Column {
        Text(title, style = MaterialTheme.typography.labelLarge, color = noteColor(), modifier = Modifier.padding(start = 16.dp, bottom = 8.dp))
        PlainCard(content)
    }
}

/** An icon on a small rounded tile of the page colour. */
@Composable
fun IconTile(icon: Int, size: Dp = 32.dp, tint: Color = MaterialTheme.colorScheme.primary) {
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = tint, modifier = Modifier.size(size * 0.56f))
    }
}

/** A setting's label and description, above its control, with its current [value] at the right. */
@Composable
fun SettingLabel(title: String, description: String? = null, value: String? = null) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            description?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = noteColor()) }
        }
        value?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold) }
    }
}

/** A slider that snaps to every [step] in [range], with tick marks and a light tick on each step. [onDone] runs once the finger is off it. */
@Composable
fun StepSlider(value: Int, range: IntRange, step: Int, onDone: (() -> Unit)? = null, onChange: (Int) -> Unit) {
    val tick = rememberHaptic()
    Slider(
        value = value.toFloat(),
        onValueChange = { v ->
            val snapped = ((v / step).roundToInt() * step).coerceIn(range.first, range.last)
            if (snapped != value) {
                tick()
                onChange(snapped)
            }
        },
        onValueChangeFinished = onDone,
        valueRange = range.first.toFloat()..range.last.toFloat(),
        steps = (range.last - range.first) / step - 1,
        colors = SliderDefaults.colors(
            inactiveTrackColor = MaterialTheme.colorScheme.background,
            activeTickColor = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.5f),
            inactiveTickColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
        ),
    )
}

/** A row of options on a rounded track, the picked one on a sliding accent pill. For a few short choices. */
@Composable
fun <T> PillSegmented(options: List<T>, selected: T, name: (T) -> String, onSelect: (T) -> Unit) {
    val tick = rememberHaptic()
    val index = options.indexOf(selected).coerceAtLeast(0)
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.background)
            .padding(4.dp),
    ) {
        val segment = maxWidth / options.size
        val offset by animateDpAsState(segment * index, label = "pill")
        Box(
            Modifier
                .offset(x = offset)
                .width(segment)
                .fillMaxHeight()
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary),
        )
        Row(Modifier.fillMaxSize()) {
            options.forEach { option ->
                val on = option == selected
                val color by animateColorAsState(
                    if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    label = "pillText",
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .selectable(selected = on, role = Role.RadioButton) {
                            if (!on) tick()
                            onSelect(option)
                        },
                ) {
                    Text(
                        name(option),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                        color = color,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 2.dp),
                    )
                }
            }
        }
    }
}

/** The main button of a card or page: a full-width pill, with a spinner while [busy]. */
@Composable
fun PrimaryButton(label: String, enabled: Boolean = true, busy: Boolean = false, onClick: () -> Unit) {
    val tick = rememberHaptic()
    Button(
        onClick = { tick(); onClick() },
        enabled = enabled && !busy,
        shape = CircleShape,
        modifier = Modifier.fillMaxWidth().height(52.dp),
    ) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
            Spacer(Modifier.width(12.dp))
        }
        Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
    }
}

/** A lesser action under the main one. */
@Composable
fun QuietButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val tick = rememberHaptic()
    TextButton(onClick = { tick(); onClick() }, enabled = enabled, modifier = Modifier.fillMaxWidth()) { Text(label) }
}

/** The same at the end of a line, as wide as its words. */
@Composable
fun CompactButton(label: String, onClick: () -> Unit) {
    val tick = rememberHaptic()
    TextButton(onClick = { tick(); onClick() }, contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.height(32.dp)) { Text(label) }
}

/** The foot of the home page: which version this is, and the way to its page on GitHub. */
@Composable
fun VersionFoot(version: String, onOpen: () -> Unit) {
    val tick = rememberHaptic()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        TextButton(onClick = { tick(); onOpen() }) {
            Icon(painterResource(R.drawable.ic_github), "GitHub", Modifier.size(18.dp), tint = noteColor())
            Spacer(Modifier.width(8.dp))
            Text("Version $version", style = MaterialTheme.typography.bodySmall, color = noteColor())
        }
    }
}

/** A one-line text field; a [secret] one shows dots. */
@Composable
fun Field(value: String, onChange: (String) -> Unit, label: String, type: KeyboardType, secret: Boolean = false, onDone: (() -> Unit)? = null) {
    OutlinedTextField(
        value, onChange,
        label = { Text(label) },
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = type, imeAction = ImeAction.Done, autoCorrectEnabled = false),
        keyboardActions = if (onDone == null) KeyboardActions() else KeyboardActions(onDone = { defaultKeyboardAction(ImeAction.Done); onDone() }),
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Fields with their button below them: while one is typed in, the whole of it is kept in view above the keyboard. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Form(content: @Composable ColumnScope.() -> Unit) {
    val view = remember { BringIntoViewRequester() }
    var typing by remember { mutableStateOf(false) }
    val keyboard = WindowInsets.ime.getBottom(LocalDensity.current)
    LaunchedEffect(typing, keyboard) { if (typing && keyboard > 0) view.bringIntoView() }
    Column(
        Modifier.bringIntoViewRequester(view).onFocusChanged { typing = it.hasFocus },
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}
