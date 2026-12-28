package app.browsier.features

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Multi-part HTTP download engine using only the Android framework.
 *
 * Supports:
 * - Parallel HTTP Range downloads (with automatic single-stream fallback)
 * - Pause, resume, and retry that survive app restarts
 * - Configurable speed limit (bytes/sec, 0 = unlimited)
 * - Configurable Wi-Fi only mode
 * - Foreground service notification with Android 14+ dataSync service type
 * - Saving finished files to the public Downloads folder
 *
 * Required manifest permissions & entries (add in app/src/main/AndroidManifest.xml):
 * - <uses-permission android:name="android.permission.INTERNET" />
 * - <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
 * - <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
 * - <uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />
 * - <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
 * - <uses-permission android:name="android.permission.WRITE_EXTERNAL_STORAGE" android:maxSdkVersion="28" />
 * - <service
 *       android:name="app.browsier.features.DownloadService"
 *       android:exported="false"
 *       android:foregroundServiceType="dataSync" />
 */
class DownloadEngine(context: Context) {

    enum class State { RUNNING, PAUSED, FINISHED, FAILED }

    data class DownloadItem(
        val id: Long,
        val name: String,
        val url: String,
        val state: State,
        val doneBytes: Long,
        val totalBytes: Long,
        val bytesPerSecond: Long
    )

    var listener: (() -> Unit)? = null

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val tempRoot = File(appContext.filesDir, "browsier_dl").apply { mkdirs() }
    private val lock = Any()

    private val records = LinkedHashMap<Long, Record>()
    private val activeControls = ConcurrentHashMap<Long, TaskControl>()
    private val taskExecutor = Executors.newCachedThreadPool()
    private val speedLimiter = SpeedLimiter()
    private val nextId = AtomicLong(1L)

    private val notifyPending = AtomicBoolean(false)
    private var lastNotifyMs = 0L

    /** Global speed cap across all active downloads in bytes/sec (0 = unlimited). */
    var maxSpeedBytesPerSec: Long
        get() = prefs.getLong(KEY_SPEED_LIMIT, 0L)
        set(value) {
            prefs.edit().putLong(KEY_SPEED_LIMIT, value.coerceAtLeast(0L)).apply()
        }

    /** When true, downloads pause instead of transferring over mobile/metered networks. */
    var wifiOnly: Boolean
        get() = prefs.getBoolean(KEY_WIFI_ONLY, false)
        set(value) {
            prefs.edit().putBoolean(KEY_WIFI_ONLY, value).apply()
        }

    /** Number of parallel HTTP Range parts per download (clamped 1..8). */
    var partCount: Int
        get() = prefs.getInt(KEY_PARTS, DEFAULT_PARTS).coerceIn(1, 8)
        set(value) {
            prefs.edit().putInt(KEY_PARTS, value.coerceIn(1, 8)).apply()
        }

    init {
        loadState()
        DownloadService.attach(this)
    }

    fun add(url: String, userAgent: String?, cookie: String?, fileName: String): Long {
        val cleanName = sanitizeFileName(fileName)
        val id = nextId.getAndIncrement()
        val record = Record(
            id = id,
            name = cleanName,
            url = url.trim(),
            userAgent = userAgent,
            cookie = cookie,
            state = State.PAUSED,
            doneBytes = 0L,
            totalBytes = -1L,
            supportsRange = false,
            mimeType = guessMimeType(cleanName),
            savedUri = null,
            parts = mutableListOf()
        )
        synchronized(lock) {
            records[id] = record
            saveStateLocked()
        }
        if (!isHttpUrl(record.url)) {
            synchronized(lock) {
                record.state = State.FAILED
                saveStateLocked()
            }
            notifyChanged(immediate = true)
            return id
        }
        startOrResume(id)
        return id
    }

    fun pause(id: Long) {
        val control = activeControls[id]
        if (control != null) {
            control.cancelRequested.set(true)
            control.targetState = State.PAUSED
        }
        synchronized(lock) {
            val rec = records[id] ?: return
            if (rec.state == State.RUNNING) {
                rec.state = State.PAUSED
                rec.bytesPerSecond = 0L
                saveStateLocked()
            }
        }
        syncService()
        notifyChanged(immediate = true)
    }

