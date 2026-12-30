package app.browsier

import android.content.Context

/** App-wide appearance choice. Kept beside the data meter, not inside an entrance. */
object AppTheme {
    const val SYSTEM = "system"
    const val LIGHT = "light"
    const val DARK = "dark"
    val modes = listOf(LIGHT, DARK, SYSTEM)

    fun current(context: Context): String {
        val saved = context.getSharedPreferences("browsier", Context.MODE_PRIVATE)
            .getString("string_theme", null) ?: SYSTEM
        return if (saved in modes) saved else SYSTEM
    }

    fun label(mode: String): String = when (mode) {
        LIGHT -> "Light"
        DARK -> "Dark"
        else -> "System"
    }
}
