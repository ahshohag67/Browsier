package app.browsier

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.drawable.RippleDrawable
import android.net.ConnectivityManager
import android.graphics.Bitmap
import android.net.TrafficStats
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Process
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import kotlin.math.tanh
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
import android.widget.ImageView
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Toast
import android.view.HapticFeedbackConstants
import android.view.WindowManager
import android.webkit.WebStorage
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import app.browsier.features.AdBlocker
import app.browsier.features.PageScripts
import app.browsier.features.ReaderMode
import java.io.ByteArrayInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class Tab(var title: String = "", var url: String = "", var desktop: Boolean = false) {
    var web: WebView? = null
    var desktopChosen = false
    var loading = false
}

open class MainActivity : Activity(), PullButton.Listener {
    open val isPrivate: Boolean get() = false
    internal lateinit var store: Store
    /** Settings that belong to the whole app, not to one entrance. */
    internal lateinit var meter: Store
    internal lateinit var entrances: Entrances
    private var entrance = Entrance(Entrance.MAIN, "Main")
    private var lockPage: PinPad? = null
    private var lockRequired = false
    private var afterUnlock: (() -> Unit)? = null
    private var door: LinearLayout? = null
    private lateinit var doorText: android.widget.TextView
    private var armed = false
    internal lateinit var downloads: Downloads
    internal lateinit var adBlocker: AdBlocker
    private lateinit var permissions: SitePermissions
    private var downloadsOpen = false
    internal var focusWasActive = false
    private var readAloud: ReadAloud? = null
    private var upgraded = ""
    private var pullLabel: android.widget.TextView? = null
    /** True while a system screen (print, file picker, speech, share, backup) temporarily covers Browsier. */
    internal var expectingExternal = false

    private lateinit var pageHost: FrameLayout
    private lateinit var home: ScrollView
    private lateinit var progress: ProgressBar
    private lateinit var scrim: View
    private lateinit var menu: ScrollView
    private lateinit var dock: LinearLayout
    private lateinit var tray: HorizontalScrollView
    private lateinit var sheet: SwipeScroll
    private lateinit var site: SwipeScroll
    private lateinit var searchPage: LinearLayout
    private lateinit var root: FrameLayout
    private lateinit var bar: LinearLayout
    private lateinit var pull: PullButton
    private lateinit var handle: View
    private lateinit var leftNames: LinearLayout
    private lateinit var rightNames: LinearLayout
    private var sheetTitle = ""
    internal var flipped = ""
    private lateinit var quick: LinearLayout
    private val slots = mutableListOf<ImageView>()
    private val ticker = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            countData()
            updateBar()
            val focus = focusActive()
            if (focusWasActive && !focus) toast("Focus mode ended")
            focusWasActive = focus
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

    override fun attachBaseContext(newBase: Context) {
        val mode = AppTheme.current(newBase)
        if (mode == AppTheme.SYSTEM) {
            super.attachBaseContext(newBase)
            return
        }
        val config = Configuration()
        config.fontScale = 0f
        val night = if (mode == AppTheme.DARK) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        config.uiMode = night
        applyOverrideConfiguration(config)
        super.attachBaseContext(newBase)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val restoreTabs = pendingTabs || savedInstanceState != null
        pendingTabs = false
        val coldStart = !isPrivate && !started
        entrances = Entrances(applicationContext)
        if (!isPrivate) {
            if (!started) entrances.startUp()
            started = true
            entrance = entrances.current
        }
        meter = Store(this, isPrivate)
        store = Store(this, isPrivate, entrance.prefsName)
        if (coldStart) clearExitAtStartup()
        downloads = Downloads(this, isPrivate)
        adBlocker = AdBlocker(applicationContext)
        permissions = SitePermissions(this, store)
        startBytes = traffic()
        lastBytes = startBytes
        if (!isPrivate && (restoreTabs || store.flag("restore", true))) store.links("tabs").forEach { tabs += Tab(it.title, it.url, desktopDefault()) }
        if (tabs.isEmpty()) tabs += Tab(desktop = desktopDefault())
        index = store.currentTab.coerceIn(0, tabs.lastIndex)
        dropBlockedTabs()
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        buildLayout()
        secureWindow()
        show()
        if (entrance.locked) lock()
        if (savedInstanceState == null) openFrom(intent)
        downloads.listener = { if (downloadsOpen && !downloads.refresh()) downloadSheet() }
        refreshAdListsIfDue()
    }

