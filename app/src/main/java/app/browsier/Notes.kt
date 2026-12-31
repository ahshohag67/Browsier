package app.browsier

import android.app.AlertDialog
import android.text.InputType
import android.view.Gravity
import android.view.inputmethod.InputMethodManager
import android.widget.CheckBox
import android.widget.EditText
import org.json.JSONArray
import org.json.JSONObject

private const val MAX_NOTES = 200
private const val MAX_NOTE_CHARS = 4000

private data class Note(val text: String, val title: String, val url: String, val at: Long)

private fun loadNotes(store: Store): MutableList<Note> {
    val raw = store.string("notes", "[]")
    return runCatching {
        val array = JSONArray(raw)
        MutableList(array.length()) { i ->
            val item = array.getJSONObject(i)
            Note(item.optString("text"), item.optString("title"), item.optString("url"), item.optLong("at"))
        }
    }.getOrElse { mutableListOf() }
}

private fun saveNotes(store: Store, notes: List<Note>) {
    val array = JSONArray()
    notes.take(MAX_NOTES).forEach { note ->
        array.put(
            JSONObject()
                .put("text", note.text)
                .put("title", note.title)
                .put("url", note.url)
                .put("at", note.at)
        )
    }
    store.setString("notes", array.toString())
}

fun MainActivity.notesSheet() {
    showSheet("Quick notes") { box ->
        box.add(text("Notes stay in this entrance. Hold one to delete it.", 12f, color(R.color.mute)), margin = 4)
        box.add(button("New note") { noteEditor() }, margin = 4)
        val notes = loadNotes(store)
        if (notes.isEmpty()) box.add(text("No notes yet.", 13f, color(R.color.mute)), margin = 8)
        notes.forEachIndexed { index, note ->
            val label = if (note.url.isEmpty()) note.text else "${note.text}\n${note.title.ifEmpty { note.url }}"
            val view = button(label) {
                if (note.url.isNotEmpty()) {
                    hideSheet()
                    load(note.url)
                } else {
                    AlertDialog.Builder(this)
                        .setTitle("Note")
                        .setMessage(note.text)
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
            view.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            view.maxLines = 6
            view.ellipsize = android.text.TextUtils.TruncateAt.END
            view.setOnLongClickListener {
                AlertDialog.Builder(this)
                    .setMessage("Delete this note?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Delete") { _, _ ->
                        val list = loadNotes(store)
                        if (index in list.indices) list.removeAt(index)
                        saveNotes(store, list)
                        notesSheet()
                    }
                    .show()
                true
            }
            box.add(view, margin = 3)
        }
    }
}

private fun MainActivity.noteEditor() {
    val url = currentUrl()
    val hasPage = url.isNotEmpty()
    showSheet("New note") { box ->
        val field = EditText(this).apply {
            hint = "Write a note"
            setTextColor(color(R.color.ink))
            setHintTextColor(color(R.color.mute))
            textSize = 15f
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 5
            maxLines = 10
            background = rounded(color(R.color.surface), 16)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        box.add(field, margin = 4)
        val attach = if (hasPage) CheckBox(this).apply {
            text = "Attach this page: ${currentTitle().take(60)}"
            isChecked = true
            setTextColor(color(R.color.ink))
            textSize = 13f
        } else null
        if (attach != null) box.add(attach, margin = 4)
        box.add(button("Save note") {
            val text = field.text.toString().trim().take(MAX_NOTE_CHARS)
            if (text.isEmpty()) return@button toast("Write something first")
            val note = Note(
                text,
                if (attach?.isChecked == true) currentTitle() else "",
                if (attach?.isChecked == true) currentUrl() else "",
                System.currentTimeMillis()
            )
            val list = loadNotes(store).toMutableList()
            list.add(0, note)
            saveNotes(store, list)
            (getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(field.windowToken, 0)
            notesSheet()
        }, margin = 4)
        box.add(button("Cancel") { notesSheet() }, margin = 4)
        field.requestFocus()
        field.postDelayed({
            (getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(field, 0)
        }, 160)
    }
}
