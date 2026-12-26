package io.github.titandrive.otterdo

import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt

private val HIGH = 52.dp

/**
 * The buttons of a reminder's notification: a tap shows or hides one, its grip drags it to another
 * place, as Edit buttons in the task pane does. [onChange] gets the order and the ones shown; nulls put
 * back what the app came with.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotifButtonsSheet(order: List<String>, shown: Set<String>, onDismiss: () -> Unit, onChange: (List<String>?, Set<String>?) -> Unit) {
    val context = LocalContext.current
    val tick = rememberHaptic()
    val high = with(LocalDensity.current) { HIGH.toPx() }
    var dragged by remember { mutableStateOf<String?>(null) }
    var moved by remember { mutableFloatStateOf(0f) }
    val names by rememberUpdatedState(order)
    val on by rememberUpdatedState(shown)
    val change by rememberUpdatedState(onChange)
    // The rows keep their places until the finger lifts and only make room, so the one held is never taken from under it.
    fun target(): Int = names.indexOf(dragged).let { if (it < 0) -1 else (it + (moved / high).roundToInt()).coerceIn(0, names.lastIndex) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
            Text("Notification buttons", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp))
            Text("Choose up to three", style = MaterialTheme.typography.bodySmall, color = noteColor(), modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
            val from = order.indexOf(dragged)
            val to = target()
            order.forEachIndexed { i, name ->
                key(name) {
                    val held = name == dragged
                    val room = if (from < 0 || held) 0f else if (i in (from + 1)..to) -high else if (i in to until from) high else 0f
                    val slid by animateFloatAsState(room, label = "room")
                    val shows = name in shown
                    val tint = if (shows) MaterialTheme.colorScheme.primary else noteColor()
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(HIGH)
                            .zIndex(if (held) 1f else 0f)
                            // Once let go the order itself has changed, so nothing slides back.
                            .graphicsLayer { translationY = if (held) moved.coerceIn(-from * high, (order.lastIndex - from) * high) else if (from < 0) 0f else slid }
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (held) MaterialTheme.colorScheme.background else Color.Transparent)
                            .clickable(onClickLabel = if (shows) "Hide" else "Show") {
                                tick()
                                if (shows) change(names, on - name)
                                else if (on.size >= NotifButtons.MOST) Toast.makeText(context, "Three at most. Hide one first.", Toast.LENGTH_SHORT).show()
                                else change(names, on + name)
                            }
                            .padding(start = 8.dp),
                    ) {
                        Icon(painterResource(if (shows) R.drawable.ic_eye else R.drawable.ic_eye_off), if (shows) "Shown" else "Hidden", tint = tint, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(16.dp))
                        Text(NotifButtons.ALL.getValue(name), style = MaterialTheme.typography.bodyLarge, color = if (shows) MaterialTheme.colorScheme.onSurface else noteColor(), modifier = Modifier.weight(1f))
                        Box(
                            Modifier
                                .size(48.dp)
                                .pointerInput(name) {
                                    fun drop() {
                                        val at = names.indexOf(name)
                                        val place = target()
                                        dragged = null
                                        moved = 0f
                                        if (at >= 0 && place >= 0 && place != at) change(names.toMutableList().apply { add(place, removeAt(at)) }, on)
                                    }
                                    detectVerticalDragGestures(
                                        onDragStart = {
                                            tick()
                                            moved = 0f
                                            dragged = name
                                        },
                                        onDragEnd = { drop() },
                                        onDragCancel = { drop() },
                                    ) { e, dy ->
                                        e.consume()
                                        val was = target()
                                        moved += dy
                                        if (target() != was) tick()
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(painterResource(R.drawable.ic_grip), "Drag to move", tint = noteColor(), modifier = Modifier.size(22.dp))
                        }
                    }
                }
            }
            QuietButton("Reset") { onChange(null, null) }
        }
    }
}
