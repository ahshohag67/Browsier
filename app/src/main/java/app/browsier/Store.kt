package app.browsier

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

data class Link(val title: String, val url: String)

/** Small on-device lists and settings. A private window reads them but never writes. */
class Store(context: Context, private val readOnly: Boolean = false, name: String = "browsier") {
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    private fun edit(change: SharedPreferences.Editor.() -> Unit) {
        if (!readOnly) prefs.edit().apply(change).apply()
    }

    fun links(key: String, fallback: List<Link> = emptyList()): MutableList<Link> {
        val raw = prefs.getString(key, null) ?: return fallback.toMutableList()
        return runCatching {
            val array = JSONArray(raw)
            MutableList(array.length()) {
                val item = array.getJSONObject(it)
                Link(item.optString("t"), item.optString("u"))
            }
        }.getOrElse { fallback.toMutableList() }
    }

    fun save(key: String, links: List<Link>) {
        val array = JSONArray()
        links.forEach { array.put(JSONObject().put("t", it.title).put("u", it.url)) }
        edit { putString(key, array.toString()) }
    }

    fun addHistory(link: Link) {
        val list = links("history")
        if (list.firstOrNull()?.url == link.url) list.removeAt(0)
        list.add(0, link)
        save("history", list.take(500))
    }

    fun flag(key: String, fallback: Boolean) = prefs.getBoolean("flag_$key", fallback)
    fun setFlag(key: String, value: Boolean) = edit { putBoolean("flag_$key", value) }
    fun number(key: String, fallback: Int) = prefs.getInt("number_$key", fallback)
    fun setNumber(key: String, value: Int) = edit { putInt("number_$key", value) }
    fun string(key: String, fallback: String) = prefs.getString("string_$key", null) ?: fallback
    fun setString(key: String, value: String) = edit { putString("string_$key", value) }
    fun long(key: String) = prefs.getLong("long_$key", 0L)
    fun setLong(key: String, value: Long) = edit { putLong("long_$key", value) }

    /** A remembered answer for one site and one permission, or null if never asked. */
    fun permission(origin: String, kind: String): Boolean? {
        val key = "perm|$origin|$kind"
        return if (prefs.contains(key)) prefs.getBoolean(key, false) else null
    }

    fun setPermission(origin: String, kind: String, allow: Boolean) = edit { putBoolean("perm|$origin|$kind", allow) }

    fun permissionKeys() = prefs.all.keys.filter { it.startsWith("perm|") }.sorted()
    fun permissionValue(key: String) = prefs.getBoolean(key, false)
    fun forgetPermission(key: String) = edit { remove(key) }

    /** Which action a customizable button runs. */
    fun button(key: String, fallback: String) = prefs.getString("button_$key", null) ?: fallback
    fun setButton(key: String, id: String) = edit { putString("button_$key", id) }

    /** Data used on one day; only the current day is kept. */
    fun dataFor(day: String) = if (prefs.getString("data_day", null) == day) prefs.getLong("data_bytes", 0L) else 0L
    fun setData(day: String, bytes: Long) = edit { putString("data_day", day).putLong("data_bytes", bytes) }

    var currentTab: Int
        get() = prefs.getInt("tab", 0)
        set(value) = edit { putInt("tab", value) }

    /** Everything worth keeping in a backup for this entrance. */
    fun backup(): Map<String, Any> {
        val out = linkedMapOf<String, Any>()
        prefs.all.forEach { (key, value) -> if (isBackupKey(key) && value != null) out[key] = value }
        return out
    }

    /** Replaces backup-able values, leaving tabs, library, data meter and app-wide values alone. */
    fun restoreBackup(entries: Map<String, Any>) {
        if (readOnly) return
        val editor = prefs.edit()
        prefs.all.keys.filter { isBackupKey(it) }.forEach { editor.remove(it) }
        entries.forEach { (key, value) ->
            if (!isBackupKey(key)) return@forEach
            when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is String -> editor.putString(key, value)
            }
        }
        editor.apply()
    }

    companion object {
        private val BACKUP_LINKS = setOf("history", "bookmarks", "shortcuts", "closed_tabs")

        /** Site permissions, open tabs, library files, data meter and app-wide values are not backed up. */
        fun isBackupKey(key: String): Boolean {
            if (key == "string_theme" || key == "string_focus_sites") return false
            if (key in BACKUP_LINKS) return true
            if (key.startsWith("flag_") || key.startsWith("number_") || key.startsWith("string_") || key.startsWith("button_")) return true
            if (key.startsWith("long_")) return key != "long_focus_until" && key != "long_adblock_updated"
            return false
        }

        fun backupType(key: String): String? = when {
            key in BACKUP_LINKS -> "string"
            key.startsWith("flag_") -> "boolean"
            key.startsWith("number_") -> "int"
            key.startsWith("long_") -> "long"
            key.startsWith("string_") || key.startsWith("button_") -> "string"
            else -> null
        }

        fun isLinkBackupKey(key: String) = key in BACKUP_LINKS

        fun validLinkJson(raw: String): Boolean = runCatching {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                if (item.opt("t") !is String || item.opt("u") !is String) return@runCatching false
            }
            true
        }.getOrDefault(false)
    }
}
