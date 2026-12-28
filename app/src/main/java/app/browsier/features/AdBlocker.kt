package app.browsier.features

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Fast, thread-safe host-based ad and tracker blocker using only the Android framework.
 *
 * Each filter list is stored, cached, and toggled separately so the app can manage them
 * individually without bundling or copying any third-party list data (and nothing is copied
 * from 1DM or any closed app).
 *
 * Official upstream filter lists downloaded at runtime by [update]:
 * 1. StevenBlack/hosts (MIT License)
 *    https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts
 * 2. EasyList (Dual GPLv3 / CC BY-SA 3.0)
 *    https://easylist.to/easylist/easylist.txt
 * 3. EasyPrivacy (Dual GPLv3 / CC BY-SA 3.0)
 *    https://easylist.to/easylist/easyprivacy.txt
 * 4. Peter Lowe's Ad and tracking server list (free to use with attribution; see policy.php)
 *    https://pgl.yoyo.org/adservers/serverlist.php?hostformat=hosts&showintro=0&mimetype=plaintext
 * 5. HaGeZi Multi PRO (GPL-3.0)
 *    https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@latest/adblock/pro.txt
 * 6. oisd big (GPL-3.0; optional toggle, off by default to avoid overlap/memory with HaGeZi PRO)
 *    https://big.oisd.nl/
 * 7. AdGuard Mobile Ads filter (GPL-3.0)
 *    https://raw.githubusercontent.com/AdguardTeam/FiltersRegistry/master/filters/filter_11_Mobile/filter.txt
 * 8. AdGuard Tracking Protection filter (GPL-3.0)
 *    https://raw.githubusercontent.com/AdguardTeam/FiltersRegistry/master/filters/filter_3_Spyware/filter.txt
 *
 * Required manifest permissions:
 * - <uses-permission android:name="android.permission.INTERNET" /> (already in manifest)
 */
class AdBlocker(context: Context) {

    enum class ListFormat { HOSTS, ADBLOCK }

    data class FilterListInfo(
        val id: String,
        val name: String,
        val url: String,
        val licence: String,
        val format: ListFormat,
        val defaultEnabled: Boolean
    )

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val cacheDir = File(appContext.filesDir, "adblock").apply { mkdirs() }
    private val updating = AtomicBoolean(false)

    val blockedCount = AtomicLong(0L)

    @Volatile
    private var rules: RuleSet = RuleSet(DEFAULT_BLOCKED_HOSTS, emptySet())

