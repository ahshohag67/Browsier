package app.browsier

import android.app.AlertDialog
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import org.json.JSONArray
import java.util.Locale

private const val FOCUS_MINUTES = 25
private val focusHandler = Handler(Looper.getMainLooper())

internal fun stopFocusTicker() = focusHandler.removeCallbacksAndMessages(null)

private fun normalizeFocusSite(input: String): String? {
    var value = input.trim().lowercase(Locale.US)
    if (value.isEmpty() || value.contains(" ")) return null
    if (!value.contains("://")) value = "https://$value"
    val uri = runCatching { Uri.parse(value) }.getOrNull() ?: return null
    val host = uri.host?.lowercase(Locale.US)?.trimEnd('.') ?: return null
    if (host.isEmpty()) return null
    return host.removePrefix("www.").ifEmpty { null }
}

private fun loadFocusSites(store: Store): MutableList<String> {
    val raw = store.string("focus_sites", "[]")
    val out = linkedSetOf<String>()
    runCatching {
        val array = JSONArray(raw)
        for (i in 0 until array.length()) {
            normalizeFocusSite(array.optString(i))?.let { out += it }
        }
    }
    return out.toMutableList()
}

private fun saveFocusSites(store: Store, sites: List<String>) {
    val array = JSONArray()
    sites.forEach { array.put(it) }
    store.setString("focus_sites", array.toString())
}

internal fun MainActivity.focusActive(): Boolean = meter.long("focus_until") > System.currentTimeMillis()

internal fun MainActivity.focusBlockedUrl(url: String): Boolean {
    if (!focusActive()) return false
    val host = runCatching { Uri.parse(url).host }.getOrNull()?.lowercase(Locale.US)?.trimEnd('.') ?: return false
    if (host.isEmpty()) return false
    return loadFocusSites(meter).any { host == it || host.endsWith(".$it") }
}

fun MainActivity.focusSheet() {
    focusHandler.removeCallbacksAndMessages(null)
    val active = focusActive()
    val sites = loadFocusSites(meter)
    var countdown: TextView? = null
    showSheet("Focus mode") { box ->
        box.add(text("Focus mode blocks the sites you choose for $FOCUS_MINUTES minutes. It applies to every entrance.", 12f, color(R.color.mute)), margin = 4)
        if (active) {
            val label = text("", 28f, bold = true)
            countdown = label
            box.add(label, margin = 4)
            box.add(text("Blocked sites", 13f, color(R.color.mute), true), margin = 6)
            sites.forEach { site ->
                val line = text(site, 14f)
                line.setPadding(dp(14), dp(10), dp(14), dp(10))
                box.add(line, margin = 3)
            }
            box.add(button("End focus mode early") {
                AlertDialog.Builder(this)
                    .setTitle("End focus mode early?")
                    .setMessage("The sites on your list will open again before the $FOCUS_MINUTES minutes are over.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("End") { _, _ ->
                        meter.setLong("focus_until", 0L)
                        focusWasActive = false
                        toast("Focus mode ended")
                        focusSheet()
                    }
                    .show()
            }, margin = 6)
        } else {
            box.add(text("Sites to block", 13f, color(R.color.mute), true), margin = 6)
            if (sites.isEmpty()) {
                box.add(text("No sites yet. Add a site or paste a full web address.", 13f, color(R.color.mute)), margin = 4)
            }
            sites.forEach { site ->
                val line = row()
                line.setPadding(dp(14), dp(8), dp(12), dp(8))
                line.minimumHeight = dp(48)
                line.add(text(site, 14f), 0, -2, 1f)
                line.add(button("Remove", color(R.color.page)) {
                    saveFocusSites(meter, loadFocusSites(meter).filter { it != site })
                    focusSheet()
                }, -2, -2, 0f, 3)
                box.add(line, margin = 3)
            }
            val field = input("Add a site or web address")
            box.add(field, margin = 4)
            box.add(button("Add site") {
                val site = normalizeFocusSite(field.text.toString())
                if (site == null) return@button toast("Enter a web address or domain")
                val list = loadFocusSites(meter)
                if (site !in list) {
                    list.add(site)
                    saveFocusSites(meter, list)
                }
                (getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(field.windowToken, 0)
                focusSheet()
            }, margin = 4)
            box.add(button("Start $FOCUS_MINUTES minutes", color(R.color.brand), color(R.color.on_brand)) {
                val typed = field.text.toString().trim()
                if (typed.isNotEmpty()) {
                    val site = normalizeFocusSite(typed)
                    if (site == null) return@button toast("Enter a web address or domain")
                    val list = loadFocusSites(meter)
                    if (site !in list) {
                        list.add(site)
                        saveFocusSites(meter, list)
                    }
                }
                if (loadFocusSites(meter).isEmpty()) return@button toast("Add a site first")
                (getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(field.windowToken, 0)
                meter.setLong("focus_until", System.currentTimeMillis() + FOCUS_MINUTES * 60 * 1000L)
                focusWasActive = true
                dropBlockedTabs()
                show()
                toast("Focus mode on for $FOCUS_MINUTES minutes")
                focusSheet()
            }, margin = 4)
        }
    }
    if (active) {
        val update = object : Runnable {
            override fun run() {
                if (!isSheetShowing("Focus mode")) return
                if (!focusActive()) {
                    focusSheet()
                    return
                }
                val left = (meter.long("focus_until") - System.currentTimeMillis()).coerceAtLeast(0L)
                val minutes = left / 60000
                val seconds = (left / 1000) % 60
                countdown?.text = String.format(Locale.US, "%d:%02d left", minutes, seconds)
                focusHandler.postDelayed(this, 500)
            }
        }
        focusHandler.post(update)
    }
}
