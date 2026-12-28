package app.browsier

import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.widget.LinearLayout
import android.widget.Toast

data class Download(val id: Long, val name: String, val url: String, val status: Int, val done: Long, val total: Long)

/** Version 1 downloader, built on Android's own DownloadManager. */
class Downloads(private val context: Context, private val store: Store) {
    private val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    private var filter = 0

    fun start(url: String, userAgent: String?, disposition: String? = null, mime: String? = null) {
        if (!URLUtil.isNetworkUrl(url)) return toast("This kind of download is not supported yet")
        val name = URLUtil.guessFileName(url, disposition, mime)
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle(name)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        CookieManager.getInstance().getCookie(url)?.let { request.addRequestHeader("Cookie", it) }
        userAgent?.let { request.addRequestHeader("User-Agent", it) }
        // Public Downloads needs no permission from Android 10; older versions use the app's own folder.
        if (Build.VERSION.SDK_INT >= 29) request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
        else request.setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, name)
        runCatching {
            val id = manager.enqueue(request)
            store.save("downloads", store.links("downloads").apply { add(0, Link(id.toString(), url)) })
            toast("Downloading $name")
        }.onFailure { toast("Could not start the download") }
    }

    private fun all(): List<Download> {
        val ids = store.links("downloads").mapNotNull { it.title.toLongOrNull() }
        if (ids.isEmpty()) return emptyList()
        val result = mutableListOf<Download>()
        manager.query(DownloadManager.Query().setFilterById(*ids.toLongArray()))?.use { c ->
            fun long(column: String) = c.getLong(c.getColumnIndexOrThrow(column))
            fun string(column: String) = c.getString(c.getColumnIndexOrThrow(column)) ?: ""
            while (c.moveToNext()) {
                result += Download(
                    long(DownloadManager.COLUMN_ID),
                    string(DownloadManager.COLUMN_TITLE),
                    string(DownloadManager.COLUMN_URI),
                    long(DownloadManager.COLUMN_STATUS).toInt(),
                    long(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR),
                    long(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                )
            }
        }
        return result.sortedByDescending { it.id }
    }

    private fun group(d: Download) = when (d.status) {
        DownloadManager.STATUS_SUCCESSFUL -> 1
        DownloadManager.STATUS_FAILED -> 2
        else -> 0
    }

    fun render(box: LinearLayout, redraw: () -> Unit) {
        val items = all()
        val names = listOf("Downloading", "Finished", "Failed")
        val tabs = context.row()
        names.forEachIndexed { i, name ->
            val on = i == filter
            val label = "${items.count { group(it) == i }}\n$name"
            val tab = context.button(
                label,
                context.color(if (on) R.color.brand else R.color.page),
                context.color(if (on) R.color.page else R.color.ink)
            ) { filter = i; redraw() }
            tabs.add(tab, 0, -2, 1f, 3)
        }
        box.add(tabs)
        val shown = items.filter { group(it) == filter }
        if (shown.isEmpty()) box.add(context.text("Nothing here.", 13f, context.color(R.color.mute)), margin = 12)
        shown.forEach { d ->
            val card = context.column()
            card.background = context.rounded(context.color(R.color.page), 16)
            card.setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(6))
            card.add(context.text(d.name, 14f, bold = true))
            val percent = if (d.total > 0) "${d.done * 100 / d.total}% · " else ""
            card.add(context.text("$percent${mb(d.done)}", 12f, context.color(R.color.mute)))
            val actions = context.row()
            when (group(d)) {
                1 -> actions.add(context.button("Open") { open(d.id) }, 0, -2, 1f)
                2 -> actions.add(context.button("Retry") { remove(d.id); start(d.url, null); redraw() }, 0, -2, 1f)
            }
            actions.add(context.button(if (group(d) == 0) "Cancel" else "Delete") { remove(d.id); redraw() }, 0, -2, 1f)
            card.add(actions)
            box.add(card, margin = 3)
        }
    }

    private fun mb(bytes: Long) = String.format("%.1f MB", bytes / 1048576.0)

    private fun open(id: Long) {
        val uri = manager.getUriForDownloadedFile(id) ?: return toast("File not found")
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, manager.getMimeTypeForDownloadedFile(id))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            toast("No app can open this file")
        }
    }

    /** Cancels a running download, or deletes a finished file. */
    private fun remove(id: Long) {
        manager.remove(id)
        store.save("downloads", store.links("downloads").filter { it.title != id.toString() })
    }

    private fun toast(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}
