package app.browsier

import android.app.AlertDialog
import android.app.role.RoleManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.widget.LinearLayout
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Settings, add-ons, offline library and data clearing. */

val SEARCH_ENGINES = linkedMapOf(
    "DuckDuckGo" to "https://duckduckgo.com/?q=",
    "Google" to "https://www.google.com/search?q=",
    "Bing" to "https://www.bing.com/search?q=",
    "Brave" to "https://search.brave.com/search?q=",
    "Startpage" to "https://www.startpage.com/do/search?q="
)

private val LANGUAGES = linkedMapOf(
    "" to "Phone language", "ar" to "Arabic", "bn" to "Bengali", "de" to "German", "en" to "English",
    "es" to "Spanish", "fr" to "French", "hi" to "Hindi", "id" to "Indonesian", "it" to "Italian",
    "ja" to "Japanese", "ko" to "Korean", "pt" to "Portuguese", "ru" to "Russian", "tr" to "Turkish",
    "ur" to "Urdu", "vi" to "Vietnamese", "zh-CN" to "Chinese"
)

private fun MainActivity.entry(box: LinearLayout, title: String, detail: String, onClick: () -> Unit) {
    val view = button(if (detail.isEmpty()) title else "$title\n$detail", onClick = onClick)
    view.gravity = Gravity.START or Gravity.CENTER_VERTICAL
    box.add(view, margin = 3)
}

private fun MainActivity.switch(box: LinearLayout, title: String, detail: String, on: Boolean, change: (Boolean) -> Unit) {
    val line = row()
    line.setPadding(dp(14), dp(10), dp(12), dp(10))
    line.minimumHeight = dp(56)
    val words = column()
    words.add(text(title, 14f, bold = true))
    if (detail.isNotEmpty()) words.add(text(detail, 12f, color(R.color.mute)))
    line.add(words, 0, -2, 1f)
    val toggle = Toggle(this, on, flipped == title)
    if (flipped == title) flipped = ""
    line.add(toggle, dp(46), dp(28))
    tappable(line, color(R.color.surface), 16) { flipped = title; change(!on) }
    line.contentDescription = "$title, ${if (on) "on" else "off"}"
    box.add(line, margin = 3)
}

private fun MainActivity.pick(title: String, names: List<String>, current: Int, chosen: (Int) -> Unit) {
    AlertDialog.Builder(this)
        .setTitle(title)
        .setSingleChoiceItems(names.toTypedArray(), current) { dialog, which -> dialog.dismiss(); chosen(which) }
        .show()
}