    fun resume(id: Long) {
        val shouldStart = synchronized(lock) {
            val rec = records[id] ?: return
            rec.state == State.PAUSED || rec.state == State.FAILED
        }
        if (shouldStart) startOrResume(id)
    }

    fun retry(id: Long) {
        pauseAndWaitAsync(id) {
            synchronized(lock) {
                val rec = records[id] ?: return@pauseAndWaitAsync
                deleteTempDir(id)
                rec.doneBytes = 0L
                rec.totalBytes = -1L
                rec.bytesPerSecond = 0L
                rec.supportsRange = false
                rec.parts.clear()
                rec.savedUri = null
                rec.state = State.PAUSED
                saveStateLocked()
            }
            startOrResume(id)
        }
    }

    fun remove(id: Long) {
        activeControls[id]?.let {
            it.cancelRequested.set(true)
            it.targetState = State.PAUSED
            it.deleteOnExit.set(true)
        }
        synchronized(lock) {
            records.remove(id)
            saveStateLocked()
        }
        deleteTempDir(id)
        syncService()
        notifyChanged(immediate = true)
    }

    fun items(): List<DownloadItem> = synchronized(lock) {
        records.values
            .sortedByDescending { it.id }
            .map {
                DownloadItem(
                    id = it.id,
                    name = it.name,
                    url = it.url,
                    state = it.state,
                    doneBytes = it.doneBytes,
                    totalBytes = it.totalBytes,
                    bytesPerSecond = if (it.state == State.RUNNING) it.bytesPerSecond else 0L
                )
            }
    }

    /** Returns the saved content/file URI for a finished download, if available. */
    fun getUri(id: Long): Uri? = synchronized(lock) {
        records[id]?.savedUri?.let { Uri.parse(it) }
    }

    /** Pauses every currently running download (used by notification actions or lifecycle hooks). */
    fun pauseAll() {
        val runningIds = synchronized(lock) {
            records.values.filter { it.state == State.RUNNING }.map { it.id }
        }
        runningIds.forEach { pause(it) }
    }

    private fun startOrResume(id: Long) {
        if (wifiOnly && !isOnWifi()) {
            synchronized(lock) {
                val rec = records[id] ?: return
                rec.state = State.PAUSED
                rec.bytesPerSecond = 0L
                saveStateLocked()
            }
            notifyChanged(immediate = true)
            return
        }
        if (activeControls.containsKey(id)) return

        val snapshot = synchronized(lock) {
            val rec = records[id] ?: return
            if (rec.state == State.FINISHED) return
            rec.state = State.RUNNING
            rec.bytesPerSecond = 0L
            saveStateLocked()
            rec.copyForWorker()
        }

        val control = TaskControl()
        activeControls[id] = control
        syncService()
        notifyChanged(immediate = true)

        taskExecutor.execute {
            try {
                runDownload(snapshot, control)
            } finally {
                activeControls.remove(id)
                if (control.deleteOnExit.get()) {
                    deleteTempDir(id)
                }
                syncService()
                notifyChanged(immediate = true)
            }
        }
    }

    private fun pauseAndWaitAsync(id: Long, after: () -> Unit) {
        val control = activeControls[id]
        if (control == null) {
            after()
            return
        }
        control.cancelRequested.set(true)
        control.targetState = State.PAUSED
        taskExecutor.execute {
            val deadline = SystemClock.elapsedRealtime() + 2000L
            while (activeControls.containsKey(id) && SystemClock.elapsedRealtime() < deadline) {
                try {
                    Thread.sleep(40L)
                } catch (_: InterruptedException) {
                    break
                }
            }
            after()
        }
    }

