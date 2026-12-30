package app.browsier

import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.net.Uri
import java.security.MessageDigest
import java.util.Locale

private fun shortcutId(url: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
    return "browsier-" + digest.take(12).joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xff) }
}

private fun MainActivity.shortcutIcon(letter: Char): Bitmap {
    val size = dp(108)
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val background = Paint(Paint.ANTI_ALIAS_FLAG)
    background.color = color(R.color.brand)
    canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), background)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.color = color(R.color.on_brand)
    paint.typeface = Typeface.DEFAULT_BOLD
    paint.textAlign = Paint.Align.CENTER
    paint.textSize = size * 0.52f
    val metrics = paint.fontMetrics
    val baseline = size / 2f - (metrics.ascent + metrics.descent) / 2f
    canvas.drawText(letter.toString(), size / 2f, baseline, paint)
    return bitmap
}

fun MainActivity.addToHome() {
    if (isPrivate) return toast("Add to Home isn't available in a private window")
    if (currentEntrance().temporary) return toast("Add to Home isn't available in a private entrance")
    if (currentEntrance().locked) return toast("Add to Home isn't available for a PIN-locked entrance")
    val url = currentUrl()
    val web = currentWeb()
    if (web == null || !(url.startsWith("http://") || url.startsWith("https://"))) {
        return toast("Open a web page first")
    }
    val manager = getSystemService(ShortcutManager::class.java)
    if (!manager.isRequestPinShortcutSupported) return toast("This phone's launcher doesn't support pinned shortcuts")
    val host = Uri.parse(url).host?.removePrefix("www.").orEmpty()
    val title = currentTitle().trim().ifEmpty { host.ifEmpty { url } }
    val letter = Character.toUpperCase(title.firstOrNull() ?: host.firstOrNull() ?: '?')
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).setClass(this, MainActivity::class.java)
    val info = ShortcutInfo.Builder(this, shortcutId(url))
        .setShortLabel(title.take(40))
        .setLongLabel(title.take(80))
        .setIcon(Icon.createWithBitmap(shortcutIcon(letter)))
        .setIntent(intent)
        .build()
    val asked = runCatching { manager.requestPinShortcut(info, null) }.getOrDefault(false)
    if (asked) toast("Follow the prompt to add it to your Home screen") else toast("Could not add shortcut")
}
