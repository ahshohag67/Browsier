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

    var currentTab: Int
        get() = prefs.getInt("tab", 0)
        set(value) = prefs.edit().putInt("tab", value).apply()
}
