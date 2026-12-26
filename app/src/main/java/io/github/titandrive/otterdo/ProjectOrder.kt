package io.github.titandrive.otterdo

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/** The order projects are listed in, wherever one is picked. */
enum class ProjectOrder(val title: String, val detail: String) {
    ALPHA("Alphabetical", "A to Z"),
    SERVER("Match OpenTodo", "The order of your sidebar in OpenTodo"),
    RECENT("Recently used", "The last one you added a task to comes first");

    /**
     * [projects] in this order; [here] is when each was last used on this phone, unix ms, which the
     * server may not know yet. Those never used come last, by name.
     */
    fun sort(projects: Collection<Named>, here: Map<String, Long> = emptyMap()): List<Named> {
        val byName = projects.sortedWith(compareBy({ it.name.lowercase() }, { it.id }))
        return when (this) {
            ALPHA -> byName
            RECENT -> byName.sortedByDescending { maxOf(it.used, here[it.id] ?: 0) }
            SERVER -> tree(projects)
        }
    }

    /** As OpenTodo's sidebar has them (web/src/lib/tree.ts): by position, then id, each followed by those under it; one whose parent is not among them stands at the top. */
    private fun tree(projects: Collection<Named>): List<Named> {
        val ids = projects.mapTo(HashSet()) { it.id }
        val under = projects.sortedWith(compareBy({ it.position }, { it.id })).groupBy { p -> p.parent?.takeIf { it in ids && it != p.id } }
        val out = LinkedHashSet<Named>()
        fun add(p: Named) {
            if (out.add(p)) under[p.id]?.forEach(::add)
        }
        under[null]?.forEach(::add)
        // Two that are each under the other hang from nothing: still listed.
        projects.sortedWith(compareBy({ it.position }, { it.id })).forEach(::add)
        return out.toList()
    }

    companion object {
        fun of(name: String?): ProjectOrder = entries.firstOrNull { it.name == name } ?: ALPHA

        /** [projects] in the order chosen in Settings. */
        fun sorted(context: Context, projects: Collection<Named>): List<Named> = Prefs(context).let { it.projectOrder.sort(projects, it.projectsUsed) }
    }
}

/** The setting: which order, with a sheet to choose another. */
@Composable
fun ProjectOrderRow(order: ProjectOrder, onChoose: (ProjectOrder) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    NavRow(title = order.title, subtitle = "Project order") { picking = true }
    if (picking) {
        PickerSheet(title = "Project order", options = ProjectOrder.entries.toList(), selected = order, name = { it.title }, detail = { it.detail }, onDismiss = { picking = false }) {
            picking = false
            onChoose(it)
        }
    }
}