    /** Filter lists are a few MB, so they refresh by themselves only on unmetered networks. */
    private fun refreshAdListsIfDue() {
        if (isPrivate || !adBlocker.enabled) return
        if (System.currentTimeMillis() - meter.long("adblock_updated") < 7 * 24 * 3600_000L) return
        if ((getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered) return
        updateAdBlocker(false)
    }

    internal fun updateAdBlocker(announce: Boolean) {
        if (announce) toast("Updating filter lists…")
        adBlocker.update { ok ->
            if (ok) meter.setLong("adblock_updated", System.currentTimeMillis())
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
        if (lockPage != null) {
            val needed = lockRequired
            closeLock()
            if (needed) goMain()
        }
        hideSheet()
        hideSearch()
        hideSite()
        settle(false)
        if (tab.url.isNotEmpty()) newTab()
        load(data.toString())
    }

    // region layout

    private fun buildLayout() {
        root = FrameLayout(this)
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
        scrim.setOnClickListener { hideSheet(); hideSite(); settle(false) }
        root.addView(scrim)

        menu = ScrollView(this)
        menu.background = rounded(color(R.color.page), 24)
        menu.visibility = View.INVISIBLE
        root.addView(menu, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { setMargins(dp(4), dp(4), dp(4), trayHeight + dp(136)) })

        dock = column()
        bar = row()
        bar.background = rounded(color(R.color.cap), 28)
        bar.elevation = dp(6).toFloat()
        bar.setPadding(dp(6), dp(6), dp(6), dp(6))
        slots.clear()
        repeat(4) { i ->
            val view = glyph(R.drawable.ic_plus, color(R.color.capink))
            view.setPadding(dp(11), dp(11), dp(11), dp(11))
            view.isClickable = true
            view.isFocusable = true
            view.background = RippleDrawable(ColorStateList.valueOf(color(R.color.line)), null, rounded(-1, 22))
            liftable(view, { run(slotId(i)) }, { x, y -> lift(i, x, y) }, { x, y -> drag(x, y) }, { drop(it) })
            slots += view
        }
        pull = PullButton(this, this)
        pull.background = rounded((color(R.color.slate) and 0x00FFFFFF) or 0x2E000000, 20)
        handle = View(this)
        handle.background = rounded(Entrance.COLORS[entrance.color], 3)
        pull.add(handle, dp(30), dp(3))
        val label = text("Search or type URL", 11f, color(R.color.capink), true)
        label.maxLines = 1
        label.ellipsize = android.text.TextUtils.TruncateAt.END
        label.setPadding(dp(8), dp(3), dp(8), 0)
        pullLabel = label
        pull.add(label, -2, -2)
        pull.setOnClickListener { if (open > 0f) settle(false) else openSearch() }
        bar.add(slots[0], dp(46), dp(44))
        bar.add(slots[1], dp(46), dp(44))
        bar.add(pull, 0, dp(44), 1f, 0)
        bar.add(slots[2], dp(46), dp(44))
        bar.add(slots[3], dp(46), dp(44))
        quick = row()
        quick.background = rounded(color(R.color.page), 22)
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

        leftNames = column()
        rightNames = column()
        listOf(leftNames to Gravity.START, rightNames to Gravity.END).forEach { (names, side) ->
            names.gravity = side
            names.alpha = 0f
            val width = resources.displayMetrics.widthPixels / 2 - dp(8)
            root.addView(names, FrameLayout.LayoutParams(width, -2, Gravity.BOTTOM or side).apply { setMargins(dp(6), 0, dp(6), dp(72)) })
        }

        sheet = SwipeScroll(this, 1) { hideSheet() }
        sheet.background = rounded(color(R.color.page), 24)
        sheet.visibility = View.GONE
        sheet.elevation = dp(8).toFloat()
        root.addView(sheet, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(4), dp(40), dp(4), dp(4)) })

        site = SwipeScroll(this, -1) { hideSite() }
        site.background = rounded(color(R.color.page), 28)
        site.visibility = View.GONE
        site.elevation = dp(8).toFloat()
        root.addView(site, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply { setMargins(dp(4), dp(4), dp(4), dp(72)) })

        searchPage = column()
        searchPage.setBackgroundColor(color(R.color.page))
        searchPage.setPadding(dp(10), dp(10), dp(10), 0)
        searchPage.isClickable = true
        searchPage.visibility = View.GONE
        searchPage.elevation = dp(10).toFloat()
        root.addView(searchPage, FrameLayout.LayoutParams(-1, -1))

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

    // endregion

    // region pull bar

    override fun openness() = open
    override fun travel() = trayHeight.toFloat()

    private val showNames = Runnable { names(true) }

    override fun onPress() {
        ticker.postDelayed(showNames, 120)
    }

    override fun onHold() {
        names(false)
        siteMenu()
    }

    override fun onHoldEnd() = hideSite()

    override fun onDrag(open: Float) {
        ticker.removeCallbacks(showNames)
        names(false)
        if (this.open == 0f) refreshPanels()
        paint(open)
    }

    /** The button travels with the finger, pulling its neighbours a little. */
    override fun onSlide(dx: Float) {
        names(true)
        val move = dp(48) * tanh(dx / dp(80))
        pull.animate().cancel()
        pull.translationX = move
        slots.forEachIndexed { i, view ->
            val near = if (move < 0) i < 2 else i > 1
            view.translationX = if (near) move * (if (i == 1 || i == 2) 0.35f else 0.18f) else 0f
        }
        leftNames.alpha = if (dx > dp(24)) 1f else 0.7f
        rightNames.alpha = if (dx < -dp(24)) 1f else 0.7f
    }

    override fun onEnd() {
        ticker.removeCallbacks(showNames)
        names(false)
        (slots + pull).forEach {
            it.animate().translationX(0f).setInterpolator(OvershootInterpolator(2.2f)).setDuration(500).start()
        }
    }

    override fun onRelease(open: Boolean) {
        closeDoor()
        settle(open)
    }

    override fun onFar(y: Float) {
        if (isPrivate) return
        val half = resources.displayMetrics.heightPixels / 2f
        val progress = ((half * 1.3f - y) / (half * 0.3f)).coerceIn(0f, 1f)
        if (door == null && progress == 0f) return
        val view = door ?: column().also {
            it.gravity = Gravity.CENTER
            it.background = rounded((color(R.color.page) and 0x00FFFFFF) or 0xF2000000.toInt(), 28)
            it.elevation = dp(16).toFloat()
            it.add(glyph(R.drawable.ic_win, color(R.color.tint)), dp(56), dp(56))
            doorText = text("", 17f, bold = true)
            it.add(doorText, -2, -2, 0f, 12)
            root.addView(it, FrameLayout.LayoutParams(-1, resources.displayMetrics.heightPixels / 3).apply { setMargins(dp(12), dp(12), dp(12), 0) })
            door = it
        }
        val now = y < half
        if (now && !armed) view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        armed = now
        doorText.text = if (now) "Release for a new entrance" else "Keep pulling"
        view.alpha = progress
        val scale = if (now) 1f else 0.8f + 0.15f * progress
        view.animate().scaleX(scale).scaleY(scale).setInterpolator(OvershootInterpolator(2.5f)).setDuration(220).start()
    }

    private fun closeDoor() {
        door?.let { root.removeView(it) }
        door = null
        armed = false
    }

    override fun onEnter(): Boolean {
        val enter = armed
        closeDoor()
        if (!enter) return false
        settle(false)
        newEntrance()
        return true
    }

    override fun onSwitch(direction: Int) {
        val target = index + direction
        if (target in tabs.indices) switchTo(target, direction)
    }

    /** Faint names of the neighbouring tabs on both sides. */
    private fun names(show: Boolean) {
        if (!show) {
            leftNames.animate().alpha(0f).setDuration(200).start()
            rightNames.animate().alpha(0f).setDuration(200).start()
            return
        }
        if (leftNames.alpha > 0f || rightNames.alpha > 0f) return
        fun fill(box: LinearLayout, list: List<Tab>, label: (String) -> String) {
            box.removeAllViews()
            list.take(3).reversed().forEach { t ->
                val chip = text(label(t.title.ifEmpty { "New tab" }), 12f)
                chip.background = rounded(color(R.color.surface), 14)
                chip.setPadding(dp(12), dp(8), dp(12), dp(8))
                chip.maxLines = 1
                chip.ellipsize = android.text.TextUtils.TruncateAt.END
                box.add(chip, -2, -2, 0f, 2)
            }
        }
        fill(leftNames, tabs.subList(0, index).reversed()) { "‹ $it" }
        fill(rightNames, tabs.subList(index + 1, tabs.size)) { "$it ›" }
        leftNames.animate().alpha(0.85f).setDuration(220).start()
        rightNames.animate().alpha(0.85f).setDuration(220).start()
    }

    // endregion

    // region lift and move a bar button

    private var lifted = -1
    private var fly: ImageView? = null
    private var shelf: GridLayout? = null
    private var target: View? = null

    private fun lift(slot: Int, x: Float, y: Float) {
        if (open > 0f) return
        lifted = slot
        slots[slot].visibility = View.INVISIBLE
        val used = slots.indices.map { slotId(it) }
        val grid = GridLayout(this)
        grid.columnCount = 4
        grid.background = rounded(color(R.color.page), 26)
        grid.elevation = dp(8).toFloat()
        grid.setPadding(dp(6), dp(6), dp(6), dp(6))
        val width = (resources.displayMetrics.widthPixels - dp(20)) / 4
        actions.filter { it.id !in used }.forEach { a ->
            val item = cell(a.icon, a.label) {}
            item.tag = a.id
            grid.addView(item, GridLayout.LayoutParams().apply { this.width = width; height = dp(58) })
        }
        root.addView(grid, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(4), 0, dp(4), dp(72)) })
        grid.alpha = 0f
        grid.translationY = dp(20).toFloat()
        grid.animate().alpha(1f).translationY(0f).setDuration(280).setInterpolator(soft).start()
        shelf = grid
        val ball = glyph(action(slotId(slot)).icon, color(R.color.ink))
        ball.background = rounded(color(R.color.page), 28, color(R.color.brand))
        ball.setPadding(dp(16), dp(16), dp(16), dp(16))
        ball.elevation = dp(14).toFloat()
        root.addView(ball, FrameLayout.LayoutParams(dp(56), dp(56)))
        ball.scaleX = 0.6f
        ball.scaleY = 0.6f
        ball.animate().scaleX(1f).scaleY(1f).setInterpolator(OvershootInterpolator(3f)).setDuration(280).start()
        fly = ball
        drag(x, y)
    }

    private fun over(view: View, x: Float, y: Float): Boolean {
        val at = IntArray(2)
        view.getLocationOnScreen(at)
        return x >= at[0] && x <= at[0] + view.width && y >= at[1] - dp(8) && y <= at[1] + view.height + dp(8)
    }

    private fun drag(x: Float, y: Float) {
        val ball = fly ?: return
        val at = IntArray(2)
        root.getLocationOnScreen(at)
        ball.x = x - at[0] - dp(28)
        ball.y = y - at[1] - dp(64)
        val grid = shelf ?: return
        val places = slots.filterIndexed { i, _ -> i != lifted } + (0 until grid.childCount).map { grid.getChildAt(it) }
        target = places.firstOrNull { over(it, x, y) }
        places.forEach {
            val scale = if (it === target) 1.22f else 1f
            it.animate().scaleX(scale).scaleY(scale).setDuration(140).start()
        }
    }

    private fun drop(keep: Boolean) {
        if (lifted < 0) return
        val hit = target
        if (keep && hit != null) {
            val other = slots.indexOfFirst { it === hit }
            if (other >= 0) {
                val moved = slotId(lifted)
                store.setButton("bar$lifted", slotId(other))
                store.setButton("bar$other", moved)
            } else store.setButton("bar$lifted", hit.tag as String)
        }
        slots.forEach { it.visibility = View.VISIBLE; it.scaleX = 1f; it.scaleY = 1f }
        fly?.let { root.removeView(it) }
        shelf?.let { root.removeView(it) }
        fly = null
        shelf = null
        target = null
        lifted = -1
        updateBar()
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
        // Menu from the top: one home for each feature
        class Item(val icon: Int, val label: String, val run: () -> Unit)
        val page = mutableListOf(
            Item(R.drawable.ic_lang, "Translate") { translate() },
            Item(R.drawable.ic_desk, if (tab.desktop) "Mobile site" else "Desktop site") { toggleDesktop() },
            Item(R.drawable.ic_save, "Save page") { saveOffline() }
        )
        if (store.flag("reader", true)) page.add(1, Item(R.drawable.ic_read, "Reader") { script(ReaderMode.SCRIPT) })
        if (store.flag("highlighter", false)) page += Item(R.drawable.ic_marks, "Highlight") { script(PageScripts.HIGHLIGHTER) }
        if (store.flag("dark", false)) page += Item(R.drawable.ic_moon, "Dark page") { script(PageScripts.DARK_PAGES) }
        val saved = mutableListOf(
            Item(R.drawable.ic_marks, "Bookmarks") { linkSheet("Bookmarks", "bookmarks") },
            Item(R.drawable.ic_clock, "History") { linkSheet("History", "history") },
            Item(R.drawable.ic_book, "Library") { librarySheet() }
        )
        if (slots.indices.none { slotId(it) == "downloads" }) saved += Item(R.drawable.ic_down, "Downloads") { downloadSheet() }
        val browser = mutableListOf<Item>()
        if (!isPrivate) browser += Item(R.drawable.ic_mask, "Private") { openPrivate() }
        browser += Item(R.drawable.ic_addon, "Add-ons") { addOnSheet() }
        browser += Item(R.drawable.ic_data, "Data") { dataSheet() }
        if (!isPrivate) browser += Item(R.drawable.ic_gear, "Settings") { settingsSheet() }
        if (!isPrivate) browser += Item(R.drawable.ic_win, "Entrances") { entranceSheet() }
        val tools = mutableListOf<Item>()
        tools += Item(R.drawable.ic_pdf, "Save as PDF") { saveAsPdf() }
        tools += Item(R.drawable.ic_shot, "Screenshot") { takeScreenshot() }
        tools += Item(R.drawable.ic_speak, "Read aloud") { toggleReadAloud() }
        tools += Item(R.drawable.ic_mic, "Voice search") { voiceSearch() }
        if (!isPrivate && !entrance.temporary) tools += Item(R.drawable.ic_note, "Quick notes") { notesSheet() }
        if (!isPrivate && !entrance.temporary) tools += Item(R.drawable.ic_time, "Time Machine") { timeMachineSheet() }
        if (!isPrivate && !entrance.temporary) tools += Item(R.drawable.ic_focus, "Focus mode") { focusSheet() }
        tools += Item(R.drawable.ic_pinhome, "Add to Home") { addToHome() }

        val width = (resources.displayMetrics.widthPixels - dp(40)) / 4
        val list = column()
        list.setPadding(dp(4), dp(4), dp(4), dp(4))
        val groups = mutableListOf("This page" to page, "Saved" to saved, "Browser" to browser)
        if (tools.isNotEmpty()) groups += "Tools" to tools
        groups.forEach { (title, items) ->
            val group = card(title)
            val grid = GridLayout(this)
            grid.columnCount = 4
            items.forEach { item ->
                val view = cell(item.icon, item.label) { settle(false); item.run() }
                grid.addView(view, GridLayout.LayoutParams().apply { this.width = width; height = dp(62) })
            }
            group.add(grid)
            list.add(group, margin = 3)
        }
        menu.removeAllViews()
        menu.addView(list)

        // Tabs under the bar
        val strip = row()
        tabs.forEachIndexed { i, t ->
            val card = button(t.title.ifEmpty { "New tab" }) {
                settle(false)
                if (i != index) switchTo(i, if (i > index) 1 else -1)
            }
            card.gravity = Gravity.TOP or Gravity.START
            card.maxLines = 4
            if (i == index) card.background = rounded(color(R.color.page), 20, Entrance.COLORS[entrance.color])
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
        if (!Entrances.supported()) {
            // Older WebView: fall back to the separate private window.
            if (Build.VERSION.SDK_INT >= 28) {
                expectingExternal = true
                startActivity(Intent(this, PrivateActivity::class.java))
            } else needNewerWebView()
            return
        }
        if (entrance.temporary) return toast("This entrance is already private")
        switchEntrance(entrances.add("Private", Entrance.TEMPORARY))
        burst()
        toast("Private entrance")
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

    private fun isSaved(url: String) = url.startsWith(Uri.fromFile(libraryDir()).toString().trimEnd('/') + "/")

    /** Saved pages may read their own file but never run scripts. */
    private fun prepare(web: WebView, url: String) {
        val saved = isSaved(url)
        web.settings.allowFileAccess = saved
        web.settings.javaScriptEnabled = !saved && store.flag("js", true)
        val images = store.flag("images", true)
        web.settings.loadsImagesAutomatically = images
        web.settings.blockNetworkImage = !images
        web.settings.mediaPlaybackRequiresUserGesture = !store.flag("autoplay", false)
        web.settings.javaScriptCanOpenWindowsAutomatically = !store.flag("popups", true)
        web.settings.textZoom = store.number("zoom", 100)
        cookies().setAcceptThirdPartyCookies(web, entrance.kind != Entrance.IDENTITY && !store.flag("block3p", true))
    }

    internal fun applySettings() {
        tabs.forEach { t -> t.web?.let { prepare(it, t.url) } }
    }

    /** Reloads open web pages so a change such as Load images takes effect. */
    internal fun reloadPages() {
        tabs.forEach { t ->
            if (t.url.isNotEmpty() && !isSaved(t.url)) t.web?.reload()
        }
    }

    internal fun show() {
        stopReadAloud()
        tabs.forEach { it.web?.visibility = View.GONE }
        if (tab.url.isEmpty() && tab.web == null) {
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
        pullLabel?.text = when {
            tab.url.isEmpty() -> "Search or type URL"
            isSaved(tab.url) -> tab.title
            else -> Uri.parse(tab.url).host?.removePrefix("www.") ?: tab.title
        }
        slots.forEachIndexed { i, view ->
            val action = action(slotId(i))
            val stop = action.id == "reload" && tab.loading
            view.setImageResource(if (stop) R.drawable.ic_close else action.icon)
            view.contentDescription = if (stop) "Stop" else action.label
            view.alpha = when (action.id) {
                "back", "reload" -> if (tab.url.isNotEmpty()) 1f else 0.3f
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

    private fun today() = meter.dataFor(day())

    private fun countData() {
        val now = traffic()
        if (now > lastBytes) meter.setData(day(), today() + (now - lastBytes))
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

    private class Action(val id: String, val icon: Int, val label: String, val run: () -> Unit)

    private val actions by lazy {
        listOf(
            Action("back", R.drawable.ic_back, "Back") { tab.web?.let { if (it.canGoBack()) it.goBack() else goHome() }; Unit },
            Action("forward", R.drawable.ic_fwd, "Forward") { goForward() },
            Action("downloads", R.drawable.ic_down, "Downloads") { downloadSheet() },
            Action("data", R.drawable.ic_data, "Data used") { dataSheet() },
            Action("newtab", R.drawable.ic_plus, "New tab") { newTab() },
            Action("closetab", R.drawable.ic_close, "Close tab") { closeTab() },
            Action("reload", R.drawable.ic_reload, "Reload") {
                tab.web?.let { if (tab.loading) { it.stopLoading(); tab.loading = false } else it.reload() }
                Unit
            },
            Action("home", R.drawable.ic_home, "Home") { goHome() },
            Action("bookmark", R.drawable.ic_star, "Bookmark") { toggleBookmark() },
            Action("bookmarks", R.drawable.ic_marks, "Bookmarks") { linkSheet("Bookmarks", "bookmarks") },
            Action("history", R.drawable.ic_clock, "History") { linkSheet("History", "history") },
            Action("share", R.drawable.ic_share, "Share") { share() },
            Action("find", R.drawable.ic_find, "Find") { findSheet() },
            Action("library", R.drawable.ic_book, "Library") { librarySheet() },
            Action("save", R.drawable.ic_save, "Save page") { saveOffline() },
            Action("translate", R.drawable.ic_lang, "Translate") { translate() },
            Action("desktop", R.drawable.ic_desk, "Desktop site") { toggleDesktop() }
        )
    }

    private fun action(id: String) = actions.firstOrNull { it.id == id } ?: actions[0]

    private fun slotId(i: Int) = store.button("bar$i", SIDE_DEFAULTS[i])

    private fun run(id: String) {
        settle(false)
        action(id).run()
        updateBar()
    }

    /** Long-press a quick button to pick what it does. */
    private fun choose(key: String, fallback: String) {
        val current = actions.indexOfFirst { it.id == store.button(key, fallback) }
        AlertDialog.Builder(this)
            .setTitle("Change this button")
            .setSingleChoiceItems(actions.map { it.label }.toTypedArray(), current) { dialog, which ->
                store.setButton(key, actions[which].id)
                refreshQuick()
                dialog.dismiss()
            }
            .show()
    }

    /** The six buttons that appear above the bar when it is pulled up. */
    private fun refreshQuick() {
        quick.removeAllViews()
        QUICK_DEFAULTS.forEachIndexed { i, fallback ->
            val action = action(store.button("quick$i", fallback))
            val view = cell(action.icon, action.label) { run(action.id) }
            view.setOnLongClickListener { choose("quick$i", fallback); true }
            quick.add(view, 0, -1, 1f, 1)
        }
    }

    // endregion

    // region entrances

    /** Rebuilds the activity for a new app-wide theme without dropping the open tabs. */
    internal fun recreateWithTabs() {
        store.save("tabs", tabs.map { Link(it.title, it.url) })
        store.currentTab = index
        pendingTabs = true
        hideSheet()
        recreate()
    }

    internal fun currentEntrance() = entrance

    internal fun toggleReadAloud() {
        val reader = readAloud ?: ReadAloud(this).also { readAloud = it }
        reader.toggle()
    }

    internal fun stopReadAloud() {
        readAloud?.stop()
    }

    private fun shutdownReadAloud() {
        readAloud?.shutdown()
        readAloud = null
    }

    internal fun cookies(): CookieManager =
        entrance.profile?.let { ProfileStore.getInstance().getOrCreateProfile(it).cookieManager } ?: CookieManager.getInstance()

    internal fun webStorage(): WebStorage =
        entrance.profile?.let { ProfileStore.getInstance().getOrCreateProfile(it).webStorage } ?: WebStorage.getInstance()

    internal fun clearCache() {
        val web = WebView(this)
        entrance.profile?.let { WebViewCompat.setProfile(web, it) }
        web.clearCache(true)
        web.destroy()
    }

    /** An identity entrance hides the phone model and that this is a WebView. */
    private fun userAgent(): String {
        val normal = WebSettings.getDefaultUserAgent(this)
        if (entrance.kind != Entrance.IDENTITY) return normal
        val version = Regex("Chrome/(\\d+)").find(normal)?.groupValues?.get(1) ?: return normal
        return "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$version.0.0.0 Mobile Safari/537.36"
    }

    private fun desktopDefault() = store.flag("desktop_default", false)

    private fun desktopUserAgent(mobile: String) =
        mobile.replace(Regex("\\(Linux; Android[^)]*\\)"), "(X11; Linux x86_64)").replace("Mobile ", "")

    private fun applyUserAgent(web: WebView, t: Tab) {
        val mobile = userAgent()
        web.settings.userAgentString = if (t.desktop) desktopUserAgent(mobile) else mobile
    }

    /** Applies the entrance default to tabs the user has not switched by hand. */
    internal fun applyDesktopDefault() {
        val desktop = desktopDefault()
        tabs.forEach { t ->
            if (!t.desktopChosen && t.desktop != desktop) {
                t.desktop = desktop
                t.web?.let { web ->
                    applyUserAgent(web, t)
                    if (t.url.isNotEmpty() && !isSaved(t.url)) web.reload()
                }
            }
        }
        updateBar()
    }

    private fun secureWindow() {
        if (isPrivate) return
        if (entrance.temporary || entrance.locked) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    private fun closeTabs() {
        exitFullScreen()
        fileCallback?.onReceiveValue(null)
        fileCallback = null
        tabs.forEach { destroy(it) }
        tabs.clear()
    }

    /** Saves this entrance's tabs, then loads the other one. A temporary one is erased on the way out. */
    private fun switchEntrance(target: Entrance) {
        val old = entrance
        val clearOld = !isPrivate && !old.temporary && store.flag("clear_exit", false)
        hideSheet()
        hideSearch()
        hideSite()
        settle(false)
        if (clearOld) {
            store.save("tabs", emptyList())
            store.currentTab = 0
        } else {
            store.save("tabs", tabs.map { Link(it.title, it.url) })
            store.currentTab = index
        }
        cookies().flush()
        closeTabs()
        if (clearOld) clearExitData(store, old)
        entrance = target
        entrances.currentId = target.id
        if (old.temporary && old.id != target.id) entrances.remove(old)
        loadEntrance()
    }

    /** Back to Main, behind its own lock if it has one. */
    private fun goMain() {
        switchEntrance(entrances.list.first())
        if (entrance.locked) lock()
    }

    private fun loadEntrance() {
        stopReadAloud()
        store = Store(this, isPrivate, entrance.prefsName)
        permissions = SitePermissions(this, store)
        upgraded = ""
        store.links("tabs").forEach { tabs += Tab(it.title, it.url, desktopDefault()) }
        if (tabs.isEmpty()) tabs += Tab(desktop = desktopDefault())
        index = store.currentTab.coerceIn(0, tabs.lastIndex)
        dropBlockedTabs()
        secureWindow()
        accent()
        show()
    }

    private fun accent() {
        handle.background = rounded(Entrance.COLORS[entrance.color], 3)
    }

    /** The new entrance springs out of the bar. */
    private fun burst() {
        pageHost.translationY = dp(80).toFloat()
        pageHost.scaleX = 0.82f
        pageHost.scaleY = 0.82f
        pageHost.alpha = 0f
        pageHost.animate().translationY(0f).scaleX(1f).scaleY(1f).alpha(1f)
            .setInterpolator(OvershootInterpolator(1.8f)).setDuration(620).start()
        bar.translationY = dp(14).toFloat()
        bar.animate().translationY(0f).setInterpolator(OvershootInterpolator(3f)).setDuration(620).start()
    }

    internal fun newEntrance() {
        if (!Entrances.supported()) return needNewerWebView()
        val made = entrances.add(entrances.nextName())
        switchEntrance(made)
        burst()
        editEntrance(made, true)
    }

    internal fun openEntrance(target: Entrance) {
        if (target.id == entrance.id) return hideSheet()
        unlocked(target) {
            switchEntrance(target)
            burst()
        }
    }

    /** Name, colour, type or lock changed. Pages must reload when the type did. */
    internal fun entranceChanged(e: Entrance, reload: Boolean) {
        if (e.id != entrance.id) return
        secureWindow()
        accent()
        if (reload) {
            tabs.forEach { destroy(it) }
            show()
        } else if (tab.url.isEmpty()) drawHome()
    }

    internal fun eraseEntrance(e: Entrance) {
        if (e.id == entrance.id) {
            closeTabs()
            entrances.erase(e)
            loadEntrance()
        } else entrances.erase(e)
        toast("All data erased")
    }

    internal fun deleteEntrance(e: Entrance) {
        if (e.main) return
        val here = e.id == entrance.id
        if (here) {
            closeTabs()
            entrances.remove(e)
            hideSheet()
            entrance = entrances.list.first()
            loadEntrance()
            if (entrance.locked) lock()
        } else {
            entrances.remove(e)
            entranceSheet()
        }
        if (tab.url.isEmpty()) drawHome()
        toast("Entrance deleted")
    }

    // endregion

    // region PIN lock

    private fun closeLock() {
        lockPage?.let { root.removeView(it) }
        lockPage = null
        lockRequired = false
        afterUnlock = null
        tabs.forEach { it.web?.onResume() }
    }

    /** Defers an action until the current entrance is unlocked again (for example after a file picker). */
    internal fun whenUnlockedHere(action: () -> Unit) {
        if (lockRequired) afterUnlock = action else action()
    }

    private fun showLock(title: String, cancel: String, onCancel: () -> Unit, onEntry: (String) -> Boolean) {
        lockPage?.let { root.removeView(it) }
        hideSearch()
        val pad = PinPad(this, title, cancel, onCancel, onEntry)
        root.addView(pad, FrameLayout.LayoutParams(-1, -1))
        lockPage = pad
    }

    /** Covers the current entrance until its PIN is typed; the only other way out is Main. */
    private fun lock() {
        stopReadAloud()
        hideSheet()
        hideSite()
        settle(false)
        tabs.forEach { it.web?.onPause() }
        val main = entrances.list.first()
        val label = if (entrance.main) "Close Browsier" else "Go to ${main.name}"
        showLock("${entrance.name} is locked", label, {
            if (entrance.main) moveTaskToBack(true) else {
                closeLock()
                goMain()
            }
        }) { pin ->
            val right = entrance.opens(pin)
            if (right) {
                val pending = afterUnlock
                closeLock()
                pending?.invoke()
            }
            right
        }
        lockRequired = true
    }

    /** Runs the action straight away, or after the right PIN for that entrance. */
    internal fun unlocked(e: Entrance, action: () -> Unit) {
        if (!e.locked || e.id == entrance.id) return action()
        askPin(e, action)
    }

    internal fun askPin(e: Entrance, action: () -> Unit) {
        showLock("Enter the PIN for ${e.name}", "Cancel", { closeLock() }) { pin ->
            val right = e.opens(pin)
            if (right) {
                closeLock()
                action()
            }
            right
        }
    }

    internal fun choosePin(done: (String) -> Unit) {
        showLock("Choose a 4 digit PIN", "Cancel", { closeLock() }) { first ->
            showLock("Enter it again", "Cancel", { closeLock() }) { second ->
                closeLock()
                if (first == second) done(first) else toast("PINs did not match")
                true
            }
            true
        }
    }

    /** Clears data for entrances that asked to be cleaned when the browser closes. */
    private fun clearExitAtStartup() {
        entrances.list.forEach { e ->
            if (e.temporary) return@forEach
            val saved = Store(applicationContext, false, e.prefsName)
            if (saved.flag("clear_exit", false)) clearExitData(saved, e)
        }
    }

    /** Only browsing data: bookmarks, notes, tab sets, settings and offline files stay. */
    private fun clearExitData(s: Store, e: Entrance) {
        s.save("history", emptyList())
        s.save("closed_tabs", emptyList())
        s.save("tabs", emptyList())
        s.currentTab = 0
        val profileName = e.profile
        if (profileName == null) {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            WebStorage.getInstance().deleteAllData()
            WebView(this).apply { clearCache(true); destroy() }
        } else if (Entrances.supported()) {
            val data = ProfileStore.getInstance().getOrCreateProfile(profileName)
            data.cookieManager.removeAllCookies(null)
            data.cookieManager.flush()
            data.webStorage.deleteAllData()
            WebView(this).apply { WebViewCompat.setProfile(this, profileName); clearCache(true); destroy() }
        }
    }

    private fun clearExitNow() {
        hideSheet()
        hideSearch()
        hideSite()
        settle(false)
        clearExitData(store, entrance)
        closeTabs()
        tabs += Tab(desktop = desktopDefault())
        index = 0
        show()
    }

    override fun onStop() {
        super.onStop()
        stopReadAloud()
        if (!isChangingConfigurations && !pendingTabs && !isPrivate) {
            if (expectingExternal) {
                expectingExternal = false
            } else if (!entrance.temporary && store.flag("clear_exit", false)) {
                clearExitNow()
            }
        }
        if (!isChangingConfigurations && entrance.locked) lock()
    }

    // endregion

    private fun switchTo(target: Int, direction: Int) {
        index = target
        show()
        pageHost.translationX = direction * pageHost.width.toFloat()
        pageHost.animate().translationX(0f).setInterpolator(OvershootInterpolator(0.8f)).setDuration(420).start()
        toast("Tab ${index + 1} of ${tabs.size}")
    }

    /** Tabs with a real page, for saving a tab set. */
    internal fun tabsToSave(): List<Link> =
        tabs.filter { it.url.isNotEmpty() }.map { Link(it.title.ifEmpty { it.url }, it.url) }

    /** Removes a recently closed entry, then opens it in the blank tab or a new one. */
    internal fun reopenClosedTab(link: Link) {
        val list = store.links("closed_tabs").filter { it.url != link.url }
        store.save("closed_tabs", list)
        hideSheet()
        if (tab.url.isEmpty() && tab.web == null) {
            load(link.url)
        } else {
            tabs += Tab(link.title, link.url, desktopDefault())
            index = tabs.lastIndex
            show()
        }
    }

    /** Replaces all open tabs with a saved tab set. */
    internal fun restoreTabSet(links: List<Link>) {
        closeTabs()
        links.forEach { tabs += Tab(it.title, it.url, desktopDefault()) }
        if (tabs.isEmpty()) tabs += Tab(desktop = desktopDefault())
        index = 0
        dropBlockedTabs()
        store.save("tabs", tabs.map { Link(it.title, it.url) })
        store.currentTab = 0
        hideSheet()
        show()
    }

    /** Removes open tabs whose address is blocked by an active Focus mode. */
    internal fun dropBlockedTabs() {
        if (!focusActive()) return
        val blocked = tabs.filter { it.url.isNotEmpty() && focusBlockedUrl(it.url) }
        if (blocked.isEmpty()) return
        val current = tab
        val kept = tabs.filter { it !in blocked }
        blocked.forEach { destroy(it) }
        tabs.clear()
        tabs.addAll(kept)
        if (tabs.isEmpty()) tabs += Tab(desktop = desktopDefault())
        val at = tabs.indexOf(current)
        index = if (at >= 0) at else 0
        store.save("tabs", tabs.map { Link(it.title, it.url) })
        store.currentTab = index
    }

    private fun newTab() {
        tabs += Tab(desktop = desktopDefault())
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
        rememberClosed(tab.title, tab.url)
        destroy(tab)
        tabs.removeAt(index)
        if (tabs.isEmpty()) tabs += Tab(desktop = desktopDefault())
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
        if (focusBlockedUrl(url)) return toast("Blocked by Focus mode")
        stopReadAloud()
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
        entrance.profile?.let { WebViewCompat.setProfile(web, it) }
        applyUserAgent(web, t)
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
            setSupportMultipleWindows(true)
        }
        web.importantForAutofill =
            if (isPrivate) View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS else View.IMPORTANT_FOR_AUTOFILL_YES
        web.settings.setGeolocationEnabled(true)
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                if ((uri.scheme == "http" || uri.scheme == "https") && focusBlockedUrl(uri.toString())) {
                    toast("Blocked by Focus mode")
                    return true
                }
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
                handleAppLink(uri, request.hasGesture())
                return true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (request.isForMainFrame || !adBlocker.shouldBlock(request.url.toString(), t.url)) return null
                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (t === tabs.getOrNull(index)) stopReadAloud()
                if (url == "about:blank") {
                    t.url = ""
                    t.title = ""
                    t.loading = false
                    if (t === tabs.getOrNull(index)) updateBar()
                    return
                }
                if (focusBlockedUrl(url)) {
                    view.stopLoading()
                    t.url = ""
                    t.title = ""
                    t.loading = false
                    view.loadUrl("about:blank")
                    if (t === tabs.getOrNull(index)) {
                        toast("Blocked by Focus mode")
                        view.post { if (t === tabs.getOrNull(index) && t.url.isEmpty()) goHome() }
                    }
                    return
                }
                t.url = url
                t.loading = true
                prepare(view, url)
                if (t === tabs.getOrNull(index)) updateBar()
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (url == "about:blank") {
                    t.loading = false
                    return
                }
                if (focusBlockedUrl(url)) {
                    t.loading = false
                    return
                }
                t.url = url
                t.loading = false
                if (!isSaved(url)) {
                    t.title = view.title ?: url
                    if (!entrance.temporary && (url.startsWith("http://") || url.startsWith("https://"))) {
                        store.addHistory(Link(t.title, url))
                    }
                    if (store.flag("cookies", false)) view.evaluateJavascript(PageScripts.COOKIE_REJECT, null)
                }
                if (t === tabs.getOrNull(index)) updateBar()
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                if (store.flag("popups", true) && !isUserGesture) {
                    toast("Pop-up blocked")
                    return false
                }
                val popup = Tab(desktop = desktopDefault())
                val popupWeb = createWeb(popup)
                prepare(popupWeb, "")
                tabs += popup
                index = tabs.lastIndex
                show()
                val transport = resultMsg.obj as WebView.WebViewTransport
                transport.webView = popupWeb
                resultMsg.sendToTarget()
                return true
            }

            override fun onCloseWindow(window: WebView) {
                val at = tabs.indexOfFirst { it.web === window }
                if (at < 0) return
                val closingCurrent = at == index
                destroy(tabs[at])
                tabs.removeAt(at)
                if (tabs.isEmpty()) tabs += Tab(desktop = desktopDefault())
                if (at < index) index--
                index = index.coerceIn(0, tabs.lastIndex)
                if (closingCurrent) show() else updateBar()
            }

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
                    expectingExternal = true
                    startActivityForResult(params.createIntent(), FILE_REQUEST)
                    true
                } catch (e: ActivityNotFoundException) {
                    expectingExternal = false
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
            downloads.start(url, userAgent, cookies().getCookie(url), disposition, mime)
        }
        t.web = web
        pageHost.addView(web, FrameLayout.LayoutParams(-1, -1))
        return web
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        this.permissions.result(requestCode, grantResults)
        if (requestCode == SCREENSHOT_PERMISSION_REQUEST) {
            screenshotPermissionResult(grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED)
        }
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
        when (requestCode) {
            FILE_REQUEST -> {
                fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data))
                fileCallback = null
            }
            EXPORT_BACKUP_REQUEST -> finishBackupExport(if (resultCode == RESULT_OK) data?.data else null)
            IMPORT_BACKUP_REQUEST -> finishBackupImport(if (resultCode == RESULT_OK) data?.data else null)
            VOICE_REQUEST -> whenUnlockedHere { finishVoiceSearch(resultCode, data) }
        }
    }

    // endregion

    // region home and sheets

    private fun drawHome() {
        val box = column()
        box.setPadding(dp(12), dp(20), dp(12), dp(20))
        box.add(text(if (isPrivate) "Private window" else if (entrance.temporary) "Private" else "Browsier", 26f, bold = true), margin = 4)
        if (isPrivate) {
            box.add(text("History, cookies and tabs from this window are erased when you close it. Sites and your network can still see you. Downloaded files stay.", 13f, color(R.color.mute)), margin = 6)
            box.add(button("Close private window") { finish() }, margin = 6)
        } else {
            if (entrance.temporary) {
                box.add(text("Nothing here is kept. This entrance disappears when you leave it. Downloaded files stay.", 13f, color(R.color.mute)), margin = 6)
                box.add(button("Leave private entrance") { goMain() }, margin = 6)
            }
            if (entrances.list.size > 1) {
                val chip = button("${entrance.name} · Switch") { entranceSheet() }
                chip.compoundDrawablePadding = dp(8)
                val mark = android.graphics.drawable.GradientDrawable()
                mark.shape = android.graphics.drawable.GradientDrawable.OVAL
                mark.setColor(Entrance.COLORS[entrance.color])
                mark.setBounds(0, 0, dp(12), dp(12))
                chip.setCompoundDrawables(mark, null, null, null)
                box.add(chip, -2, -2, 0f, 6)
            }
            val pins = card()
            val line = row()
            line.add(cell(R.drawable.ic_book, "Library") { librarySheet() }, 0, dp(64), 1f)
            line.add(cell(R.drawable.ic_addon, "Add-ons") { addOnSheet() }, 0, dp(64), 1f)
            line.add(cell(R.drawable.ic_data, "Data") { dataSheet() }, 0, dp(64), 1f)
            line.add(cell(R.drawable.ic_win, "Entrances") { entranceSheet() }, 0, dp(64), 1f)
            pins.add(line)
            box.add(pins, margin = 6)
        }
        val group = card("Shortcuts")
        val shorts = store.links("shortcuts", listOf(
            Link("Wikipedia", "https://wikipedia.org"),
            Link("GitHub", "https://github.com")
        ))
        val grid = GridLayout(this)
        grid.columnCount = 4
        val cell = (resources.displayMetrics.widthPixels - dp(60)) / 4
        fun tile(letter: String, name: String, onClick: () -> Unit, onHold: (() -> Unit)? = null) {
            val view = column()
            view.gravity = Gravity.CENTER_HORIZONTAL
            val icon = text(letter, 18f, bold = true)
            icon.gravity = Gravity.CENTER
            icon.background = rounded(color(R.color.page), 16)
            view.add(icon, dp(48), dp(48))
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
        group.add(grid)
        box.add(group, margin = 6)
        home.removeAllViews()
        home.addView(box)
    }

    internal fun isSheetShowing(title: String) = sheetTitle == title && sheet.visibility == View.VISIBLE

    internal fun showSheet(title: String, fill: (LinearLayout) -> Unit) {
        downloadsOpen = false
        settle(false)
        hideSite()
        val keep = if (sheetTitle == title && sheet.visibility == View.VISIBLE) sheet.scrollY else 0
        sheetTitle = title
        val box = column()
        box.setPadding(dp(12), dp(14), dp(12), dp(12))
        box.add(text(title, 18f, bold = true), margin = 4)
        fill(box)
        sheet.removeAllViews()
        sheet.addView(box)
        val wasHidden = sheet.visibility != View.VISIBLE
        sheet.visibility = View.VISIBLE
        sheet.translationY = 0f
        sheet.alpha = 1f
        sheet.post { sheet.scrollTo(0, keep) }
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

    internal fun input(hint: String): EditText = EditText(this).apply {
        this.hint = hint
        setSingleLine()
        setTextColor(color(R.color.ink))
        setHintTextColor(color(R.color.mute))
        background = rounded(color(R.color.surface), 16)
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }

    private fun focus(field: EditText) {
        field.requestFocus()
        field.postDelayed({
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(field, 0)
        }, 120)
    }

    private fun hideKeyboard(view: View) {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(view.windowToken, 0)
    }

    private fun hideSearch() {
        if (searchPage.visibility != View.VISIBLE) return
        hideKeyboard(searchPage)
        searchPage.visibility = View.GONE
        searchPage.removeAllViews()
    }

    /** One tap on the middle button: search, full screen. */
    private fun openSearch() {
        hideSheet()
        hideSite()
        val field = input("Search or type a URL")
        field.imeOptions = EditorInfo.IME_ACTION_GO
        field.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        val current = if (tab.url.startsWith("http")) tab.url else ""
        field.setText(current)
        field.setSelectAllOnFocus(true)
        val results = column()
        fun go(value: String) {
            if (value.isBlank()) return
            hideSearch()
            load(value)
        }
        fun fill() {
            val typed = field.text.toString().trim()
            val query = if (typed == current) "" else typed.lowercase()
            results.removeAllViews()
            if (query.isNotEmpty()) {
                val card = card()
                card.add(line(R.drawable.ic_find, typed, "Search " + store.string("search", "DuckDuckGo")) { go(typed) })
                results.add(card, margin = 4)
            }
            fun section(title: String, icon: Int, links: List<Link>) {
                val hits = links.distinctBy { it.url }
                    .filter { it.title.lowercase().contains(query) || it.url.lowercase().contains(query) }.take(4)
                if (hits.isEmpty()) return
                val card = card(title)
                hits.forEach { link -> card.add(line(icon, link.title, link.url) { go(link.url) }) }
                results.add(card, margin = 4)
            }
            section("Recent", R.drawable.ic_clock, store.links("history"))
            section("Bookmarks", R.drawable.ic_star, store.links("bookmarks"))
            if (query.isEmpty()) section("Shortcuts", R.drawable.ic_home, store.links("shortcuts"))
        }
        field.setOnEditorActionListener { _, _, _ -> go(field.text.toString()); true }
        field.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(s: android.text.Editable) = fill()
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        })
        val top = row()
        fun small(icon: Int, name: String, onClick: () -> Unit) {
            val view = glyph(icon)
            view.setPadding(dp(10), dp(10), dp(10), dp(10))
            view.contentDescription = name
            tappable(view, 0, 22, onClick)
            top.add(view, dp(44), dp(44))
        }
        small(R.drawable.ic_back, "Close search") { hideSearch() }
        top.add(field, 0, -2, 1f)
        small(R.drawable.ic_close, "Clear") { field.setText("") }
        searchPage.removeAllViews()
        searchPage.add(top)
        val scroll = ScrollView(this)
        scroll.addView(results)
        searchPage.add(scroll, -1, 0, 1f)
        fill()
        searchPage.visibility = View.VISIBLE
        searchPage.alpha = 0f
        searchPage.translationY = dp(80).toFloat()
        searchPage.animate().alpha(1f).translationY(0f).setInterpolator(soft).setDuration(300).start()
        focus(field)
    }

    private fun hideSite() {
        if (site.visibility != View.VISIBLE) return
        site.visibility = View.GONE
        site.removeAllViews()
        if (sheet.visibility != View.VISIBLE && open == 0f) scrim.visibility = View.GONE
    }

    /** Hold the middle button: what this site offers. */
    private fun siteMenu() {
        hideSheet()
        val box = column()
        box.setPadding(dp(10), dp(12), dp(10), dp(10))
        val on = tab.url.isNotEmpty()
        val host = if (on) Uri.parse(tab.url).host ?: tab.title else "Home page"
        val title = text(host, 17f, bold = true)
        title.gravity = Gravity.CENTER
        box.add(title, margin = 4)
        fun item(icon: Int, name: String, detail: String = "", run: () -> Unit) =
            box.add(line(icon, name, detail) { hideSite(); run() })
        if (on) {
            val secure = tab.url.startsWith("https://")
            item(R.drawable.ic_lock, if (isSaved(tab.url)) "Saved copy on this phone" else if (secure) "Connection is secure" else "Connection is not secure") {}
            if (tab.url.startsWith("http")) item(R.drawable.ic_data, "Cookies and site data", "Tap to clear for this site") { clearSite(tab.url) }
            item(R.drawable.ic_link, "Copy link") { copyLink() }
            item(R.drawable.ic_share, "Share") { share() }
            item(R.drawable.ic_star, if (isBookmarked()) "Remove bookmark" else "Bookmark") { toggleBookmark() }
            item(R.drawable.ic_desk, if (tab.desktop) "Mobile site" else "Desktop site") { toggleDesktop() }
            item(R.drawable.ic_gear, "Site permissions", "Camera, location, microphone") { permissionSheet() }
        } else {
            item(R.drawable.ic_plus, "Add shortcut") {
                addShortcutSheet(store.links("shortcuts", listOf(Link("Wikipedia", "https://wikipedia.org"), Link("GitHub", "https://github.com"))))
            }
        }
        site.removeAllViews()
        site.addView(box)
        site.visibility = View.VISIBLE
        scrim.animate().cancel()
        scrim.visibility = View.VISIBLE
        scrim.alpha = 0.5f
        site.translationY = -dp(40).toFloat()
        site.alpha = 0f
        site.animate().translationY(0f).alpha(1f).setInterpolator(soft).setDuration(300).start()
    }

    /** Non-web links leave Browsier only after a tap and, by default, after the user agrees. */
    private fun handleAppLink(uri: Uri, hasGesture: Boolean) {
        if (!hasGesture) return
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return
        if (scheme in INTERNAL_SCHEMES) return
        val intent = externalAppIntent(uri) ?: return
        if (store.string("app_links", "ask") == "never") {
            toast("App links are turned off")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Open in another app?")
            .setMessage("This link opens outside Browsier:\n${uri.toString().take(160)}")
            .setPositiveButton("Open") { _, _ -> launchAppIntent(intent) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun externalAppIntent(uri: Uri): Intent? {
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
        if (scheme != "intent") {
            return Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
        }
        return runCatching {
            val intent = Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME)
            intent.component = null
            intent.selector = null
            intent.flags = 0
            intent.addCategory(Intent.CATEGORY_BROWSABLE)
            val dataScheme = intent.data?.scheme?.lowercase(Locale.US)
            if (dataScheme == null || dataScheme in INTERNAL_SCHEMES) null else intent
        }.getOrNull()
    }

    private fun launchAppIntent(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            toast("No app can open this link")
        } catch (e: SecurityException) {
            toast("No app can open this link")
        }
    }

    private fun copyLink() {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Link", tab.url))
        toast("Link copied")
    }

    /** Expires this site's cookies and drops its local storage. */
    private fun clearSite(url: String) {
        val uri = Uri.parse(url)
        val host = uri.host ?: return
        val cookies = cookies()
        val domains = generateSequence(host) { it.substringAfter('.', "").takeIf { rest -> rest.contains('.') } }.toList()
        cookies.getCookie(url)?.split(';')?.forEach { pair ->
            val name = pair.substringBefore('=').trim()
            val gone = "$name=; Max-Age=0; Path=/; Secure"
            cookies.setCookie(url, gone)
            domains.forEach { cookies.setCookie(url, "$gone; Domain=$it") }
        }
        cookies.flush()
        webStorage().deleteOrigin("${uri.scheme}://$host")
        toast("Site data cleared")
    }

    private fun addShortcutSheet(shorts: MutableList<Link>) {
        val name = input("Name")
        val address = input("Web address")
        showSheet("Add shortcut") { box ->
            box.add(name, margin = 4)
            box.add(address, margin = 4)
            box.add(button("Add", color(R.color.brand), color(R.color.on_brand)) {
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
        expectingExternal = true
        runCatching { startActivity(Intent.createChooser(intent, "Share page")) }
            .onFailure { expectingExternal = false; toast("No app can share this page") }
    }

    private fun toggleDesktop() {
        val web = tab.web ?: return toast("Open a page first")
        tab.desktopChosen = true
        tab.desktop = !tab.desktop
        applyUserAgent(web, tab)
        web.reload()
    }

    internal fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val web = tabs[index].web
        when {
            lockPage != null -> if (lockRequired) moveTaskToBack(true) else closeLock()
            fullView != null -> exitFullScreen()
            searchPage.visibility == View.VISIBLE -> hideSearch()
            site.visibility == View.VISIBLE -> hideSite()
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
        expectingExternal = false
        ticker.post(tick)
    }

    override fun onPause() {
        super.onPause()
        ticker.removeCallbacks(tick)
        countData()
        store.save("tabs", tabs.map { Link(it.title, it.url) })
        store.currentTab = index
        cookies().flush()
    }

    override fun onDestroy() {
        shutdownReadAloud()
        stopFocusTicker()
        downloads.listener = null
        tabs.forEach { destroy(it) }
        super.onDestroy()
    }

    private companion object {
        /** True once entrances were tidied in this run of the app. */
        private var started = false
        /** Keeps open tabs across a deliberate activity recreation, even with Keep tabs off. */
        private var pendingTabs = false
        const val FILE_REQUEST = 1
        val SIDE_DEFAULTS = listOf("reload", "back", "downloads", "newtab")
        val QUICK_DEFAULTS = listOf("closetab", "home", "forward", "bookmark", "share", "find")
        val INTERNAL_SCHEMES = setOf("javascript", "file", "content", "data", "about", "blob", "view-source", "chrome")
    }
}
