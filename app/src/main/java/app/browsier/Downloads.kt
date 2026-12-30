package app.browsier

import android.Manifest
import android.app.Activity
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import app.browsier.features.DownloadEngine
import app.browsier.features.DownloadEngine.State
import java.io.File
import java.util.Locale

/** Download screen and actions on top of [DownloadEngine]. Private windows use Android's downloader. */
class Downloads(private val activity: Activity, private val isPrivate: Boolean) {
    // The private window runs in its own process and must not touch the engine's saved list.
    private val engine: DownloadEngine? = if (isPrivate) null else shared
        ?: DownloadEngine(activity.applicationContext).also { shared = it }
    private var filter = 0
    private var shape = ""
    private val lines = HashMap<Long, TextView>()

    var listener: (() -> Unit)?
        get() = engine?.listener
        set(value) { engine?.listener = value }

    var wifiOnly: Boolean
        get() = engine?.wifiOnly == true
        set(value) { engine?.wifiOnly = value }
    var speedLimit: Long
        get() = engine?.maxSpeedBytesPerSec ?: 0L
        set(value) { engine?.maxSpeedBytesPerSec = value }
    var parts: Int
        get() = engine?.partCount ?: 1
        set(value) { engine?.partCount = value }

    fun start(url: String, userAgent: String?, cookie: String?, disposition: String? = null, mime: String? = null) {
        if (!URLUtil.isNetworkUrl(url)) return toast("This kind of download is not supported yet")
        askPermissions()
        val name = URLUtil.guessFileName(url, disposition, mime)
        val engine = engine ?: return systemDownload(url, userAgent, cookie, name)
        engine.add(url, userAgent, cookie, name)
        val waiting = engine.items().firstOrNull()?.state == State.PAUSED
        toast(if (waiting) "Waiting for Wi-Fi: $name" else "Downloading $name")
    }

    private fun systemDownload(url: String, userAgent: String?, cookie: String?, name: String) {
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle(name)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        cookie?.let { request.addRequestHeader("Cookie", it) }
        userAgent?.let { request.addRequestHeader("User-Agent", it) }
        request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
        runCatching {
            (activity.getSystemService(Activity.DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
            toast("Downloading $name")
        }.onFailure { toast("Could not start the download") }
    }

    private fun askPermissions() {
        val wanted = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT < 29) wanted += Manifest.permission.WRITE_EXTERNAL_STORAGE
        val missing = wanted.filter { activity.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) activity.requestPermissions(missing.toTypedArray(), 90)
    }

    fun clearList() {
        val engine = engine ?: return
        engine.items().filter { it.state != State.RUNNING }.forEach { engine.remove(it.id) }
    }

    private fun group(state: State) = when (state) {
        State.FINISHED -> 1
        State.FAILED -> 2
        else -> 0
    }

    private fun shapeOf(items: List<DownloadEngine.DownloadItem>) = items.joinToString { "${it.id}${it.state}" }

    /** Updates the numbers in place. Returns false when the list itself changed. */
    fun refresh(): Boolean {
        val items = engine?.items() ?: return true
        if (shapeOf(items) != shape) return false
        items.forEach { lines[it.id]?.text = describe(it) }
        return true
    }

    private fun describe(d: DownloadEngine.DownloadItem): String {
        val text = StringBuilder()
        if (d.totalBytes > 0 && d.state != State.FINISHED) text.append("${d.doneBytes * 100 / d.totalBytes}% · ")
        text.append(mb(d.doneBytes))
        if (d.totalBytes > 0 && d.state != State.FINISHED) text.append(" of ${mb(d.totalBytes)}")
        if (d.state == State.RUNNING && d.bytesPerSecond > 0) text.append(" · ${mb(d.bytesPerSecond)}/s")
        if (d.state == State.PAUSED) text.append(" · Paused")
        return text.toString()
    }

    fun render(box: LinearLayout, redraw: () -> Unit) {
        val context = activity
        lines.clear()
        val engine = engine ?: run {
            box.add(context.text("Files downloaded in a private window are saved to your Downloads folder and are not listed here.", 13f, context.color(R.color.mute)), margin = 8)
            return
        }
        val items = engine.items()
        shape = shapeOf(items)
        val tabs = context.row()
        listOf("Downloading", "Finished", "Failed").forEachIndexed { i, name ->
            val on = i == filter
            val tab = context.button(
                "${items.count { group(it.state) == i }}\n$name",
                context.color(if (on) R.color.brand else R.color.surface),
                context.color(if (on) R.color.on_brand else R.color.ink)
            ) { filter = i; redraw() }
            tabs.add(tab, 0, -2, 1f, 3)
        }
        box.add(tabs)
        val shown = items.filter { group(it.state) == filter }
        if (shown.isEmpty()) box.add(context.text("Nothing here.", 13f, context.color(R.color.mute)), margin = 12)
        shown.forEach { d ->
            val card = context.column()
            card.background = context.rounded(context.color(R.color.surface), 16)
            card.setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(6))
            card.add(context.text(d.name, 14f, bold = true))
            val line = context.text(describe(d), 12f, context.color(R.color.mute))
            lines[d.id] = line
            card.add(line)
            val actions = context.row()
            fun action(label: String, run: () -> Unit) {
                actions.add(context.button(label) { run(); redraw() }, 0, -2, 1f)
            }
            when (d.state) {
                State.RUNNING -> action("Pause") { engine.pause(d.id) }
                State.PAUSED -> action("Resume") {
                    engine.resume(d.id)
                    if (engine.wifiOnly) toast("Downloads run on Wi-Fi only")
                }
                State.FINISHED -> action("Open") { open(engine.getUri(d.id), d.name) }
                State.FAILED -> action("Retry") { engine.retry(d.id) }
            }
            action(if (d.state == State.FINISHED) "Delete file" else "Remove") {
                if (d.state == State.FINISHED) delete(engine.getUri(d.id))
                engine.remove(d.id)
            }
            card.add(actions)
            box.add(card, margin = 3)
        }
    }

    private fun mb(bytes: Long) = String.format(Locale.US, "%.1f MB", bytes / 1048576.0)

    private fun delete(uri: Uri?) {
        uri ?: return
        runCatching {
            if (uri.scheme == "file") File(uri.path!!).delete()
            else activity.contentResolver.delete(uri, null, null)
        }
    }

    private fun open(uri: Uri?, name: String) {
        uri ?: return toast("File not found")
        val mime = MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase(Locale.US)) ?: "*/*"
        fun view(target: Uri) {
            val intent = Intent(Intent.ACTION_VIEW).setDataAndType(target, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            try {
                activity.startActivity(intent)
            } catch (e: ActivityNotFoundException) {
                toast("No app can open this file")
            }
        }
        // Android 8 and 9 save a plain file path, which other apps may not receive directly.
        if (uri.scheme == "file") MediaScannerConnection.scanFile(activity, arrayOf(uri.path), arrayOf(mime)) { _, content ->
            activity.runOnUiThread { if (content != null) view(content) else toast("File is in your Downloads folder") }
        } else view(uri)
    }

    private fun toast(message: String) = Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()

    private companion object {
        var shared: DownloadEngine? = null
    }
}