    /** Whether ad and tracker blocking is active. Persisted across restarts. */
    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_ENABLED, value).apply()
        }

    init {
        executor.execute { rebuildRulesFromCache() }
    }

    /** Returns metadata for all separate built-in filter list sources. */
    fun availableLists(): List<FilterListInfo> = FILTER_SOURCES

    /** Returns whether an individual filter list is enabled (persisted across restarts). */
    fun isListEnabled(id: String): Boolean {
        val info = FILTER_SOURCES.firstOrNull { it.id == id } ?: return false
        return prefs.getBoolean(listEnabledKey(id), info.defaultEnabled)
    }

    /** Enables or disables one filter list and rebuilds active rules from cache off the main thread. */
    fun setListEnabled(id: String, listEnabled: Boolean) {
        if (FILTER_SOURCES.none { it.id == id }) return
        prefs.edit().putBoolean(listEnabledKey(id), listEnabled).apply()
        executor.execute { rebuildRulesFromCache() }
    }

    /**
     * Returns true if [requestUrl] should be blocked when loading inside [pageUrl].
     * Fast and thread-safe for WebViewClient.shouldInterceptRequest (called off the main thread).
     * Never blocks the page itself or same-site subdomains.
     */
    fun shouldBlock(requestUrl: String, pageUrl: String): Boolean {
        if (!enabled) return false
        val reqHost = extractHost(requestUrl) ?: return false
        if (isIpOrLocal(reqHost)) return false

        val pageHost = extractHost(pageUrl)
        // Never block the page itself or resources from the same registrable site.
        if (pageHost != null && (reqHost == pageHost || isSameSite(reqHost, pageHost))) {
            return false
        }

        val current = rules
        if (matchesDomain(reqHost, current.allowed)) return false
        if (matchesDomain(reqHost, current.blocked)) {
            blockedCount.incrementAndGet()
            return true
        }
        return false
    }

    /** Number of blocked host entries currently loaded in memory. */
    fun ruleCount(): Int = rules.blocked.size

    /**
     * Downloads fresh copies of all enabled filter lists in the background, stores each list
     * separately on disk, swaps the active rule set atomically, and calls [onDone] on the main thread.
     */
    fun update(onDone: (Boolean) -> Unit) {
        if (!updating.compareAndSet(false, true)) {
            mainHandler.post { onDone(false) }
            return
        }
        executor.execute {
            var success = false
            try {
                val activeSources = FILTER_SOURCES.filter { isListEnabled(it.id) }
                var listsFetched = 0

                for (source in activeSources) {
                    val listBlocked = HashSet<String>(16_384)
                    val listAllowed = HashSet<String>(512)
                    val ok = fetchAndParseList(source.url, source.format, listBlocked, listAllowed)
                    if (ok && listBlocked.isNotEmpty()) {
                        writeHostSet(blockFile(source.id), listBlocked)
                        writeHostSet(allowFile(source.id), listAllowed)
                        listsFetched++
                    }
                }

                if (listsFetched > 0) {
                    val rebuilt = buildRuleSetFromCache()
                    if (rebuilt.blocked.size >= MIN_VALID_RULES) {
                        rules = rebuilt
                        prefs.edit().putLong(KEY_LAST_UPDATE, System.currentTimeMillis()).apply()
                        success = true
                    }
                }
            } catch (_: Throwable) {
                success = false
            } finally {
                updating.set(false)
                mainHandler.post { onDone(success) }
            }
        }
    }

    private fun rebuildRulesFromCache() {
        try {
            val rebuilt = buildRuleSetFromCache()
            rules = if (rebuilt.blocked.size >= MIN_VALID_RULES) {
                rebuilt
            } else {
                RuleSet(DEFAULT_BLOCKED_HOSTS, emptySet())
            }
        } catch (_: Throwable) {
            rules = RuleSet(DEFAULT_BLOCKED_HOSTS, emptySet())
        }
    }

    private fun buildRuleSetFromCache(): RuleSet {
        val blocked = HashSet<String>(65_536)
        val allowed = HashSet<String>(2_048)

        for (source in FILTER_SOURCES) {
            if (!isListEnabled(source.id)) continue
            val bf = blockFile(source.id)
            if (bf.exists()) readHostSetInto(bf, blocked)
            val af = allowFile(source.id)
            if (af.exists()) readHostSetInto(af, allowed)
        }
        return RuleSet(blocked, allowed)
    }

    private fun blockFile(id: String) = File(cacheDir, "list_${id}_blocked.txt")
    private fun allowFile(id: String) = File(cacheDir, "list_${id}_allowed.txt")
    private fun listEnabledKey(id: String) = "list_enabled_$id"

    private fun fetchAndParseList(
        url: String,
        format: ListFormat,
        blocked: MutableSet<String>,
        allowed: MutableSet<String>
    ): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                requestMethod = "GET"
                setRequestProperty("Accept", "text/plain")
            }
            if (conn.responseCode !in 200..299) return false

            var bytesRead = 0L
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8), 16 * 1024).use { reader ->
                while (bytesRead < MAX_LIST_BYTES) {
                    val line = reader.readLine() ?: break
                    bytesRead += line.length + 1
                    when (format) {
                        ListFormat.HOSTS -> parseHostsLine(line, blocked)
                        ListFormat.ADBLOCK -> parseAdblockLine(line, blocked, allowed)
                    }
                }
            }
            true
        } catch (_: Throwable) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    private fun parseHostsLine(raw: String, blocked: MutableSet<String>) {
        var line = raw.trim()
        if (line.isEmpty() || line.startsWith('#')) return
        val commentIdx = line.indexOf('#')
        if (commentIdx >= 0) line = line.substring(0, commentIdx).trim()
        if (line.isEmpty()) return

        val parts = line.split(WHITESPACE_REGEX)
        if (parts.size < 2) return
        val ip = parts[0]
        if (ip != "0.0.0.0" && ip != "127.0.0.1") return

        val host = parts[1].lowercase(Locale.US).trimEnd('.')
        if (isValidDomain(host) && !isLocalName(host)) {
            blocked.add(host)
        }
    }

    private fun parseAdblockLine(
        raw: String,
        blocked: MutableSet<String>,
        allowed: MutableSet<String>
    ) {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith('!') || line.startsWith('[')) return
        // Skip cosmetic filters (##, #@#, #?#) and path/regex rules for fast host-only matching.
        if (line.contains('#') || line.startsWith('/')) return

        val dollar = line.lastIndexOf('$')
        if (dollar >= 0 && !line.substring(dollar + 1).split(',').all { it in HOST_WIDE_OPTIONS }) return

        val isAllow = line.startsWith("@@||")
        val isBlock = !isAllow && line.startsWith("||")
        if (!isAllow && !isBlock) return

        val body = if (isAllow) line.substring(4) else line.substring(2)
        // Accept only pure host rules like `example.com^` or `example.com^$third-party`.
        val caretIdx = body.indexOf('^')
        val candidate = if (caretIdx >= 0) {
            val tail = body.substring(caretIdx + 1)
            if (tail.isNotEmpty() && !tail.startsWith('$')) return
            if (tail.startsWith('$') && (tail.contains("domain=") || tail.contains("badfilter"))) return
            body.substring(0, caretIdx)
        } else {
            val dollarIdx = body.indexOf('$')
            val base = if (dollarIdx >= 0) {
                val tail = body.substring(dollarIdx)
                if (tail.contains("domain=") || tail.contains("badfilter")) return
                body.substring(0, dollarIdx)
            } else {
                body
            }
            if (base.contains('/') || base.contains('*') || base.contains('?')) return
            base
        }

        val host = candidate.lowercase(Locale.US).trimEnd('.')
        if (!isValidDomain(host) || isLocalName(host)) return
        if (isAllow) allowed.add(host) else blocked.add(host)
    }

    private fun matchesDomain(host: String, set: Set<String>): Boolean {
        if (set.isEmpty()) return false
        var current = host
        while (true) {
            if (set.contains(current)) return true
            val dot = current.indexOf('.')
            if (dot < 0 || dot == current.lastIndex) return false
            current = current.substring(dot + 1)
        }
    }

    private fun isSameSite(a: String, b: String): Boolean {
        if (a == b) return true
        return registrableDomain(a) == registrableDomain(b)
    }

    private fun registrableDomain(host: String): String {
        val parts = host.split('.')
        if (parts.size <= 2) return host
        val lastTwo = "${parts[parts.size - 2]}.${parts[parts.size - 1]}"
        return if (parts.size >= 3 && MULTI_PART_TLDS.contains(lastTwo)) {
            "${parts[parts.size - 3]}.$lastTwo"
        } else {
            lastTwo
        }
    }

    private fun extractHost(url: String): String? {
        if (url.isEmpty()) return null
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return null
        val scheme = url.substring(0, schemeEnd).lowercase(Locale.US)
        if (scheme != "http" && scheme != "https") return null

        val start = schemeEnd + 3
        var end = url.length
        for (i in start until url.length) {
            val c = url[i]
            if (c == '/' || c == '?' || c == '#' || c == ':') {
                end = i
                break
            }
        }
        if (end <= start) return null
        val authority = url.substring(start, end)
        val at = authority.lastIndexOf('@')
        val host = if (at >= 0) authority.substring(at + 1) else authority
        val clean = host.lowercase(Locale.US).trimEnd('.')
        return clean.ifEmpty { null }
    }

    private fun isIpOrLocal(host: String): Boolean {
        if (isLocalName(host)) return true
        if (host.startsWith('[') && host.endsWith(']')) return true // IPv6 literal
        var hasDigitOrDot = true
        for (c in host) {
            if (c != '.' && c !in '0'..'9') {
                hasDigitOrDot = false
                break
            }
        }
        return hasDigitOrDot
    }

    private fun isLocalName(host: String): Boolean {
        return host == "localhost" ||
            host == "localhost.localdomain" ||
            host == "local" ||
            host == "broadcasthost" ||
            host == "ip6-localhost" ||
            host == "ip6-loopback"
    }

    private fun isValidDomain(host: String): Boolean {
        if (host.length < 3 || host.length > 253 || !host.contains('.')) return false
        if (host.startsWith('.') || host.startsWith('-') || host.endsWith('-')) return false
        for (c in host) {
            val ok = (c in 'a'..'z') || (c in '0'..'9') || c == '.' || c == '-'
            if (!ok) return false
        }
        return true
    }

    private fun writeHostSet(file: File, set: Set<String>) {
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.bufferedWriter(Charsets.UTF_8).use { out ->
            for (h in set) {
                out.write(h)
                out.newLine()
            }
        }
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    private fun readHostSetInto(file: File, target: MutableSet<String>) {
        file.bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.forEach { raw ->
                val h = raw.trim()
                if (h.isNotEmpty()) target.add(h)
            }
        }
    }

    private data class RuleSet(
        val blocked: Set<String>,
        val allowed: Set<String>
    )

    private companion object {
        const val PREFS_NAME = "browsier_adblock"
        const val KEY_ENABLED = "enabled"
        const val KEY_LAST_UPDATE = "last_update_ms"
        const val CONNECT_TIMEOUT_MS = 15_000
        const val READ_TIMEOUT_MS = 25_000
        const val MAX_LIST_BYTES = 18L * 1024L * 1024L
        const val MIN_VALID_RULES = 500
        val WHITESPACE_REGEX = Regex("\\s+")
        val HOST_WIDE_OPTIONS = setOf("third-party", "3p", "important", "all")

        val FILTER_SOURCES = listOf(
            FilterListInfo(
                id = "stevenblack",
                name = "StevenBlack Hosts",
                url = "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts",
                licence = "MIT License",
                format = ListFormat.HOSTS,
                defaultEnabled = true
            ),
            FilterListInfo(
                id = "easylist",
                name = "EasyList",
                url = "https://easylist.to/easylist/easylist.txt",
                licence = "Dual GPLv3 / CC BY-SA 3.0",
                format = ListFormat.ADBLOCK,
                defaultEnabled = true
            ),
            FilterListInfo(
                id = "easyprivacy",
                name = "EasyPrivacy",
                url = "https://easylist.to/easylist/easyprivacy.txt",
                licence = "Dual GPLv3 / CC BY-SA 3.0",
                format = ListFormat.ADBLOCK,
                defaultEnabled = true
            ),
            FilterListInfo(
                id = "peter_lowe",
                name = "Peter Lowe's Ad & Tracking List",
                url = "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=hosts&showintro=0&mimetype=plaintext",
                licence = "Free to use with attribution (pgl.yoyo.org/adservers/policy.php)",
                format = ListFormat.HOSTS,
                defaultEnabled = true
            ),
            FilterListInfo(
                id = "hagezi_pro",
                name = "HaGeZi Multi PRO",
                url = "https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@latest/adblock/pro.txt",
                licence = "GPL-3.0",
                format = ListFormat.ADBLOCK,
                defaultEnabled = true
            ),
            FilterListInfo(
                id = "oisd_big",
                name = "oisd big",
                url = "https://big.oisd.nl/",
                licence = "GPL-3.0",
                format = ListFormat.ADBLOCK,
                defaultEnabled = false
            ),
            FilterListInfo(
                id = "adguard_mobile",
                name = "AdGuard Mobile Ads",
                url = "https://raw.githubusercontent.com/AdguardTeam/FiltersRegistry/master/filters/filter_11_Mobile/filter.txt",
                licence = "GPL-3.0",
                format = ListFormat.ADBLOCK,
                defaultEnabled = true
            ),
            FilterListInfo(
                id = "adguard_tracking",
                name = "AdGuard Tracking Protection",
                url = "https://raw.githubusercontent.com/AdguardTeam/FiltersRegistry/master/filters/filter_3_Spyware/filter.txt",
                licence = "GPL-3.0",
                format = ListFormat.ADBLOCK,
                defaultEnabled = true
            )
        )

        val MULTI_PART_TLDS = setOf(
            "co.uk", "org.uk", "gov.uk", "ac.uk",
            "com.au", "net.au", "org.au",
            "co.jp", "ne.jp", "or.jp",
            "co.in", "net.in", "org.in",
            "com.br", "co.nz", "co.za", "com.sg", "com.mx", "com.tr", "co.kr"
        )

        // Small starter set of common ad/tracker hosts used before the first list update.
        val DEFAULT_BLOCKED_HOSTS = setOf(
            "doubleclick.net",
            "googlesyndication.com",
            "googleadservices.com",
            "google-analytics.com",
            "googletagmanager.com",
            "adservice.google.com",
            "pagead2.googlesyndication.com",
            "amazon-adsystem.com",
            "adnxs.com",
            "taboola.com",
            "outbrain.com",
            "criteo.com",
            "criteo.net",
            "pubmatic.com",
            "rubiconproject.com",
            "openx.net",
            "casalemedia.com",
            "scorecardresearch.com",
            "quantserve.com",
            "hotjar.com",
            "mixpanel.com",
            "segment.io",
            "popads.net",
            "propellerads.com"
        )
    }
}
