package app.browsier

import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import org.json.JSONTokener
import java.util.Locale

/** Reads the visible text of the current page with the phone's text-to-speech engine. */
internal class ReadAloud(private val activity: MainActivity) {
    private var tts: TextToSpeech? = null
    private var ready = false
    private var state = IDLE
    private var session = 0
    private var pendingText: String? = null
    private var lastId = ""
    private val handler = Handler(Looper.getMainLooper())

    private val progress = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = Unit

        override fun onDone(utteranceId: String?) = finished(utteranceId)

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) = finished(utteranceId)

        override fun onError(utteranceId: String?, errorCode: Int) = finished(utteranceId)

        private fun finished(utteranceId: String?) {
            handler.post {
                if (state == SPEAKING && utteranceId != null && utteranceId == lastId) {
                    state = IDLE
                    lastId = ""
                    session++
                }
            }
        }
    }

    fun toggle() {
        if (state != IDLE) {
            stop()
            return
        }
        val web = activity.currentWeb()
        if (web == null || activity.currentUrl().isEmpty()) return activity.toast("Open a web page first")
        val token = ++session
        state = EXTRACTING
        web.evaluateJavascript(EXTRACT, { raw ->
            if (token != session) return@evaluateJavascript
            val text = (runCatching { JSONTokener(raw).nextValue() }.getOrNull() as? String)
                ?.replace(Regex("\\s+"), " ")?.trim().orEmpty().take(MAX_CHARS)
            if (text.isEmpty()) {
                state = IDLE
                return@evaluateJavascript activity.toast("No readable text on this page")
            }
            if (ready && tts != null) {
                speak(text, token)
            } else {
                pendingText = text
                state = INITIALIZING
                ensureEngine()
            }
        })
    }

    fun stop() {
        session++
        state = IDLE
        pendingText = null
        lastId = ""
        runCatching { tts?.stop() }
    }

    fun shutdown() {
        stop()
        runCatching { tts?.shutdown() }
        tts = null
        ready = false
    }

    private fun ensureEngine() {
        if (tts != null) return
        var created: TextToSpeech? = null
        created = TextToSpeech(activity) { status ->
            handler.post {
                val engine = created
                if (status == TextToSpeech.SUCCESS && engine != null) {
                    var language = engine.setLanguage(Locale.getDefault())
                    if (language < TextToSpeech.LANG_AVAILABLE) language = engine.setLanguage(Locale.US)
                    if (language < TextToSpeech.LANG_AVAILABLE) {
                        runCatching { engine.shutdown() }
                        if (tts === engine) tts = null
                        ready = false
                        fail("Text to speech language is not available")
                        return@post
                    }
                    engine.setOnUtteranceProgressListener(progress)
                    ready = true
                    if (state == INITIALIZING) {
                        val text = pendingText
                        pendingText = null
                        if (text != null) speak(text, session)
                    }
                } else {
                    runCatching { engine?.shutdown() }
                    if (tts === engine) tts = null
                    ready = false
                    fail("Text to speech is not available")
                }
            }
        }
        tts = created
    }

    private fun fail(message: String) {
        if (state != INITIALIZING) return
        state = IDLE
        pendingText = null
        session++
        activity.toast(message)
    }

    private fun speak(text: String, token: Int) {
        if (token != session) return
        val engine = tts
        if (engine == null) {
            state = IDLE
            return
        }
        val limit = (TextToSpeech.getMaxSpeechInputLength() - 100).coerceAtLeast(500)
        val parts = split(text, limit)
        if (parts.isEmpty()) {
            state = IDLE
            return activity.toast("No readable text on this page")
        }
        state = SPEAKING
        lastId = "browsier-$token-${parts.lastIndex}"
        parts.forEachIndexed { i, part ->
            val queue = if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val result = engine.speak(part, queue, null, "browsier-$token-$i")
            if (result == TextToSpeech.ERROR) {
                stop()
                activity.toast("Could not read this page")
                return
            }
        }
    }

    private fun split(text: String, max: Int): List<String> {
        val out = ArrayList<String>()
        var start = 0
        while (start < text.length) {
            var end = minOf(start + max, text.length)
            if (end < text.length) {
                val cut = text.lastIndexOfAny(charArrayOf('.', '!', '?', ';', ':', ',', ' '), end - 1)
                if (cut > start + max / 2) end = cut + 1
            }
            val part = text.substring(start, end).trim()
            if (part.isNotEmpty()) out += part
            start = end
        }
        return out
    }

    private companion object {
        const val IDLE = 0
        const val EXTRACTING = 1
        const val INITIALIZING = 2
        const val SPEAKING = 3
        const val MAX_CHARS = 120_000
        const val EXTRACT = "(function(){try{var b=document.body;if(!b)return '';var t=b.innerText||b.textContent||'';return t.slice(0," + MAX_CHARS + ");}catch(e){return '';}})()"
    }
}