    private fun runDownload(snap: RecordSnapshot, control: TaskControl) {
        val dir = File(tempRoot, snap.id.toString()).apply { mkdirs() }
        var effectiveUrl = snap.url
        var totalBytes = snap.totalBytes
        var supportsRange = snap.supportsRange
        var mimeType = snap.mimeType
        val parts: MutableList<Part> = snap.parts.map { it.copy() }.toMutableList()

        // Probe server if we have not created parts yet.
        if (parts.isEmpty()) {
            val probe = probeServer(snap.url, snap.userAgent, snap.cookie, control)
            if (control.cancelRequested.get()) {
                markState(snap.id, control.targetState, 0L)
                return
            }
            if (probe == null) {
                markState(snap.id, State.FAILED, 0L)
                return
            }
            effectiveUrl = probe.finalUrl
            totalBytes = probe.totalBytes
            supportsRange = probe.supportsRange
            if (!probe.mimeType.isNullOrBlank()) mimeType = probe.mimeType

            val desiredParts = if (supportsRange && totalBytes >= MIN_MULTIPART_BYTES) partCount else 1
            if (desiredParts > 1) {
                val chunk = totalBytes / desiredParts
                for (i in 0 until desiredParts) {
                    val start = i * chunk
                    val end = if (i == desiredParts - 1) totalBytes - 1 else (start + chunk - 1)
                    parts.add(Part(index = i, start = start, end = end, done = 0L))
                }
            } else {
                val end = if (totalBytes > 0) totalBytes - 1 else -1L
                parts.add(Part(index = 0, start = 0L, end = end, done = 0L))
            }

            synchronized(lock) {
                val rec = records[snap.id] ?: return
                rec.totalBytes = totalBytes
                rec.supportsRange = supportsRange
                rec.mimeType = mimeType
                rec.parts.clear()
                rec.parts.addAll(parts.map { it.copy() })
                saveStateLocked()
            }
        } else {
            // Reconcile persisted offsets against actual bytes on disk.
            for (part in parts) {
                val f = File(dir, "part_${part.index}.bin")
                val actual = if (f.exists()) f.length() else 0L
                val maxLen = if (part.end >= part.start) (part.end - part.start + 1L) else Long.MAX_VALUE
                part.done = actual.coerceAtMost(maxLen)
            }
        }

        val initialDone = parts.sumOf { it.done }
        val totalDone = AtomicLong(initialDone)
        val speedWindowBytes = AtomicLong(0L)
        val lastSpeedSampleMs = AtomicLong(SystemClock.elapsedRealtime())
        val lastPersistMs = AtomicLong(SystemClock.elapsedRealtime())
        val failed = AtomicReference<Throwable?>(null)

        val latch = CountDownLatch(parts.size)
        val pool = Executors.newFixedThreadPool(parts.size.coerceAtLeast(1))

        try {
            for (part in parts) {
                pool.execute {
                    try {
                        downloadPart(
                            id = snap.id,
                            url = effectiveUrl,
                            userAgent = snap.userAgent,
                            cookie = snap.cookie,
                            dir = dir,
                            part = part,
                            supportsRange = supportsRange && parts.size > 1,
                            control = control,
                            onBytes = { delta ->
                                val nowDone = totalDone.addAndGet(delta.toLong())
                                val winBytes = speedWindowBytes.addAndGet(delta.toLong())
                                val now = SystemClock.elapsedRealtime()
                                val prevSpeedAt = lastSpeedSampleMs.get()
                                val elapsed = now - prevSpeedAt
                                var speed: Long? = null
                                if (elapsed >= 500L && lastSpeedSampleMs.compareAndSet(prevSpeedAt, now)) {
                                    speedWindowBytes.addAndGet(-winBytes)
                                    speed = (winBytes * 1000L) / elapsed.coerceAtLeast(1L)
                                }
                                synchronized(lock) {
                                    val rec = records[snap.id]
                                    if (rec != null) {
                                        rec.doneBytes = nowDone
                                        if (speed != null) rec.bytesPerSecond = speed
                                        val recPart = rec.parts.firstOrNull { it.index == part.index }
                                        if (recPart != null) recPart.done = part.done
                                    }
                                }
                                val prevPersist = lastPersistMs.get()
                                if (now - prevPersist >= 1500L && lastPersistMs.compareAndSet(prevPersist, now)) {
                                    synchronized(lock) { saveStateLocked() }
                                }
                                notifyChanged(immediate = false)
                            }
                        )
                    } catch (t: Throwable) {
                        failed.compareAndSet(null, t)
                        control.cancelRequested.set(true)
                        control.targetState = State.FAILED
                    } finally {
                        latch.countDown()
                    }
                }
            }
            latch.await()
        } catch (_: InterruptedException) {
            control.cancelRequested.set(true)
        } finally {
            pool.shutdownNow()
        }

        if (control.deleteOnExit.get()) {
            deleteTempDir(snap.id)
            return
        }

        if (wifiOnly && !isOnWifi() && failed.get() == null) {
            markState(snap.id, State.PAUSED, 0L)
            return
        }

        if (control.cancelRequested.get()) {
            val finalState = if (failed.get() != null) State.FAILED else control.targetState
            markState(snap.id, finalState, 0L)
            return
        }

        if (failed.get() != null) {
            markState(snap.id, State.FAILED, 0L)
            return
        }

        // Merge parts into the public Downloads folder.
        val savedUri = try {
            mergeToPublicDownloads(snap.name, mimeType, dir, parts)
        } catch (_: Throwable) {
            markState(snap.id, State.FAILED, 0L)
            return
        }

        synchronized(lock) {
            val rec = records[snap.id]
            if (rec != null) {
                rec.state = State.FINISHED
                rec.doneBytes = parts.sumOf { it.done }
                if (rec.totalBytes <= 0L) rec.totalBytes = rec.doneBytes
                rec.bytesPerSecond = 0L
                rec.savedUri = savedUri?.toString()
                saveStateLocked()
            }
        }
        deleteTempDir(snap.id)
        notifyChanged(immediate = true)
    }

