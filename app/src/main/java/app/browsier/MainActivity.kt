package app.browsier

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.ConnectivityManager
import android.graphics.Bitmap
import android.net.TrafficStats
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.text.SpannableString
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.WebResourceResponse
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Toast
import app.browsier.features.AdBlocker
import app.browsier.features.PageScripts
import app.browsier.features.ReaderMode
import java.io.ByteArrayInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class Tab(var title: String = "", var url: String = "") {
    var web: WebView? = null
    var desktop = false
}

open class MainActivity : Activity(), PullButton.Listener {
    open val isPrivate: Boolean get() = false
    internal lateinit var store: Store
    internal lateinit var downloads: Downloads
    internal lateinit var adBlocker: AdBlocker
    private lateinit var permissions: SitePermissions
    private var downloadsOpen = false
    private var upgraded = ""

    private lateinit var pageHost: FrameLayout
    private lateinit var home: ScrollView
    private lateinit var progress: ProgressBar
    private lateinit var scrim: View
    private lateinit var menu: ScrollView
    private lateinit var dock: LinearLayout
    private lateinit var tray: HorizontalScrollView
    private lateinit var sheet: ScrollView
    private lateinit var quick: LinearLayout
    private val slots = mutableListOf<android.widget.TextView>()
    private val ticker = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            countData()
            updateBar()
            ticker.postDelayed(this, 2000)
        }
    }
    private var lastBytes = 0L

    private val tabs = mutableListOf<Tab>()
    private var index = 0
    private var open = 0f
    private var startBytes = 0L
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var fullView: View? = null
    private var fullCallback: WebChromeClient.CustomViewCallback? = null

    private val soft = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val trayHeight get() = dp(170)
    private val tab get() = tabs[index]

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this, isPrivate)
        downloads = Downloads(this, isPrivate)
        adBlocker = AdBlocker(applicationContext)
        permissions = SitePermissions(this, store)
        startBytes = traffic()
        lastBytes = startBytes
        if (!isPrivate && store.flag("restore", true)) store.links("tabs").forEach { tabs += Tab(it.title, it.url) }
        if (tabs.isEmpty()) tabs += Tab()
        index = store.currentTab.coerceIn(0, tabs.lastIndex)
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        buildLayout()
        show()
        if (savedInstanceState == null) openFrom(intent)
        downloads.listener = { if (downloadsOpen && !downloads.refresh()) downloadSheet() }
        refreshAdListsIfDue()
    }

    /** Filter lists are a few MB, so they refresh by themselves only on unmetered networks. */
    private fun refreshAdListsIfDue() {
        if (isPrivate || !adBlocker.enabled) return
        if (System.currentTimeMillis() - store.long("adblock_updated") < 7 * 24 * 3600_000L) return
        if ((getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered) return
        updateAdBlocker(false)
    }

    internal fun updateAdBlocker(announce: Boolean) {
        if (announce) toast("Updating filter lists…")
        adBlocker.update { ok ->
            if (ok) store.setLong("adblock_updated", System.currentTimeMillis())
            if (announce) toast(if (ok) "Filter lists updated" else "Could not update the lists")
        }
    }

    internal fun currentWeb() = tab.web
    internal fun currentUrl() = tab.url
    internal fun currentTitle() = tab.title.ifEmpty { tab.url }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openFrom(intent)
    }

    private fun openFrom(intent: Intent?) {
        val data = intent?.data ?: return
        if (intent.action != Intent.ACTION_VIEW || data.scheme !in listOf("http", "https")) return
        hideSheet()
        settle(false)
        if (tab.url.isNotEmpty()) newTab()
        load(data.toString())
    }

    // region layout

    private fun buildLayout() {
        val root = FrameLayout(this)
        root.setBackgroundColor(color(R.color.bg))

        pageHost = FrameLayout(this)
        pageHost.background = rounded(color(R.color.page), 20)
        pageHost.clipToOutline = true
        home = ScrollView(this)
        home.setBackgroundColor(color(R.color.page))
        pageHost.addView(home)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        progress.visibility = View.GONE
        pageHost.addView(progress, FrameLayout.LayoutParams(-1, dp(3), Gravity.TOP))
        root.addView(pageHost, FrameLayout.LayoutParams(-1, -1).apply { setMargins(dp(4), dp(4), dp(4), dp(68)) })

        scrim = View(this)
        scrim.setBackgroundColor(0xFF06100F.toInt())
        scrim.alpha = 0f
        scrim.visibility = View.GONE
        scrim.setOnClickListener { hideSheet(); settle(false) }
        root.addView(scrim)

        menu = ScrollView(this)
        menu.background = rounded(color(R.color.bg), 24)
        menu.visibility = View.INVISIBLE
        root.addView(menu, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { setMargins(dp(4), dp(4), dp(4), trayHeight + dp(136)) })

        dock = column()
        val bar = row()
        bar.background = rounded(color(R.color.cap), 26)
        bar.setPadding(dp(6), dp(6), dp(6), dp(6))
        slots.clear()
        repeat(4) { i ->
            val view = barButton("") { run(slotId(i)) }
            view.setOnLongClickListener { choose("slot$i", SIDE_DEFAULTS[i]); true }
            slots += view
        }
        val pull = PullButton(this, this)
        pull.background = rounded((color(R.color.capink) and 0x00FFFFFF) or 0x24000000, 16)
        val handle = View(this)
        handle.background = rounded(color(R.color.capink), 3)
        pull.add(handle, dp(30), dp(3))
        pull.add(text("Search", 11f, color(R.color.capink), true), -2, -2)
        pull.setOnClickListener { if (open > 0f) settle(false) else searchSheet() }
        bar.add(slots[0], dp(52), dp(44))
        bar.add(slots[1], dp(40), dp(44))
        bar.add(pull, 0, dp(44), 1f, 0)
        bar.add(slots[2], dp(40), dp(44))
        bar.add(slots[3], dp(48), dp(44))
        quick = row()
        quick.background = rounded(color(R.color.bg), 22)
        quick.setPadding(dp(4), dp(4), dp(4), dp(4))
        quick.visibility = View.INVISIBLE
        dock.add(quick, -1, dp(62))
        (quick.layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(6)
        dock.add(bar, -1, dp(56))
        tray = HorizontalScrollView(this)
        tray.isHorizontalScrollBarEnabled = false
        tray.visibility = View.INVISIBLE
        dock.add(tray, -1, trayHeight)
        dock.translationY = trayHeight.toFloat()
        root.addView(dock, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(4), 0, dp(4), dp(6)) })

        sheet = ScrollView(this)
        sheet.background = rounded(color(R.color.bg), 24)
        sheet.visibility = View.GONE
        root.addView(sheet, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(4), dp(40), dp(4), dp(4)) })

        // Keep everything clear of the status bar, navigation bar and keyboard.
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                view.setPadding(i.left, i.top, i.right, i.bottom)
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
        setContentView(root)
    }

    private fun barButton(label: String, onClick: () -> Unit) =
        button(label, color(R.color.cap), color(R.color.capink), onClick).apply {
            minHeight = 0
            setPadding(0, 0, 0, 0)
        }

    // endregion

    // region pull bar

    override fun openness() = open
    override fun travel() = trayHeight.toFloat()

    override fun onDrag(open: Float) {
        if (this.open == 0f) refreshPanels()
        paint(open)
    }

    override fun onRelease(open: Boolean) = settle(open)

    override fun onSwitch(direction: Int) {
        if (tabs.size < 2) return
        switchTo((index + direction + tabs.size) % tabs.size, direction)
    }

    private fun menuHidden() = -(menu.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels) - dp(24).toFloat()

    private fun paint(value: Float) {
        dock.animate().cancel()
        menu.animate().cancel()
        scrim.animate().cancel()
        quick.animate().cancel()
        open = value
        val visible = if (value > 0f) View.VISIBLE else View.INVISIBLE
        menu.visibility = visible
        tray.visibility = visible
        quick.visibility = visible
        quick.alpha = value
        scrim.visibility = if (value > 0f) View.VISIBLE else View.GONE
        dock.translationY = (1 - value) * trayHeight
        menu.translationY = (1 - value) * menuHidden()
        scrim.alpha = value * 0.5f
    }

    private fun settle(show: Boolean) {
        if (show && open == 0f) {
            refreshPanels()
            paint(0.001f)
        }
        if (!show && open == 0f) return
        open = if (show) 1f else 0f
        quick.animate().alpha(if (show) 1f else 0f).setDuration(if (show) 420L else 180L)
            .withEndAction { if (!show) quick.visibility = View.INVISIBLE }.start()
        dock.animate().translationY(if (show) 0f else trayHeight.toFloat()).setInterpolator(soft).setDuration(420).withEndAction(null).start()
        menu.animate().translationY(if (show) 0f else menuHidden()).setInterpolator(soft).setDuration(420)
            .withEndAction { if (!show) { menu.visibility = View.INVISIBLE; tray.visibility = View.INVISIBLE } }.start()
        scrim.animate().alpha(if (show) 0.5f else 0f).setDuration(420)
            .withEndAction { if (!show) scrim.visibility = View.GONE }.start()
    }

    private fun refreshPanels() {
        refreshQuick()
        // Menu from the top
        val grid = GridLayout(this)
        grid.columnCount = 4
        val items = mutableListOf<Pair<String, () -> Unit>>(
            "New tab" to { newTab() },
            "Close tab" to { closeTab() },
            "Home" to { goHome() },
            "Reload" to { tab.web?.reload(); Unit },
            (if (isBookmarked()) "Unbookmark" else "Bookmark") to { toggleBookmark() },
            "Bookmarks" to { linkSheet("Bookmarks", "bookmarks") },
            "History" to { linkSheet("History", "history") },
            "Downloads" to { downloadSheet() },
            "Save offline" to { saveOffline() },
            "Library" to { librarySheet() },
            "Share" to { share() },
            "Find" to { findSheet() },
            "Translate" to { translate() },
            (if (tab.desktop) "Mobile site" else "Desktop site") to { toggleDesktop() }
        )
        if (store.flag("reader", true)) items += "Reader" to { script(ReaderMode.SCRIPT) }
        if (store.flag("highlighter", false)) items += "Highlight" to { script(PageScripts.HIGHLIGHTER) }
        if (store.flag("dark", false)) items += "Dark page" to { script(PageScripts.DARK_PAGES) }
        if (!isPrivate && Build.VERSION.SDK_INT >= 28) items += "Private" to { openPrivate() }
        if (!isPrivate) items += "Settings" to { settingsSheet() }
        val cell = (resources.displayMetrics.widthPixels - dp(24)) / 4 - dp(8)
        items.forEach { (label, action) ->
            val view = button(label) { settle(false); action() }
            view.textSize = 12f
            val params = GridLayout.LayoutParams()
            params.width = cell
            params.height = dp(56)
            params.setMargins(dp(4), dp(4), dp(4), dp(4))
            grid.addView(view, params)
        }
        grid.setPadding(dp(8), dp(10), dp(8), dp(10))
        menu.removeAllViews()
        menu.addView(grid)

        // Tabs under the bar
        val strip = row()
        tabs.forEachIndexed { i, t ->
            val card = button(t.title.ifEmpty { "New tab" }) {
                settle(false)
                if (i != index) switchTo(i, if (i > index) 1 else -1)
            }
            card.gravity = Gravity.TOP or Gravity.START
            card.maxLines = 4
            if (i == index) card.background = rounded(color(R.color.page), 20, color(R.color.brand))
            strip.add(card, dp(120), -1, 0f, 4)
        }
        val plus = button("+") { settle(false); newTab() }
        plus.textSize = 26f
        plus.contentDescription = "New tab"
        strip.add(plus, dp(76), -1, 0f, 4)
        strip.setPadding(0, dp(6), 0, 0)
        tray.removeAllViews()
        tray.addView(strip, ViewGroup.LayoutParams(-2, trayHeight))
    }

    // endregion

    // region tabs and pages

    private fun openPrivate() {
        startActivity(Intent(this, PrivateActivity::class.java))
    }

    private fun script(js: String) {
        val web = tab.web ?: return toast("Open a page first")
        web.evaluateJavascript(js, null)
    }

    private fun translate() {
        if (!tab.url.startsWith("http")) return toast("Open a web page first")
        val language = store.string("language", "").ifEmpty { Locale.getDefault().language }
        load("https://translate.google.com/translate?sl=auto&tl=$language&u=" + Uri.encode(tab.url))
    }

    private fun isSaved(url: String) = url.startsWith(Uri.fromFile(libraryDir()).toString())

    /** Saved pages may read their own file but never run scripts. */
    private fun prepare(web: WebView, url: String) {
        val saved = isSaved(url)
        web.settings.allowFileAccess = saved
        web.settings.javaScriptEnabled = !saved && store.flag("js", true)
        web.settings.textZoom = store.number("zoom", 100)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, !store.flag("block3p", true))
    }

    internal fun applySettings() {
        tabs.forEach { t -> t.web?.let { prepare(it, t.url) } }
    }

    private fun show() {
        tabs.forEach { it.web?.visibility = View.GONE }
        if (tab.url.isEmpty()) {
            drawHome()
            home.visibility = View.VISIBLE
        } else {
            home.visibility = View.GONE
            val web = tab.web ?: createWeb(tab).also { prepare(it, tab.url); it.loadUrl(tab.url) }
            web.visibility = View.VISIBLE
        }
        progress.visibility = View.GONE
        progress.bringToFront()
        updateBar()
    }

    private fun updateBar() {
        val web = tab.web
        slots.forEachIndexed { i, view ->
            val action = action(slotId(i))
            view.text = if (action.id == "data") "${size(today())}\ntoday" else action.icon
            view.textSize = if (action.id == "data") 10f else 22f
            view.contentDescription = action.label
            view.alpha = when (action.id) {
                "back" -> if (tab.url.isNotEmpty()) 1f else 0.3f
                "forward" -> if (web?.canGoForward() == true) 1f else 0.3f
                else -> 1f
            }
        }
    }

    // region data meter

    /** Bytes received and sent by this app, as Android counts them. */
    private fun traffic(): Long {
        val uid = Process.myUid()
        return TrafficStats.getUidRxBytes(uid).coerceAtLeast(0L) + TrafficStats.getUidTxBytes(uid).coerceAtLeast(0L)
    }

    private fun day() = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun today() = store.dataFor(day())

    private fun countData() {
        val now = traffic()
        if (now > lastBytes) store.setData(day(), today() + (now - lastBytes))
        lastBytes = now
    }

    private fun size(bytes: Long): String {
        val mb = bytes / 1048576.0
        return when {
            mb < 10 -> String.format(Locale.US, "%.1f MB", mb)
            mb < 1024 -> "${mb.toLong()} MB"
            else -> String.format(Locale.US, "%.2f GB", mb / 1024)
        }
    }

    private fun dataSheet() {
        countData()
        showSheet("Data used") { box ->
            listOf("Today" to today(), "Since Browsier opened" to (traffic() - startBytes).coerceAtLeast(0L)).forEach { (label, bytes) ->
                val card = column()
                card.background = rounded(color(R.color.page), 16)
                card.setPadding(dp(14), dp(10), dp(14), dp(10))
                card.add(text(label, 12f, color(R.color.mute)))
                card.add(text(size(bytes), 26f, bold = true))
                box.add(card, margin = 4)
            }
            box.add(text("Download + upload, counted by Android for this app, including downloads.", 12f, color(R.color.mute)), margin = 8)
        }
    }

    // endregion

    // region customizable buttons

    private class Action(val id: String, val icon: String, val label: String, val run: () -> Unit)

    private val actions by lazy {
        listOf(
            Action("back", "‹", "Back") { tab.web?.let { if (it.canGoBack()) it.goBack() else goHome() }; Unit },
            Action("forward", "›", "Forward") { goForward() },
            Action("downloads", "↓", "Downloads") { downloadSheet() },
            Action("data", "◔", "Data used") { dataSheet() },
            Action("newtab", "＋", "New tab") { newTab() },
            Action("closetab", "×", "Close tab") { closeTab() },
            Action("reload", "↻", "Reload") { tab.web?.reload(); Unit },
            Action("home", "⌂", "Home") { goHome() },
            Action("bookmark", "☆", "Bookmark") { toggleBookmark() },
            Action("bookmarks", "★", "Bookmarks") { linkSheet("Bookmarks", "bookmarks") },
            Action("history", "◷", "History") { linkSheet("History", "history") },
            Action("share", "↗", "Share") { share() },
            Action("find", "⌕", "Find") { findSheet() },
            Action("library", "▤", "Library") { librarySheet() },
            Action("save", "⤓", "Save offline") { saveOffline() },
            Action("translate", "⇄", "Translate") { translate() },
            Action("desktop", "▭", "Desktop site") { toggleDesktop() }
        )
    }

    private fun action(id: String) = actions.firstOrNull { it.id == id } ?: actions[0]

    private fun slotId(i: Int) = store.button("slot$i", SIDE_DEFAULTS[i])

    private fun run(id: String) {
        settle(false)
        action(id).run()
        updateBar()
    }

    /** Long-press a button to pick what it does. */
    private fun choose(key: String, fallback: String) {
        val current = actions.indexOfFirst { it.id == store.button(key, fallback) }
        AlertDialog.Builder(this)
            .setTitle("Change this button")
            .setSingleChoiceItems(actions.map { "${it.icon}  ${it.label}" }.toTypedArray(), current) { dialog, which ->
                store.setButton(key, actions[which].id)
                refreshQuick()
                updateBar()
                dialog.dismiss()
            }
            .show()
    }

    /** The six buttons that appear above the bar when it is pulled up. */
    private fun refreshQuick() {
        quick.removeAllViews()
        QUICK_DEFAULTS.forEachIndexed { i, fallback ->
            val action = action(store.button("quick$i", fallback))
            val view = button("${action.icon}\n${action.label}") { run(action.id) }
            view.textSize = 10f
            view.maxLines = 2
            view.setPadding(dp(1), dp(4), dp(1), dp(4))
            view.setOnLongClickListener { choose("quick$i", fallback); true }
            quick.add(view, 0, -1, 1f, 2)
        }
    }

    // endregion

    private fun switchTo(target: Int, direction: Int) {
        index = target
        show()
        pageHost.translationX = direction * pageHost.width.toFloat()
        pageHost.animate().translationX(0f).setInterpolator(OvershootInterpolator(0.8f)).setDuration(420).start()
        toast("Tab ${index + 1} of ${tabs.size}")
    }

    private fun newTab() {
        tabs += Tab()
        index = tabs.lastIndex
        show()
        pageHost.translationY = pageHost.height.toFloat()
        pageHost.scaleX = 0.4f
        pageHost.scaleY = 0.4f
        pageHost.animate().translationY(0f).scaleX(1f).scaleY(1f)
            .setInterpolator(OvershootInterpolator(1f)).setDuration(520).start()
        toast("New tab · ${tabs.size}")
    }

    private fun closeTab() {
        destroy(tab)
        tabs.removeAt(index)
        if (tabs.isEmpty()) tabs += Tab()
        index = (index - 1).coerceAtLeast(0)
        show()
        pageHost.alpha = 0.2f
        pageHost.scaleX = 0.9f
        pageHost.scaleY = 0.9f
        pageHost.animate().alpha(1f).scaleX(1f).scaleY(1f).setInterpolator(soft).setDuration(380).start()
        toast("Tab closed")
    }

    private fun destroy(t: Tab) {
        t.web?.let { pageHost.removeView(it); it.destroy() }
        t.web = null
    }

    private fun goHome() {
        destroy(tab)
        tab.url = ""
        tab.title = ""
        show()
    }

    private fun goForward() {
        val web = tab.web ?: return
        if (web.canGoForward()) web.goForward()
    }

    internal fun load(input: String) {
        val value = input.trim()
        if (value.isEmpty()) return
        var url = when {
            isSaved(value) -> value
            value.startsWith("http://") || value.startsWith("https://") -> value
            !value.contains(" ") && value.contains(".") -> "https://$value"
            else -> (SEARCH_ENGINES[store.string("search", "DuckDuckGo")] ?: SEARCH_ENGINES.getValue("DuckDuckGo")) + Uri.encode(value)
        }
        if (store.flag("https", false) && url.startsWith("http://")) url = "https://" + url.removePrefix("http://")
        tab.url = url
        tab.title = value
        val web = tab.web
        if (web == null) show() else {
            prepare(web, url)
            web.loadUrl(url)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWeb(t: Tab): WebView {
        val web = WebView(this)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        web.importantForAutofill =
            if (isPrivate) View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS else View.IMPORTANT_FOR_AUTOFILL_YES
        web.settings.setGeolocationEnabled(true)
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                if (uri.scheme == "http" && request.isForMainFrame && store.flag("https", false)) {
                    val secure = "https://" + uri.toString().substringAfter("://")
                    // A site that sends HTTPS back to HTTP would loop forever.
                    if (secure == upgraded) toast("This site has no secure version")
                    else {
                        upgraded = secure
                        view.loadUrl(secure)
                    }
                    return true
                }
                if (uri.scheme == "http" || uri.scheme == "https") return false
                // Only hand a few harmless kinds of link to other apps, and only after a tap.
                if (request.hasGesture() && uri.scheme in listOf("mailto", "tel", "sms", "market")) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                    } catch (e: ActivityNotFoundException) {
                        toast("No app can open this link")
                    }
                }
                return true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (request.isForMainFrame || !adBlocker.shouldBlock(request.url.toString(), t.url)) return null
                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                t.url = url
                prepare(view, url)
                if (t === tabs.getOrNull(index)) updateBar()
            }

            override fun onPageFinished(view: WebView, url: String) {
                t.url = url
                if (!isSaved(url)) {
                    t.title = view.title ?: url
                    store.addHistory(Link(t.title, url))
                    if (store.flag("cookies", false)) view.evaluateJavascript(PageScripts.COOKIE_REJECT, null)
                }
                if (t === tabs.getOrNull(index)) updateBar()
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) = permissions.request(request)

            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) =
                permissions.location(origin, callback)

            override fun onProgressChanged(view: WebView, value: Int) {
                if (t !== tabs.getOrNull(index)) return
                progress.progress = value
                progress.visibility = if (value < 100) View.VISIBLE else View.GONE
            }

            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                return try {
                    startActivityForResult(params.createIntent(), FILE_REQUEST)
                    true
                } catch (e: ActivityNotFoundException) {
                    fileCallback = null
                    false
                }
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                exitFullScreen()
                fullView = view
                fullCallback = callback
                view.setBackgroundColor(0xFF000000.toInt())
                (window.decorView as ViewGroup).addView(view, ViewGroup.LayoutParams(-1, -1))
            }

            override fun onHideCustomView() = exitFullScreen()
        }
        web.setDownloadListener { url, userAgent, disposition, mime, _ ->
            downloads.start(url, userAgent, CookieManager.getInstance().getCookie(url), disposition, mime)
        }
        t.web = web
        pageHost.addView(web, FrameLayout.LayoutParams(-1, -1))
        return web
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        this.permissions.result(requestCode, grantResults)
    }

    private fun exitFullScreen() {
        fullView?.let { (window.decorView as ViewGroup).removeView(it) }
        fullView = null
        fullCallback?.onCustomViewHidden()
        fullCallback = null
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != FILE_REQUEST) return
        fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data))
        fileCallback = null
    }

    // endregion

    // region home and sheets

    private fun drawHome() {
        val box = column()
        box.setPadding(dp(16), dp(20), dp(16), dp(20))
        box.add(text(if (isPrivate) "Private window" else "Browsier", 30f, bold = true))
        if (isPrivate) {
            box.add(text("History, cookies and tabs from this window are erased when you close it. Sites and your network can still see you. Downloaded files stay.", 13f, color(R.color.mute)), margin = 6)
            box.add(button("Close private window") { finish() }, margin = 6)
        } else {
            val pins = row()
            val features = mutableListOf<Pair<String, () -> Unit>>(
                "▤\nLibrary" to { librarySheet() },
                "⊞\nAdd-ons" to { addOnSheet() },
                "◔\nData" to { dataSheet() }
            )
            if (Build.VERSION.SDK_INT >= 28) features += "◐\nPrivate" to { openPrivate() }
            features.forEach { (label, open) ->
                val pin = button(label, color(R.color.bg)) { open() }
                pin.textSize = 12f
                pin.text = SpannableString(label).apply { setSpan(RelativeSizeSpan(1.9f), 0, label.indexOf('\n'), 0) }
                pins.add(pin, 0, dp(72), 1f, 3)
            }
            box.add(pins, margin = 4)
        }
        box.add(text("Shortcuts", 15f, bold = true), margin = 6)
        val shorts = store.links("shortcuts", listOf(
            Link("Wikipedia", "https://wikipedia.org"),
            Link("GitHub", "https://github.com")
        ))
        val grid = GridLayout(this)
        grid.columnCount = 4
        val cell = (resources.displayMetrics.widthPixels - dp(40)) / 4
        fun tile(letter: String, name: String, onClick: () -> Unit, onHold: (() -> Unit)? = null) {
            val view = column()
            view.gravity = Gravity.CENTER_HORIZONTAL
            val icon = text(letter, 20f, bold = true)
            icon.gravity = Gravity.CENTER
            icon.background = rounded(color(R.color.bg), 18, color(R.color.line))
            view.add(icon, dp(56), dp(56))
            val label = text(name, 11f)
            label.maxLines = 1
            label.gravity = Gravity.CENTER
            view.add(label)
            view.setOnClickListener { onClick() }
            if (onHold != null) view.setOnLongClickListener { onHold(); true }
            val params = GridLayout.LayoutParams()
            params.width = cell
            params.setMargins(0, dp(6), 0, dp(6))
            grid.addView(view, params)
        }
        shorts.forEachIndexed { i, link ->
            tile(link.title.take(1).uppercase(), link.title, { load(link.url) }) {
                AlertDialog.Builder(this)
                    .setMessage("Remove ${link.title}?")
                    .setPositiveButton("Remove") { _, _ -> shorts.removeAt(i); store.save("shortcuts", shorts); drawHome() }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
        tile("+", "Add", { addShortcutSheet(shorts) })
        box.add(grid)
        home.removeAllViews()
        home.addView(box)
    }

    internal fun showSheet(title: String, fill: (LinearLayout) -> Unit) {
        downloadsOpen = false
        settle(false)
        val box = column()
        box.setPadding(dp(12), dp(14), dp(12), dp(12))
        box.add(text(title, 18f, bold = true), margin = 4)
        fill(box)
        sheet.removeAllViews()
        sheet.addView(box)
        val wasHidden = sheet.visibility != View.VISIBLE
        sheet.visibility = View.VISIBLE
        scrim.animate().cancel()
        scrim.visibility = View.VISIBLE
        scrim.alpha = 0.5f
        if (wasHidden) {
            sheet.translationY = dp(60).toFloat()
            sheet.alpha = 0f
            sheet.animate().translationY(0f).alpha(1f).setInterpolator(soft).setDuration(320).start()
        }
    }

    internal fun hideSheet() {
        downloadsOpen = false
        if (sheet.visibility != View.VISIBLE) return
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(sheet.windowToken, 0)
        sheet.visibility = View.GONE
        sheet.removeAllViews()
        scrim.visibility = View.GONE
        scrim.alpha = 0f
    }

    private fun input(hint: String): EditText = EditText(this).apply {
        this.hint = hint
        setSingleLine()
        setTextColor(color(R.color.ink))
        setHintTextColor(color(R.color.mute))
        background = rounded(color(R.color.page), 16, color(R.color.line))
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }

    private fun focus(field: EditText) {
        field.requestFocus()
        field.postDelayed({
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(field, 0)
        }, 120)
    }

    private fun searchSheet() {
        val field = input("Search or type a URL")
        field.imeOptions = EditorInfo.IME_ACTION_GO
        fun go() {
            val value = field.text.toString()
            hideSheet()
            load(value)
        }
        field.setOnEditorActionListener { _, _, _ -> go(); true }
        showSheet("Search") { box ->
            box.add(field, margin = 4)
            box.add(button("Go", color(R.color.brand), color(R.color.page)) { go() }, margin = 4)
        }
        focus(field)
    }

    private fun addShortcutSheet(shorts: MutableList<Link>) {
        val name = input("Name")
        val address = input("Web address")
        showSheet("Add shortcut") { box ->
            box.add(name, margin = 4)
            box.add(address, margin = 4)
            box.add(button("Add", color(R.color.brand), color(R.color.page)) {
                val url = address.text.toString().trim()
                if (url.isEmpty()) {
                    toast("Enter a web address")
                } else {
                    shorts.add(Link(name.text.toString().trim().ifEmpty { url }, url))
                    store.save("shortcuts", shorts)
                    hideSheet()
                    drawHome()
                }
            }, margin = 4)
        }
        focus(name)
    }

    private fun findSheet() {
        val web = tab.web ?: return toast("Open a page first")
        val field = input("Find in page")
        field.imeOptions = EditorInfo.IME_ACTION_SEARCH
        field.setOnEditorActionListener { _, _, _ -> web.findNext(true); true }
        field.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable) = web.findAllAsync(s.toString())
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        })
        showSheet("Find in page") { box ->
            box.add(field, margin = 4)
            box.add(button("Next match") { web.findNext(true) }, margin = 4)
            box.add(button("Done") { web.clearMatches(); hideSheet() }, margin = 4)
        }
        // Leave the page visible while searching it.
        scrim.visibility = View.GONE
        focus(field)
    }

    private fun linkSheet(title: String, key: String) {
        val links = store.links(key)
        showSheet(title) { box ->
            if (links.isEmpty()) box.add(text("Nothing here yet.", 13f, color(R.color.mute)), margin = 8)
            else box.add(button("Clear $title") { store.save(key, emptyList()); linkSheet(title, key) }, margin = 3)
            links.take(100).forEach { link ->
                val row = button("${link.title}\n${link.url}") { hideSheet(); load(link.url) }
                row.gravity = Gravity.START
                row.maxLines = 2
                row.ellipsize = android.text.TextUtils.TruncateAt.END
                box.add(row, margin = 3)
            }
        }
    }

    private fun downloadSheet() {
        showSheet("Downloads") { box ->
            downloads.render(box) { downloadSheet() }
        }
        downloadsOpen = true
    }

    // endregion

    private fun isBookmarked() = store.links("bookmarks").any { it.url == tab.url }

    private fun toggleBookmark() {
        if (tab.url.isEmpty()) return toast("Open a page first")
        if (isPrivate) return toast("Bookmarks can't be saved from a private window")
        if (isSaved(tab.url)) return toast("This page is already in your library")
        val list = store.links("bookmarks")
        if (list.removeAll { it.url == tab.url }) toast("Bookmark removed")
        else {
            list.add(0, Link(tab.title, tab.url))
            toast("Bookmarked")
        }
        store.save("bookmarks", list)
    }

    private fun share() {
        if (tab.url.isEmpty()) return toast("Open a page first")
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, tab.url)
        startActivity(Intent.createChooser(intent, "Share page"))
    }

    private fun toggleDesktop() {
        val web = tab.web ?: return toast("Open a page first")
        tab.desktop = !tab.desktop
        val mobile = WebSettings.getDefaultUserAgent(this)
        web.settings.userAgentString =
            if (tab.desktop) mobile.replace(Regex("\\(Linux; Android[^)]*\\)"), "(X11; Linux x86_64)").replace("Mobile ", "")
            else mobile
        web.reload()
    }

    internal fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val web = tabs[index].web
        when {
            fullView != null -> exitFullScreen()
            sheet.visibility == View.VISIBLE -> hideSheet()
            open > 0f -> settle(false)
            web != null && web.canGoBack() -> web.goBack()
            tab.url.isNotEmpty() -> goHome()
            tabs.size > 1 -> closeTab()
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    override fun onResume() {
        super.onResume()
        ticker.post(tick)
    }

    override fun onPause() {
        super.onPause()
        ticker.removeCallbacks(tick)
        countData()
        store.save("tabs", tabs.map { Link(it.title, it.url) })
        store.currentTab = index
        CookieManager.getInstance().flush()
    }

    override fun onDestroy() {
        downloads.listener = null
        tabs.forEach { destroy(it) }
        super.onDestroy()
    }

    private companion object {
        const val FILE_REQUEST = 1
        val SIDE_DEFAULTS = listOf("data", "back", "forward", "downloads")
        val QUICK_DEFAULTS = listOf("newtab", "reload", "home", "bookmark", "share", "find")
    }
}
