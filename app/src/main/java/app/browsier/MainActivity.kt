package app.browsier

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.net.TrafficStats
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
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

class Tab(var title: String = "", var url: String = "") {
    var web: WebView? = null
    var desktop = false
}

class MainActivity : Activity(), PullButton.Listener {
    private lateinit var store: Store
    private lateinit var downloads: Downloads

    private lateinit var pageHost: FrameLayout
    private lateinit var home: ScrollView
    private lateinit var progress: ProgressBar
    private lateinit var scrim: View
    private lateinit var menu: ScrollView
    private lateinit var dock: LinearLayout
    private lateinit var tray: HorizontalScrollView
    private lateinit var sheet: ScrollView
    private lateinit var meter: android.widget.TextView
    private lateinit var back: android.widget.TextView
    private lateinit var forward: android.widget.TextView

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
        store = Store(this)
        downloads = Downloads(this, store)
        startBytes = received()
        store.links("tabs").forEach { tabs += Tab(it.title, it.url) }
        if (tabs.isEmpty()) tabs += Tab()
        index = store.currentTab.coerceIn(0, tabs.lastIndex)
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        buildLayout()
        show()
        if (savedInstanceState == null) openFrom(intent)
    }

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
        root.addView(menu, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { setMargins(dp(4), dp(4), dp(4), 0) })

        dock = column()
        val bar = row()
        bar.background = rounded(color(R.color.cap), 26)
        bar.setPadding(dp(6), dp(6), dp(6), dp(6))
        meter = barButton("0 MB") { toast("Data received by Browsier since it opened (approximate)") }
        meter.textSize = 11f
        back = barButton("‹") { tab.web?.let { if (it.canGoBack()) it.goBack() else goHome() } }
        forward = barButton("›") { goForward() }
        back.textSize = 24f
        forward.textSize = 24f
        val pull = PullButton(this, this)
        pull.background = rounded((color(R.color.capink) and 0x00FFFFFF) or 0x24000000, 16)
        val handle = View(this)
        handle.background = rounded(color(R.color.capink), 3)
        pull.add(handle, dp(30), dp(3))
        pull.add(text("Search", 11f, color(R.color.capink), true), -2, -2)
        pull.setOnClickListener { if (open > 0f) settle(false) else searchSheet() }
        val files = barButton("↓") { downloadSheet() }
        files.textSize = 22f
        files.contentDescription = "Downloads"
        back.contentDescription = "Back"
        forward.contentDescription = "Forward"
        bar.add(meter, dp(54), dp(44))
        bar.add(back, dp(40), dp(44))
        bar.add(pull, 0, dp(44), 1f, 0)
        bar.add(forward, dp(40), dp(44))
        bar.add(files, dp(48), dp(44))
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
        open = value
        val visible = if (value > 0f) View.VISIBLE else View.INVISIBLE
        menu.visibility = visible
        tray.visibility = visible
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
        dock.animate().translationY(if (show) 0f else trayHeight.toFloat()).setInterpolator(soft).setDuration(420).withEndAction(null).start()
        menu.animate().translationY(if (show) 0f else menuHidden()).setInterpolator(soft).setDuration(420)
            .withEndAction { if (!show) { menu.visibility = View.INVISIBLE; tray.visibility = View.INVISIBLE } }.start()
        scrim.animate().alpha(if (show) 0.5f else 0f).setDuration(420)
            .withEndAction { if (!show) scrim.visibility = View.GONE }.start()
    }

    private fun refreshPanels() {
        // Menu from the top
        val grid = GridLayout(this)
        grid.columnCount = 4
        val items = listOf<Pair<String, () -> Unit>>(
            "New tab" to { newTab() },
            "Close tab" to { closeTab() },
            "Home" to { goHome() },
            "Reload" to { tab.web?.reload(); Unit },
            (if (isBookmarked()) "Unbookmark" else "Bookmark") to { toggleBookmark() },
            "Bookmarks" to { linkSheet("Bookmarks", "bookmarks") },
            "History" to { linkSheet("History", "history") },
            "Share" to { share() },
            "Find" to { findSheet() },
            (if (tab.desktop) "Mobile site" else "Desktop site") to { toggleDesktop() }
        )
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

    private fun show() {
        tabs.forEach { it.web?.visibility = View.GONE }
        if (tab.url.isEmpty()) {
            drawHome()
            home.visibility = View.VISIBLE
        } else {
            home.visibility = View.GONE
            val web = tab.web ?: createWeb(tab).also { it.loadUrl(tab.url) }
            web.visibility = View.VISIBLE
        }
        progress.visibility = View.GONE
        progress.bringToFront()
        updateBar()
    }

    private fun updateBar() {
        val web = tab.web
        meter.text = "${(received() - startBytes) / 1048576} MB"
        back.alpha = if (tab.url.isNotEmpty()) 1f else 0.3f
        forward.alpha = if (web != null && (web.canGoForward() || tab.url.isEmpty())) 1f else 0.3f
    }

    private fun received() = TrafficStats.getUidRxBytes(Process.myUid()).coerceAtLeast(0L)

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
        index = (index - 1).coerceAtLeast(0L)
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

    private fun load(input: String) {
        val value = input.trim()
        if (value.isEmpty()) return
        val url = when {
            value.startsWith("http://") || value.startsWith("https://") -> value
            !value.contains(" ") && value.contains(".") -> "https://$value"
            else -> "https://duckduckgo.com/?q=" + Uri.encode(value)
        }
        tab.url = url
        tab.title = value
        val web = tab.web
        if (web == null) show() else web.loadUrl(url)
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
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false)
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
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

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                t.url = url
                if (t === tabs.getOrNull(index)) updateBar()
            }

            override fun onPageFinished(view: WebView, url: String) {
                t.url = url
                t.title = view.title ?: url
                store.addHistory(Link(t.title, url))
                if (t === tabs.getOrNull(index)) updateBar()
            }
        }
        web.webChromeClient = object : WebChromeClient() {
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
            downloads.start(url, userAgent, disposition, mime)
        }
        t.web = web
        pageHost.addView(web, FrameLayout.LayoutParams(-1, -1))
        return web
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
        box.add(text("Browsier", 30f, bold = true))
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

    private fun showSheet(title: String, fill: (LinearLayout) -> Unit) {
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

    private fun hideSheet() {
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
            box.add(button("Refresh") { downloadSheet() }, margin = 3)
        }
    }

    // endregion

    private fun isBookmarked() = store.links("bookmarks").any { it.url == tab.url }

    private fun toggleBookmark() {
        if (tab.url.isEmpty()) return toast("Open a page first")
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

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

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

    override fun onPause() {
        super.onPause()
        store.save("tabs", tabs.map { Link(it.title, it.url) })
        store.currentTab = index
        CookieManager.getInstance().flush()
    }

    override fun onDestroy() {
        tabs.forEach { destroy(it) }
        super.onDestroy()
    }

    private companion object {
        const val FILE_REQUEST = 1
    }
}