    private fun downloadPart(
        id: Long,
        url: String,
        userAgent: String?,
        cookie: String?,
        dir: File,
        part: Part,
        supportsRange: Boolean,
        control: TaskControl,
        onBytes: (Int) -> Unit
    ) {
        val file = File(dir, "part_${part.index}.bin")
        val hasFixedEnd = part.end >= part.start
        if (hasFixedEnd && part.done >= (part.end - part.start + 1L)) return

        val requestStart = part.start + part.done
        val rangeHeader = when {
            supportsRange && hasFixedEnd -> "bytes=$requestStart-${part.end}"
            part.done > 0L -> "bytes=$requestStart-"
            else -> null
        }

        val conn = openConnectionWithRedirects(url, "GET", userAgent, cookie, rangeHeader)
        try {
            val code = conn.responseCode
            if (code == 416 && hasFixedEnd) {
                // Already satisfied.
                part.done = part.end - part.start + 1L
                return
            }
            if (code !in 200..299) {
                throw IOException("HTTP $code")
            }
            if (code != HttpURLConnection.HTTP_PARTIAL && part.start > 0L) {
                throw IOException("Server ignored the range request")
            }

            // If server ignored Range and returned 200 OK, restart this part cleanly.
            val append = (code == HttpURLConnection.HTTP_PARTIAL && part.done > 0L)
            if (!append) {
                part.done = 0L
            }

            BufferedInputStream(conn.inputStream, BUFFER_SIZE).use { input ->
                FileOutputStream(file, append).use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (!control.cancelRequested.get()) {
                        if (wifiOnly && !isOnWifi()) {
                            control.targetState = State.PAUSED
                            control.cancelRequested.set(true)
                            break
                        }
                        val read = input.read(buffer)
                        if (read <= 0) break

                        val remaining = if (hasFixedEnd) {
                            ((part.end - part.start + 1L) - part.done).coerceAtLeast(0L)
                        } else {
                            Long.MAX_VALUE
                        }
                        val toWrite = read.toLong().coerceAtMost(remaining).toInt()
                        if (toWrite <= 0) break

                        speedLimiter.consume(toWrite, maxSpeedBytesPerSec) {
                            control.cancelRequested.get()
                        }
                        if (control.cancelRequested.get()) break

                        output.write(buffer, 0, toWrite)
                        part.done += toWrite
                        onBytes(toWrite)
                        if (hasFixedEnd && part.done >= (part.end - part.start + 1L)) break
                    }
                    output.flush()
                }
            }
            if (hasFixedEnd && !control.cancelRequested.get() && part.done < (part.end - part.start + 1L)) {
                throw IOException("Connection closed early")
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun probeServer(
        url: String,
        userAgent: String?,
        cookie: String?,
        control: TaskControl
    ): ProbeResult? {
        if (control.cancelRequested.get()) return null
        return try {
            val conn = openConnectionWithRedirects(url, "GET", userAgent, cookie, "bytes=0-0")
            try {
                val code = conn.responseCode
                val finalUrl = conn.url.toString()
                val mime = conn.contentType?.substringBefore(';')?.trim()
                if (code == HttpURLConnection.HTTP_PARTIAL) {
                    val contentRange = conn.getHeaderField("Content-Range")
                    val total = parseContentRangeTotal(contentRange)
                    ProbeResult(finalUrl, total, total > 0L, mime)
                } else if (code in 200..299) {
                    val len = conn.contentLengthLong
                    val acceptRanges = conn.getHeaderField("Accept-Ranges")
                    val supports = acceptRanges.equals("bytes", ignoreCase = true) && len > 0L
                    ProbeResult(finalUrl, len, supports, mime)
                } else {
                    null
                }
            } finally {
                conn.disconnect()
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun openConnectionWithRedirects(
        startUrl: String,
        method: String,
        userAgent: String?,
        cookie: String?,
        rangeHeader: String?
    ): HttpURLConnection {
        var currentUrl = URL(startUrl)
        val initialHost = currentUrl.host.lowercase(Locale.US)
        var redirects = 0

        while (redirects < MAX_REDIRECTS) {
            val conn = (currentUrl.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = method
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept-Encoding", "identity")
                if (!userAgent.isNullOrBlank()) setRequestProperty("User-Agent", userAgent)
                if (!cookie.isNullOrBlank() && currentUrl.host.lowercase(Locale.US) == initialHost) {
                    setRequestProperty("Cookie", cookie)
                }
                if (!rangeHeader.isNullOrBlank()) setRequestProperty("Range", rangeHeader)
            }

            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) throw IOException("Redirect without Location")
                currentUrl = URL(currentUrl, location)
                if (!isHttpUrl(currentUrl.toString())) throw IOException("Unsupported redirect scheme")
                redirects++
                continue
            }
            return conn
        }
        throw IOException("Too many redirects")
    }

    private fun mergeToPublicDownloads(
        name: String,
        mimeType: String,
        dir: File,
        parts: List<Part>
    ): Uri? {
        val sorted = parts.sortedBy { it.index }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = appContext.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("MediaStore insert failed")
            try {
                val out = resolver.openOutputStream(uri)
                    ?: throw IOException("Could not open MediaStore stream")
                out.use { copyPartsToStream(dir, sorted, it) }
                val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
                uri
            } catch (t: Throwable) {
                resolver.delete(uri, null, null)
                throw t
            }
        } else {
            @Suppress("DEPRECATION")
            val publicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val targetDir = if (publicDir.exists() || publicDir.mkdirs()) {
                publicDir
            } else {
                appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: appContext.filesDir
            }
            val dest = uniqueFile(targetDir, name)
            try {
                FileOutputStream(dest).use { copyPartsToStream(dir, sorted, it) }
                Uri.fromFile(dest)
            } catch (t: Throwable) {
                dest.delete()
                val fallbackDir = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: appContext.filesDir
                val fallbackFile = uniqueFile(fallbackDir, name)
                FileOutputStream(fallbackFile).use { copyPartsToStream(dir, sorted, it) }
                Uri.fromFile(fallbackFile)
            }
        }
    }

    private fun copyPartsToStream(dir: File, parts: List<Part>, out: OutputStream) {
        val buffer = ByteArray(BUFFER_SIZE)
        for (part in parts) {
            val f = File(dir, "part_${part.index}.bin")
            if (!f.exists()) continue
            FileInputStream(f).use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                }
            }
        }
        out.flush()
    }

