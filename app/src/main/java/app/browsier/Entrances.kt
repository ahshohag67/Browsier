package app.browsier

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * An entrance is a browser of its own inside the app: its own cookies, site data, tabs,
 * history, bookmarks and settings. The Main entrance is the one the app always had.
 */
data class Entrance(
    val id: String,
    var name: String,
    var color: Int = 0,
    var kind: String = NORMAL,
    var pin: String = ""
) {
    val main get() = id == MAIN
    val temporary get() = kind == TEMPORARY
    val locked get() = pin.isNotEmpty()

    /** Where this entrance keeps its lists and settings. */
    val prefsName get() = if (main) "browsier" else "entrance_$id"

    /** The WebView profile holding its cookies and site data. Main uses the default one. */
    val profile: String? get() = if (main) null else "entrance_$id"

    fun lockWith(value: String) {
        pin = if (value.isEmpty()) "" else "$id:${hash(value)}"
    }

    fun opens(value: String) = pin == "$id:${hash(value)}"

    private fun hash(value: String) = MessageDigest.getInstance("SHA-256")
        .digest("$id|$value".toByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        const val MAIN = "main"
        const val NORMAL = "normal"
        const val TEMPORARY = "temporary"
        const val IDENTITY = "identity"
        val COLORS = intArrayOf(0xFFC88D55.toInt(), 0xFF5C9A8B.toInt(), 0xFF6F86C6.toInt(), 0xFFB9707A.toInt(), 0xFF8C7BB5.toInt())
    }
}

class Entrances(private val context: Context) {
    private val prefs = context.getSharedPreferences("entrances", Context.MODE_PRIVATE)
    val list = mutableListOf<Entrance>()

    var currentId: String
        get() = prefs.getString("current", null) ?: Entrance.MAIN
        set(value) = prefs.edit().putString("current", value).apply()

    val current get() = list.firstOrNull { it.id == currentId } ?: list.first()

    init {
        runCatching {
            val array = JSONArray(prefs.getString("list", "[]"))
            for (i in 0 until array.length()) {
                val o = array.getJSONObject(i)
                list += Entrance(o.getString("id"), o.optString("name"), o.optInt("color"), o.optString("kind", Entrance.NORMAL), o.optString("pin"))
            }
        }
        if (list.none { it.main }) list.add(0, Entrance(Entrance.MAIN, "Main"))
    }

    fun save() {
        val array = JSONArray()
        list.forEach {
            array.put(JSONObject().put("id", it.id).put("name", it.name).put("color", it.color).put("kind", it.kind).put("pin", it.pin))
        }
        prefs.edit().putString("list", array.toString()).apply()
    }

    fun add(name: String, kind: String = Entrance.NORMAL): Entrance {
        // Never reused, so a new entrance can't meet an old one's data.
        val entrance = Entrance(System.currentTimeMillis().toString(36), name, list.size % Entrance.COLORS.size, kind)
        list += entrance
        save()
        return entrance
    }

    fun nextName(): String {
        val number = prefs.getInt("made", 1) + 1
        prefs.edit().putInt("made", number).apply()
        return "Entrance $number"
    }

    fun libraryDir(entrance: Entrance) =
        File(context.filesDir, if (entrance.main) "library" else "library_${entrance.id}").apply { mkdirs() }

    /** Erases the cookies, site data, cache, lists and saved pages of an entrance. */
    fun erase(entrance: Entrance) {
        val profile = entrance.profile
        if (profile == null) {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            WebStorage.getInstance().deleteAllData()
            WebView(context).apply { clearCache(true); destroy() }
        } else if (supported()) {
            val data = ProfileStore.getInstance().getOrCreateProfile(profile)
            data.cookieManager.removeAllCookies(null)
            data.cookieManager.flush()
            data.webStorage.deleteAllData()
            data.geolocationPermissions.clearAll()
            WebView(context).apply { WebViewCompat.setProfile(this, profile); clearCache(true); destroy() }
        }
        context.getSharedPreferences(entrance.prefsName, Context.MODE_PRIVATE).edit().clear().apply()
        libraryDir(entrance).deleteRecursively()
    }

    fun remove(entrance: Entrance) {
        if (entrance.main) return
        erase(entrance)
        list.removeAll { it.id == entrance.id }
        if (currentId == entrance.id) currentId = Entrance.MAIN
        save()
        entrance.profile?.let { prefs.edit().putStringSet("doomed", doomed() + it).apply() }
    }

    private fun doomed() = prefs.getStringSet("doomed", emptySet()).orEmpty()

    /**
     * Run once when the app starts. Temporary entrances end with the app, and WebView can only
     * delete a profile folder before it has been opened.
     */
    fun startUp() {
        list.filter { it.temporary }.forEach { remove(it) }
        if (!supported()) {
            currentId = Entrance.MAIN
            return
        }
        val left = doomed().filter { name -> runCatching { ProfileStore.getInstance().deleteProfile(name) }.isFailure }
        prefs.edit().putStringSet("doomed", left.toSet()).apply()
    }

    companion object {
        /** Needs a recent Android System WebView. */
        fun supported() = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
    }
}
