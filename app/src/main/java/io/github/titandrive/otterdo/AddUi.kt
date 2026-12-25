package io.github.titandrive.otterdo

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

/** Where quick add and Blather put a task that names no project: the Inbox, a project, wherever the last one went or, for Blather, where the projects' notes say. */
object AddTo {
    const val INBOX = ""
    const val LAST = "last"
    /** Blather alone: by the projects' notes, and the Inbox when none fits. */
    const val SMART = "smart"

    /** The project [setting] means, null for the Inbox; [last] is where the last task went. A project that is gone is the Inbox. */
    fun project(setting: String, last: String, projects: Set<String>): String? = (if (setting == LAST) last else setting).takeIf { it in projects }
}

/** The Quick add card: the location a new task starts with, and the order projects are listed in. */
@Composable
fun AddCard(setting: String, projects: List<Named>, order: ProjectOrder, onOrder: (ProjectOrder) -> Unit, onChoose: (String) -> Unit) {
    SectionCard("Quick add", R.drawable.ic_plus) {
        LocationRow(setting, projects, smart = false, onChoose = onChoose)
        ProjectOrderRow(order, onOrder)
    }
}

/** The default location, with a sheet to choose another; [projects] are the ones to choose from, in order, and [smart] offers [AddTo.SMART] too. */
@Composable
fun LocationRow(setting: String, projects: List<Named>, smart: Boolean, enabled: Boolean = true, onChoose: (String) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    val byId = projects.associateBy { it.id }
    val chosen = setting.takeIf { it == AddTo.LAST || (smart && it == AddTo.SMART) || it in byId } ?: AddTo.INBOX
    fun name(id: String) = when (id) {
        AddTo.SMART -> "Smart selection"
        AddTo.LAST -> "Last used"
        AddTo.INBOX -> "Inbox"
        else -> byId[id]?.name.orEmpty()
    }
    val picture: @Composable (String) -> Unit = { id ->
        val (icon, tint) = when (id) {
            AddTo.SMART -> R.drawable.ic_blather to R.color.mauve
            AddTo.LAST -> R.drawable.ic_clock to R.color.subtext1
            AddTo.INBOX -> R.drawable.ic_inbox to R.color.mauve
            else -> R.drawable.ic_hash to Palette.nearest(byId[id]?.color)
        }
        Icon(painterResource(icon), null, tint = colorResource(tint), modifier = Modifier.size(22.dp))
    }
    NavRow(title = name(chosen), subtitle = "Default location", leading = { picture(chosen) }, enabled = enabled) { picking = true }
    if (picking) {
        PickerSheet(
            title = "Default location",
            options = listOfNotNull(AddTo.SMART.takeIf { smart }, AddTo.LAST, AddTo.INBOX) + projects.map { it.id },
            selected = chosen,
            name = { name(it) },
            detail = {
                when (it) {
                    AddTo.SMART -> "Picked by each project\u2019s note in OpenTodo, or the Inbox if none fits"
                    AddTo.LAST -> "Where the last task you added went"
                    else -> null
                }
            },
            leading = picture,
            onDismiss = { picking = false },
        ) {
            picking = false
            onChoose(it)
        }
    }
}