fun MainActivity.settingsSheet() {
    showSheet("Settings") { box ->
        fun redraw() { applySettings(); settingsSheet() }
        fun flag(group: LinearLayout, title: String, detail: String, key: String, fallback: Boolean) =
            switch(group, title, detail, store.flag(key, fallback)) { store.setFlag(key, it); redraw() }
        fun category(title: String): LinearLayout {
            val group = card(title)
            box.add(group, margin = 3)
            return group
        }

        val browsing = category("Browsing")
        val search = store.string("search", "DuckDuckGo")
        entry(browsing, "Search engine", search) {
            val names = SEARCH_ENGINES.keys.toList()
            pick("Search engine", names, names.indexOf(search)) { store.setString("search", names[it]); redraw() }
        }
        flag(browsing, "Keep tabs", "Reopen your tabs next time", "restore", true)
        switch(browsing, "Desktop site by default", "Open new tabs in desktop layout", store.flag("desktop_default", false)) {
            store.setFlag("desktop_default", it)
            applyDesktopDefault()
            redraw()
        }
        switch(browsing, "Load images", "Show pictures on web pages", store.flag("images", true)) {
            store.setFlag("images", it)
            redraw()
            reloadPages()
        }
        flag(browsing, "Autoplay", "Let media play without a tap", "autoplay", false)
        flag(browsing, "Block pop-ups", "Block windows that try to open without a tap", "popups", true)
        val appLinks = store.string("app_links", "ask")
        entry(browsing, "Open-app links", if (appLinks == "never") "Never" else "Ask") {
            val options = listOf("ask", "never")
            pick("Open-app links", listOf("Ask", "Never"), options.indexOf(appLinks)) {
                store.setString("app_links", options[it]); redraw()
            }
        }
        flag(browsing, "JavaScript", "Turning it off breaks many sites", "js", true)
        val language = store.string("language", "")
        entry(browsing, "Translate to", LANGUAGES[language] ?: language) {
            val codes = LANGUAGES.keys.toList()
            pick("Translate to", LANGUAGES.values.toList(), codes.indexOf(language)) { store.setString("language", codes[it]); redraw() }
        }

        val appearance = category("Appearance")
        val theme = AppTheme.current(this)
        entry(appearance, "Theme", AppTheme.label(theme)) {
            val modes = AppTheme.modes
            pick("Theme", modes.map { AppTheme.label(it) }, modes.indexOf(theme)) {
                meter.setString("theme", modes[it])
                recreateWithTabs()
            }
        }
        val zoom = store.number("zoom", 100)
        entry(appearance, "Text size", "$zoom%") {
            val sizes = listOf(80, 90, 100, 115, 130, 150, 175)
            pick("Text size", sizes.map { "$it%" }, sizes.indexOf(zoom)) { store.setNumber("zoom", sizes[it]); redraw() }
        }

        val privacy = category("Privacy and security")
        flag(privacy, "HTTPS only", "Always use the encrypted version of a site", "https", false)
        flag(privacy, "Block third-party cookies", "Stops most cross-site tracking", "block3p", true)
        if (!currentEntrance().temporary) {
            switch(privacy, "Clear data on exit", "Close tabs and erase history, cookies and cache when you leave", store.flag("clear_exit", false)) {
                store.setFlag("clear_exit", it); redraw()
            }
        }
        entry(privacy, "Clear browsing data", "History, cookies, cache and more") { clearData() }
        entry(privacy, "Site permissions", "Camera, microphone, location") { permissionSheet() }
        entry(privacy, "Passwords and autofill", "Browsier uses your phone's password manager") {
            expectingExternal = true
            runCatching {
                startActivity(Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE, Uri.parse("package:$packageName")))
            }.onFailure { expectingExternal = false; toast("Open your phone settings and search for Autofill") }
        }

        val downloadsGroup = category("Downloads")
        switch(downloadsGroup, "Wi-Fi only", "Pause downloads on mobile data", downloads.wifiOnly) { downloads.wifiOnly = it; redraw() }
        val limits = listOf(0L, 102_400L, 512_000L, 1_048_576L, 5_242_880L)
        val limitNames = listOf("No limit", "100 KB/s", "500 KB/s", "1 MB/s", "5 MB/s")
        entry(downloadsGroup, "Speed limit", limitNames.getOrElse(limits.indexOf(downloads.speedLimit)) { "Custom" }) {
            pick("Speed limit", limitNames, limits.indexOf(downloads.speedLimit)) { downloads.speedLimit = limits[it]; redraw() }
        }
        entry(downloadsGroup, "Connections per file", "${downloads.parts}") {
            val counts = listOf(1, 2, 4, 6, 8)
            pick("Connections per file", counts.map { "$it" }, counts.indexOf(downloads.parts)) { downloads.parts = counts[it]; redraw() }
        }

        val general = category("General")
        entry(general, "Default browser", "Open links from other apps in Browsier") { makeDefault() }
        entry(general, "About", "Version ${packageManager.getPackageInfo(packageName, 0).versionName}") {
            AlertDialog.Builder(this)
                .setTitle("Browsier")
                .setMessage("Free and open-source.\ngithub.com/ahshohag67/Browsier\n\nTranslation opens the page through Google Translate.")
                .setPositiveButton("OK", null)
                .show()
        }
    }
}

private fun MainActivity.makeDefault() {
    expectingExternal = true
    runCatching {
        if (Build.VERSION.SDK_INT >= 29) {
            val roles = getSystemService(RoleManager::class.java)
            if (roles.isRoleHeld(RoleManager.ROLE_BROWSER)) {
                expectingExternal = false
                toast("Browsier is already your default browser")
            } else startActivityForResult(roles.createRequestRoleIntent(RoleManager.ROLE_BROWSER), 92)
        } else {
            startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
        }
    }.onFailure { expectingExternal = false; toast("Choose Browsier in your phone's default apps settings") }
}

fun MainActivity.permissionSheet() {
    showSheet("Site permissions") { box ->
        val keys = store.permissionKeys()
        if (keys.isEmpty()) box.add(text("No site has asked yet.", 13f, color(R.color.mute)), margin = 8)
        else box.add(text("Tap one to forget it.", 12f, color(R.color.mute)), margin = 4)
        keys.forEach { key ->
            val (_, origin, kind) = key.split("|")
            val answer = if (store.permissionValue(key)) "Allowed" else "Blocked"
            entry(box, origin, "$kind · $answer") { store.forgetPermission(key); permissionSheet() }
        }
    }
}

