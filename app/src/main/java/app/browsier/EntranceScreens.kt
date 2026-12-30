package app.browsier

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout

private fun MainActivity.dot(color: Int, ring: Boolean = false) = GradientDrawable().apply {
    shape = GradientDrawable.OVAL
    setColor(color)
    if (ring) setStroke(dp(3), color(R.color.ink))
}

private fun typeName(e: Entrance) = when {
    e.main -> "Your everyday browser"
    e.temporary -> "Temporary"
    e.kind == Entrance.IDENTITY -> "New identity"
    else -> "Normal"
}

/** Explains why entrances can't open here and offers the update. */
fun MainActivity.needNewerWebView() {
    AlertDialog.Builder(this)
        .setTitle("Update Android System WebView")
        .setMessage("Entrances keep their data apart using a newer Android System WebView than this phone has.")
        .setNegativeButton("Not now", null)
        .setPositiveButton("Update") { _, _ ->
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.webview")))
            } catch (e: ActivityNotFoundException) {
                toast("Open your app store and update Android System WebView")
            }
        }
        .show()
}

fun MainActivity.entranceSheet() {
    if (!Entrances.supported()) return needNewerWebView()
    showSheet("Entrances") { box ->
        box.add(text("Each one is like a fresh install.", 12f, color(R.color.mute)), margin = 4)
        entrances.list.forEach { e ->
            val line = row()
            line.background = rounded(color(R.color.surface), 16)
            line.setPadding(dp(14), dp(8), dp(8), dp(8))
            val mark = View(this)
            mark.background = dot(Entrance.COLORS[e.color])
            line.add(mark, dp(14), dp(14))
            val words = column()
            words.setPadding(dp(12), 0, 0, 0)
            val name = text(e.name, 14f, bold = true)
            name.maxLines = 1
            words.add(name)
            words.add(text(typeName(e) + if (e.locked) " · locked" else "", 12f, color(R.color.mute)))
            line.add(words, 0, -2, 1f)
            val here = e.id == entrances.currentId
            line.add(button(if (here) "Now" else "Open", color(R.color.page)) { openEntrance(e) }, -2, -2, 0f, 3)
            line.add(button("Edit", color(R.color.page)) { unlocked(e) { editEntrance(e, false) } }, -2, -2, 0f, 3)
            box.add(line, margin = 3)
        }
        box.add(button("New entrance", color(R.color.brand), color(R.color.on_brand)) { newEntrance() }, margin = 3)
    }
}

fun MainActivity.editEntrance(e: Entrance, isNew: Boolean) {
    showSheet(if (isNew) "Your new entrance" else "Edit entrance") { box ->
        fun again() = editEntrance(e, isNew)

        val name = input("Name")
        name.setText(e.name)
        name.filters = arrayOf(android.text.InputFilter.LengthFilter(24))
        name.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable) {
                e.name = s.toString().trim().ifEmpty { "Entrance" }
                if (e.main) e.name = s.toString().trim().ifEmpty { "Main" }
                entrances.save()
                entranceChanged(e, false)
            }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        })
        box.add(name, margin = 3)

        val colors = row()
        colors.gravity = Gravity.CENTER
        Entrance.COLORS.forEachIndexed { i, value ->
            val mark = View(this)
            mark.background = dot(value, e.color == i)
            mark.contentDescription = "Colour ${i + 1}"
            mark.setOnClickListener {
                e.color = i
                entrances.save()
                entranceChanged(e, false)
                again()
            }
            colors.add(mark, dp(40), dp(40), 0f, 6)
        }
        box.add(colors, margin = 3)

        if (!e.main) {
            val types = card("Type")
            fun type(kind: String, icon: Int, title: String, detail: String) {
                val line = line(icon, title, detail) {
                    if (e.kind == kind) return@line
                    fun apply() {
                        e.kind = kind
                        if (e.temporary) e.lockWith("")
                        entrances.save()
                        entranceChanged(e, true)
                        again()
                    }
                    if (kind == Entrance.TEMPORARY && !isNew) {
                        confirm("Make it temporary?", "Everything in \"${e.name}\" will be erased when you leave it.", "Make temporary") { apply() }
                    } else apply()
                }
                if (e.kind == kind) line.add(text("✓", 16f, color(R.color.tint), true), -2, -2)
                line.contentDescription = if (e.kind == kind) "$title, selected" else title
                types.add(line)
            }
            type(Entrance.NORMAL, R.drawable.ic_win, "Normal", "Keeps its logins and history")
            type(Entrance.TEMPORARY, R.drawable.ic_clock, "Temporary", "Private. Erased when you leave it")
            type(Entrance.IDENTITY, R.drawable.ic_mask, "New identity", "Separate data and a generic phone identity. Your IP address stays the same")
            box.add(types, margin = 3)
        }

        if (!e.temporary) {
            val lock = line(R.drawable.ic_lock, "Lock with PIN", if (e.locked) "Asked every time you open it" else "Anyone can open it") {
                flipped = "lock"
                if (e.locked) askPin(e) { e.lockWith(""); entrances.save(); entranceChanged(e, false); again() }
                else choosePin { pin -> e.lockWith(pin); entrances.save(); entranceChanged(e, false); toast("Lock is on"); again() }
            }
            lock.background = rounded(color(R.color.surface), 16)
            val toggle = Toggle(this, e.locked, flipped == "lock")
            if (flipped == "lock") flipped = ""
            lock.add(toggle, dp(46), dp(28))
            box.add(lock, margin = 3)
        }

        if (!isNew) {
            box.add(button("Clear all data") {
                confirm("Clear all data?", "Logins, history, cookies, bookmarks and settings in \"${e.name}\" will be erased. This cannot be undone.", "Erase data") {
                    eraseEntrance(e)
                    again()
                }
            }, margin = 3)
            if (!e.main) box.add(button("Delete entrance") {
                confirm("Delete \"${e.name}\"?", "Its tabs, logins, history and settings are gone for good.", "Delete") { deleteEntrance(e) }
            }, margin = 3)
        }
        box.add(button("Done", color(R.color.brand), color(R.color.on_brand)) {
            if (isNew) hideSheet() else entranceSheet()
        }, margin = 3)
    }
}