    private fun markState(id: Long, state: State, speed: Long) {
        synchronized(lock) {
            val rec = records[id] ?: return
            rec.state = state
            rec.bytesPerSecond = speed
            saveStateLocked()
        }
        notifyChanged(immediate = true)
    }

    private fun deleteTempDir(id: Long) {
        val dir = File(tempRoot, id.toString())
        if (dir.exists()) dir.deleteRecursively()
    }

    private fun isOnWifi(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    internal fun activeNotificationSummary(): NotificationSummary {
        return synchronized(lock) {
            val running = records.values.filter { it.state == State.RUNNING }
            if (running.isEmpty()) return NotificationSummary(0, 0L, 0L, 0L, "")
            val done = running.sumOf { it.doneBytes }
            val total = running.sumOf { if (it.totalBytes > 0L) it.totalBytes else 0L }
            val speed = running.sumOf { it.bytesPerSecond }
            val title = if (running.size == 1) running[0].name else "Downloading ${running.size} files"
            NotificationSummary(running.size, done, total, speed, title)
        }
    }

    private fun syncService() {
        val hasRunning = synchronized(lock) { records.values.any { it.state == State.RUNNING } }
        try {
            if (hasRunning) {
                DownloadService.start(appContext)
            } else {
                DownloadService.stop(appContext)
            }
        } catch (_: Throwable) {
            // Android 12+ may restrict starting a foreground service from background.
        }
    }

    private fun notifyChanged(immediate: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!immediate && now - lastNotifyMs < 350L) {
            if (notifyPending.compareAndSet(false, true)) {
                mainHandler.postDelayed({
                    notifyPending.set(false)
                    lastNotifyMs = SystemClock.elapsedRealtime()
                    DownloadService.refreshNotification()
                    listener?.invoke()
                }, 350L)
            }
            return
        }
        lastNotifyMs = now
        mainHandler.post {
            DownloadService.refreshNotification()
            listener?.invoke()
        }
    }