private fun MainActivity.clearData() {
    val names = arrayOf("History", "Cookies and site data (signs you out)", "Cached files", "Download list (files stay)", "Site permissions")
    val chosen = booleanArrayOf(true, false, true, false, false)
    AlertDialog.Builder(this)
        .setTitle("Clear browsing data")
        .setMultiChoiceItems(names, chosen) { _, which, on -> chosen[which] = on }
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Clear") { _, _ ->
            if (chosen[0]) store.save("history", emptyList())
            if (chosen[1]) {
                cookies().removeAllCookies(null)
                cookies().flush()
                webStorage().deleteAllData()
            }
            if (chosen[2]) clearCache()
            if (chosen[3]) downloads.clearList()
            if (chosen[4]) store.permissionKeys().forEach { store.forgetPermission(it) }
            toast("Cleared")
        }
        .show()
}

fun MainActivity.addOnSheet() {
    if (isPrivate) return toast("Change add-ons from a normal window")
    showSheet("Add-ons") { box ->
        fun addOn(title: String, detail: String, key: String, fallback: Boolean) =
            switch(box, title, detail, store.flag(key, fallback)) { store.setFlag(key, it); addOnSheet() }

        switch(box, "Ad blocker", "${String.format(Locale.US, "%,d", adBlocker.ruleCount())} blocked addresses loaded", adBlocker.enabled) {
            adBlocker.enabled = it
            addOnSheet()
        }
        if (adBlocker.enabled) {
            val updated = meter.long("adblock_updated")
            val last = if (updated == 0L) "Never updated. Downloads several MB." else "Updated ${DateFormat.getDateInstance().format(Date(updated))}"
            entry(box, "Update filter lists now", last) { updateAdBlocker(true) }
            entry(box, "Filter lists", "Choose which open lists to use") { filterLists() }
        }
        addOn("Reject cookie banners", "Presses only reject or necessary-only buttons", "cookies", false)
        addOn("Reader mode", "Clean reading view, in the menu", "reader", true)
        addOn("Web highlighter", "Mark text on a page, in the menu", "highlighter", false)
        addOn("Dark pages", "Darken a light page, in the menu", "dark", false)
    }
}

private fun MainActivity.filterLists() {
    val lists = adBlocker.availableLists()
    val chosen = BooleanArray(lists.size) { adBlocker.isListEnabled(lists[it].id) }
    AlertDialog.Builder(this)
        .setTitle("Filter lists")
        .setMultiChoiceItems(lists.map { "${it.name}\n${it.licence}" }.toTypedArray(), chosen) { _, which, on -> chosen[which] = on }
        .setNegativeButton("Cancel", null)
        .setPositiveButton("Save") { _, _ ->
            lists.forEachIndexed { i, list -> adBlocker.setListEnabled(list.id, chosen[i]) }
            toast("Saved. Update the lists to download new ones.")
        }
        .show()
}

fun MainActivity.libraryDir() = entrances.libraryDir(currentEntrance())

/** Keeps a copy of the current page that opens without internet. */
fun MainActivity.saveOffline() {
    if (isPrivate) return toast("Pages can't be saved from a private window")
    val web = currentWeb()
    val url = currentUrl()
    if (web == null || !url.startsWith("http")) return toast("Open a web page first")
    val title = currentTitle()
    val file = File(libraryDir(), "${System.currentTimeMillis()}.mht")
    web.saveWebArchive(file.absolutePath, false) { saved ->
        if (saved == null) toast("Could not save this page")
        else {
            store.save("library", store.links("library").apply { add(0, Link(title, Uri.fromFile(file).toString())) })
            toast("Saved to your library")
        }
    }
}

fun MainActivity.librarySheet() {
    showSheet("Offline library") { box ->
        val pages = store.links("library")
        val bytes = libraryDir().listFiles()?.sumOf { it.length() } ?: 0L
        box.add(text("${pages.size} ${if (pages.size == 1) "page" else "pages"} · ${String.format(Locale.US, "%.1f MB", bytes / 1048576.0)}. Hold a page to delete it.", 12f, color(R.color.mute)), margin = 4)
        if (pages.isEmpty()) box.add(text("Use \"Save page\" in the menu to keep a page here.", 13f, color(R.color.mute)), margin = 8)
        pages.forEach { page ->
            val view = button(page.title) { hideSheet(); load(page.url) }
            view.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            view.maxLines = 2
            view.setOnLongClickListener {
                AlertDialog.Builder(this)
                    .setMessage("Delete the saved copy of ${page.title}?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Delete") { _, _ ->
                        Uri.parse(page.url).path?.let { File(it).delete() }
                        store.save("library", store.links("library").filter { it.url != page.url })
                        librarySheet()
                    }
                    .show()
                true
            }
            box.add(view, margin = 3)
        }
    }
}
