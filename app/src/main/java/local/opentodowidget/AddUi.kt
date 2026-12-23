package local.opentodowidget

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

/** Where quick add puts a task whose line names no project: the Inbox, a project, or wherever the last one went. */
object AddTo {
    const val INBOX = ""
    const val LAST = "last"

    /** The project [setting] means, null for the Inbox; [last] is where the last task went. A project that is gone is the Inbox. */
    fun project(setting: String, last: String, projects: Set<String>): String? = (if (setting == LAST) last else setting).takeIf { it in projects }
}

/** The Quick add card: the location a new task starts with. [projects] are the ones to choose from, in order. */
@Composable
fun AddCard(setting: String, projects: List<Named>, onChoose: (String) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    val byId = projects.associateBy { it.id }
    val chosen = setting.takeIf { it == AddTo.LAST || it in byId } ?: AddTo.INBOX
    fun name(id: String) = when (id) {
        AddTo.LAST -> "Last used"
        AddTo.INBOX -> "Inbox"
        else -> byId[id]?.name.orEmpty()
    }
    val picture: @Composable (String) -> Unit = { id ->
        val (icon, tint) = when (id) {
            AddTo.LAST -> R.drawable.ic_clock to R.color.subtext1
            AddTo.INBOX -> R.drawable.ic_inbox to R.color.mauve
            else -> R.drawable.ic_hash to Palette.nearest(byId[id]?.color)
        }
        Icon(painterResource(icon), null, tint = colorResource(tint), modifier = Modifier.size(22.dp))
    }
    SectionCard("Quick add", R.drawable.ic_plus) {
        NavRow(title = name(chosen), subtitle = "Default location", leading = { picture(chosen) }) { picking = true }
        if (picking) {
            PickerSheet(
                title = "Default location",
                options = listOf(AddTo.LAST, AddTo.INBOX) + projects.map { it.id },
                selected = chosen,
                name = { name(it) },
                detail = { if (it == AddTo.LAST) "Where the last task you added went" else null },
                leading = picture,
                onDismiss = { picking = false },
            ) {
                picking = false
                onChoose(it)
            }
        }
    }
}