private fun MainActivity.confirm(title: String, message: String, yes: String, action: () -> Unit) {
    AlertDialog.Builder(this)
        .setTitle(title)
        .setMessage(message)
        .setNegativeButton("Cancel", null)
        .setPositiveButton(yes) { _, _ -> action() }
        .show()
}

/** Full-screen keypad. It covers the whole app, so nothing behind it can be seen or touched. */
@SuppressLint("ViewConstructor")
class PinPad(
    private val host: MainActivity,
    title: String,
    cancelLabel: String,
    private val onCancel: () -> Unit,
    private val onEntry: (String) -> Boolean
) : LinearLayout(host) {
    private var typed = ""
    private val heading = host.text(title, 17f, bold = true)
    private val dots = host.row()

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        isClickable = true
        elevation = host.dp(20).toFloat()
        setBackgroundColor(host.color(R.color.page))
        heading.gravity = Gravity.CENTER
        add(heading, -2, -2, 0f, 12)
        dots.gravity = Gravity.CENTER
        add(dots, -2, host.dp(24), 0f, 8)
        listOf("123", "456", "789", " 0⌫").forEach { keys ->
            val line = host.row()
            keys.forEach { key ->
                if (key == ' ') line.add(View(host), host.dp(72), host.dp(56), 0f, 5)
                else {
                    val view = host.button(key.toString()) { press(key) }
                    view.textSize = 20f
                    view.contentDescription = if (key == '⌫') "Erase digit" else "Digit $key"
                    line.add(view, host.dp(72), host.dp(56), 0f, 5)
                }
            }
            add(line, -2, -2)
        }
        add(host.button(cancelLabel, host.color(R.color.page), host.color(R.color.mute)) { onCancel() }, -2, -2, 0f, 12)
        paint()
    }

    private fun paint() {
        dots.removeAllViews()
        repeat(4) { i ->
            val view = View(host)
            view.background = host.rounded(host.color(if (i < typed.length) R.color.brand else R.color.line), 8)
            dots.add(view, host.dp(14), host.dp(14), 0f, 6)
        }
    }

    private fun press(key: Char) {
        if (key == '⌫') typed = typed.dropLast(1)
        else if (typed.length < 4) typed += key
        paint()
        if (typed.length < 4) return
        val entry = typed
        postDelayed({
            if (!onEntry(entry)) {
                typed = ""
                paint()
                animate().translationX(host.dp(14).toFloat()).setDuration(60)
                    .withEndAction { animate().translationX(0f).setDuration(120).start() }.start()
            }
        }, 120)
    }
}