    private fun loadState() {
        val raw = prefs.getString(KEY_ITEMS, null) ?: return
        var maxId = 0L
        runCatching {
            val array = JSONArray(raw)
            synchronized(lock) {
                records.clear()
                for (i in 0 until array.length()) {
                    val o = array.getJSONObject(i)
                    val id = o.getLong("id")
                    if (id > maxId) maxId = id
                    val storedState = runCatching { State.valueOf(o.getString("state")) }.getOrDefault(State.PAUSED)
                    // Tasks interrupted by app kill/restart come back PAUSED so the user can resume cleanly.
                    val restoredState = if (storedState == State.RUNNING) State.PAUSED else storedState
                    val partsList = mutableListOf<Part>()
                    val partsJson = o.optJSONArray("parts")
                    if (partsJson != null) {
                        for (p in 0 until partsJson.length()) {
                            val po = partsJson.getJSONObject(p)
                            partsList.add(
                                Part(
                                    index = po.getInt("i"),
                                    start = po.getLong("s"),
                                    end = po.getLong("e"),
                                    done = po.getLong("d")
                                )
                            )
                        }
                    }
                    records[id] = Record(
                        id = id,
                        name = o.optString("name", "download"),
                        url = o.optString("url", ""),
                        userAgent = o.optString("ua", "").ifEmpty { null },
                        cookie = o.optString("cookie", "").ifEmpty { null },
                        state = restoredState,
                        doneBytes = o.optLong("done", 0L),
                        totalBytes = o.optLong("total", -1L),
                        supportsRange = o.optBoolean("range", false),
                        mimeType = o.optString("mime", "application/octet-stream"),
                        savedUri = o.optString("uri", "").ifEmpty { null },
                        parts = partsList
                    )
                }
            }
            nextId.set(maxId + 1L)
        }
    }

