package app.browsier

import android.app.AlertDialog
import android.text.TextUtils
import android.view.Gravity
import android.view.inputmethod.InputMethodManager
import org.json.JSONArray
import org.json.JSONObject

private const val MAX_CLOSED = 20
private const val MAX_TAB_SETS = 50

private data class TabSet(val name: String, val tabs: List<Link>)

private fun loadTabSets(store: Store): MutableList<TabSet> = runCatching {
    val array = JSONArray(store.string("tab_sets", "[]"))
    MutableList(array.length()) { i ->
        val item = array.getJSONObject(i)
        val list = item.optJSONArray("tabs") ?: JSONArray()
        val links = (0 until list.length()).mapNotNull { j ->
            val tab = list.optJSONObject(j) ?: return@mapNotNull null
            val url = tab.optString("u")
            if (url.isEmpty()) null else Link(tab.optString("t"), url)
        }
        TabSet(item.optString("name"), links)
    }
}.getOrElse { mutableListOf() }

private fun saveTabSets(store: Store, sets: List<TabSet>) {
    val array = JSONArray()
    sets.take(MAX_TAB_SETS).forEach { tabSet ->
        val tabs = JSONArray()
        tabSet.tabs.forEach { tabs.put(JSONObject().put("t", it.title).put("u", it.url)) }
        array.put(JSONObject().put("name", tabSet.name).put("tabs", tabs))
    }
    store.setString("tab_sets", array.toString())
}

/** Remembers a closed tab with a real page, newest first and without duplicates. */
internal fun MainActivity.rememberClosed(title: String, url: String) {
    if (url.isEmpty() || isPrivate || currentEntrance().temporary) return
    val list = store.links("closed_tabs").filter { it.url != url }.toMutableList()
    list.add(0, Link(title.ifEmpty { url }, url))
    store.save("closed_tabs", list.take(MAX_CLOSED))
}

fun MainActivity.timeMachineSheet() {
    showSheet("Tab Time Machine") { box ->
        val closed = store.links("closed_tabs")
        val sets = loadTabSets(store)

        box.add(text("Recently closed", 13f, color(R.color.mute), true), margin = 6)
        if (closed.isEmpty()) {
            box.add(text("No recently closed tabs.", 13f, color(R.color.mute)), margin = 4)
        } else {
            box.add(text("Tap one to reopen it in a new tab.", 12f, color(R.color.mute)), margin = 4)
        }
        closed.forEach { link ->
            val view = button("${link.title}\n${link.url}") { reopenClosedTab(link) }
            view.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            view.maxLines = 2
            view.ellipsize = TextUtils.TruncateAt.END
            box.add(view, margin = 3)
        }

        box.add(text("Tab sets", 13f, color(R.color.mute), true), margin = 6)
        box.add(button("Save current tabs") { saveTabSetSheet() }, margin = 3)
        if (sets.isEmpty()) {
            box.add(text("No tab sets yet.", 13f, color(R.color.mute)), margin = 4)
        } else {
            box.add(text("Tap a set to open it. Hold one to delete it.", 12f, color(R.color.mute)), margin = 4)
        }
        sets.forEachIndexed { index, tabSet ->
            val count = "${tabSet.tabs.size} ${if (tabSet.tabs.size == 1) "tab" else "tabs"}"
            val view = button("${tabSet.name}\n$count") {
                AlertDialog.Builder(this)
                    .setTitle("Open \"${tabSet.name}\"?")
                    .setMessage("This replaces all open tabs.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Open") { _, _ -> restoreTabSet(tabSet.tabs) }
                    .show()
            }
            view.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            view.setOnLongClickListener {
                AlertDialog.Builder(this)
                    .setMessage("Delete \"${tabSet.name}\"?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Delete") { _, _ ->
                        val fresh = loadTabSets(store)
                        if (index in fresh.indices) fresh.removeAt(index)
                        saveTabSets(store, fresh)
                        timeMachineSheet()
                    }
                    .show()
                true
            }
            box.add(view, margin = 3)
        }
    }
}

private fun MainActivity.saveTabSetSheet() {
    val current = tabsToSave()
    showSheet("Save tab set") { box ->
        if (current.isEmpty()) {
            box.add(text("Open at least one page before saving a tab set.", 13f, color(R.color.mute)), margin = 6)
            box.add(button("Back") { timeMachineSheet() }, margin = 3)
            return@showSheet
        }
        box.add(text("${current.size} ${if (current.size == 1) "tab" else "tabs"} will be saved in this entrance.", 12f, color(R.color.mute)), margin = 4)
        val field = input("Name")
        box.add(field, margin = 4)
        box.add(button("Save") {
            val name = field.text.toString().trim().take(40)
            if (name.isEmpty()) return@button toast("Enter a name")
            val sets = loadTabSets(store).filter { it.name != name }.toMutableList()
            sets.add(0, TabSet(name, current))
            saveTabSets(store, sets)
            (getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(field.windowToken, 0)
            timeMachineSheet()
        }, margin = 4)
        box.add(button("Cancel") { timeMachineSheet() }, margin = 4)
        field.requestFocus()
        field.postDelayed({
            (getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(field, 0)
        }, 150)
    }
}
