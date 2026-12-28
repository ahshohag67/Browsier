package app.browsier

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Link(val title: String, val url: String)

/** Small on-device lists: shortcuts, bookmarks, history, open tabs, download ids. */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("browsier", Context.MODE_PRIVATE)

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
        prefs.edit().putString(key, array.toString()).apply()
    }

    fun addHistory(link: Link) {
        val list = links("history")
        if (list.firstOrNull()?.url == link.url) list.removeAt(0)
        list.add(0, link)
        save("history", list.take(500))
    }

    /** Which action a customizable button runs. */
    fun button(key: String, fallback: String) = prefs.getString("button_$key", null) ?: fallback
    fun setButton(key: String, id: String) = prefs.edit().putString("button_$key", id).apply()

    /** Data used on one day; only the current day is kept. */
    fun dataFor(day: String) = if (prefs.getString("data_day", null) == day) prefs.getLong("data_bytes", 0L) else 0L
    fun setData(day: String, bytes: Long) = prefs.edit().putString("data_day", day).putLong("data_bytes", bytes).apply()

    var currentTab: Int
        get() = prefs.getInt("tab", 0)
        set(value) = prefs.edit().putInt("tab", value).apply()
}