    private fun saveStateLocked() {
        val array = JSONArray()
        for (r in records.values) {
            val partsArray = JSONArray()
            for (p in r.parts) {
                partsArray.put(
                    JSONObject()
                        .put("i", p.index)
                        .put("s", p.start)
                        .put("e", p.end)
                        .put("d", p.done)
                )
            }
            array.put(
                JSONObject()
                    .put("id", r.id)
                    .put("name", r.name)
                    .put("url", r.url)
                    .put("ua", r.userAgent ?: "")
                    .put("cookie", r.cookie ?: "")
                    .put("state", r.state.name)
                    .put("done", r.doneBytes)
                    .put("total", r.totalBytes)
                    .put("range", r.supportsRange)
                    .put("mime", r.mimeType)
                    .put("uri", r.savedUri ?: "")
                    .put("parts", partsArray)
            )
        }
        prefs.edit().putString(KEY_ITEMS, array.toString()).apply()
    }

    private data class Part(
        val index: Int,
        val start: Long,
        val end: Long,
        @Volatile var done: Long
    )

    private data class Record(
        val id: Long,
        val name: String,
        val url: String,
        val userAgent: String?,
        val cookie: String?,
        var state: State,
        var doneBytes: Long,
        var totalBytes: Long,
        var supportsRange: Boolean,
        var mimeType: String,
        var savedUri: String?,
        val parts: MutableList<Part>,
        var bytesPerSecond: Long = 0L
    ) {
        fun copyForWorker() = RecordSnapshot(
            id = id,
            name = name,
            url = url,
            userAgent = userAgent,
            cookie = cookie,
            totalBytes = totalBytes,
            supportsRange = supportsRange,
            mimeType = mimeType,
            parts = parts.map { it.copy() }
        )
    }

    private data class RecordSnapshot(
        val id: Long,
        val name: String,
        val url: String,
        val userAgent: String?,
        val cookie: String?,
        val totalBytes: Long,
        val supportsRange: Boolean,
        val mimeType: String,
        val parts: List<Part>
    )

    private data class ProbeResult(
        val finalUrl: String,
        val totalBytes: Long,
        val supportsRange: Boolean,
        val mimeType: String?
    )

    private class TaskControl {
        val cancelRequested = AtomicBoolean(false)
        val deleteOnExit = AtomicBoolean(false)
        @Volatile var targetState: State = State.PAUSED
    }

    internal data class NotificationSummary(
        val activeCount: Int,
        val doneBytes: Long,
        val totalBytes: Long,
        val bytesPerSecond: Long,
        val title: String
    )

    /** Token-based global rate limiter shared across all download part threads. */
    private class SpeedLimiter {
        private var windowStartMs = SystemClock.elapsedRealtime()
        private var bytesInWindow = 0L

        @Synchronized
        fun consume(bytes: Int, limitBps: Long, shouldStop: () -> Boolean) {
            if (limitBps <= 0L) return
            while (!shouldStop()) {
                val now = SystemClock.elapsedRealtime()
                val elapsed = now - windowStartMs
                if (elapsed >= 1000L) {
                    windowStartMs = now
                    bytesInWindow = 0L
                }
                if (bytesInWindow + bytes <= limitBps) {
                    bytesInWindow += bytes
                    return
                }
                val sleepMs = (1000L - elapsed).coerceIn(10L, 60L)
                try {
                    Thread.sleep(sleepMs)
                } catch (_: InterruptedException) {
                    return
                }
            }
        }
    }

    private companion object {
        const val PREFS_NAME = "browsier_download_engine"
        const val KEY_ITEMS = "items"
        const val KEY_SPEED_LIMIT = "speed_limit_bps"
        const val KEY_WIFI_ONLY = "wifi_only"
        const val KEY_PARTS = "part_count"

        const val DEFAULT_PARTS = 4
        const val MIN_MULTIPART_BYTES = 262_144L // 256 KB
        const val BUFFER_SIZE = 16 * 1024
        const val CONNECT_TIMEOUT_MS = 15_000
        const val READ_TIMEOUT_MS = 30_000
        const val MAX_REDIRECTS = 10

        fun isHttpUrl(url: String): Boolean {
            val lower = url.lowercase(Locale.US)
            return lower.startsWith("http://") || lower.startsWith("https://")
        }

        fun parseContentRangeTotal(header: String?): Long {
            if (header.isNullOrBlank()) return -1L
            val slash = header.lastIndexOf('/')
            if (slash < 0 || slash == header.lastIndex) return -1L
            val totalPart = header.substring(slash + 1).trim()
            if (totalPart == "*") return -1L
            return totalPart.toLongOrNull() ?: -1L
        }

        fun sanitizeFileName(raw: String): String {
            val cleaned = raw
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
                .trim()
                .trimStart('.')
            if (cleaned.isEmpty()) return "download"
            return if (cleaned.length <= 120) cleaned else cleaned.take(120)
        }

        fun guessMimeType(name: String): String {
            val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
            if (ext.isEmpty()) return "application/octet-stream"
            return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }

        fun uniqueFile(dir: File, name: String): File {
            val candidate = File(dir, name)
            if (!candidate.exists()) return candidate
            val dot = name.lastIndexOf('.')
            val base = if (dot > 0) name.substring(0, dot) else name
            val ext = if (dot > 0) name.substring(dot) else ""
            var n = 1
            while (true) {
                val next = File(dir, "$base ($n)$ext")
                if (!next.exists()) return next
                n++
            }
        }
    }
}

/**
 * Foreground service that keeps active downloads alive with an ongoing notification.
 * Uses ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC on Android 10+/14+.
 */
class DownloadService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val summary = engine?.activeNotificationSummary()
            ?: DownloadEngine.NotificationSummary(0, 0L, 0L, 0L, "")
        val notification = buildNotification(this, summary)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: Throwable) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (summary.activeCount == 0) {
            stopForegroundCompat()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    private fun stopForegroundCompat() {
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun updateNotification() {
        val summary = engine?.activeNotificationSummary()
        if (summary == null || summary.activeCount == 0) {
            stopForegroundCompat()
            stopSelf()
            return
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        nm.notify(NOTIFICATION_ID, buildNotification(this, summary))
    }

    companion object {
        private const val CHANNEL_ID = "browsier_downloads"
        private const val NOTIFICATION_ID = 4041

        @Volatile private var engine: DownloadEngine? = null
        @Volatile private var instance: DownloadService? = null

        internal fun attach(downloadEngine: DownloadEngine) {
            engine = downloadEngine
        }

        internal fun start(context: Context) {
            val intent = Intent(context, DownloadService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        /** Only a running service is stopped; a starting one stops itself in onStartCommand. */
        internal fun stop(context: Context) {
            Handler(Looper.getMainLooper()).post { instance?.updateNotification() }
        }

        internal fun refreshNotification() {
            instance?.updateNotification()
        }

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Downloads",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Shows progress for active Browsier downloads"
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
        }

        private fun buildNotification(
            context: Context,
            summary: DownloadEngine.NotificationSummary
        ): Notification {
            val indeterminate = summary.totalBytes <= 0L
            val progress = if (indeterminate) {
                0
            } else {
                ((summary.doneBytes * 100L) / summary.totalBytes).toInt().coerceIn(0, 100)
            }
            val text = buildString {
                append(formatBytes(summary.doneBytes))
                if (summary.totalBytes > 0L) {
                    append(" / ")
                    append(formatBytes(summary.totalBytes))
                }
                if (summary.bytesPerSecond > 0L) {
                    append(" · ")
                    append(formatBytes(summary.bytesPerSecond))
                    append("/s")
                }
            }
            return Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(summary.title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setProgress(100, progress, indeterminate)
                .build()
        }

        private fun formatBytes(bytes: Long): String {
            val mb = bytes / 1_048_576.0
            return when {
                bytes < 1024L -> "$bytes B"
                bytes < 1_048_576L -> "${bytes / 1024L} KB"
                mb < 10.0 -> String.format(Locale.US, "%.1f MB", mb)
                else -> String.format(Locale.US, "%.0f MB", mb)
            }
        }
    }
}
