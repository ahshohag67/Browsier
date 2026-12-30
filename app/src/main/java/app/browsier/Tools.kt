package app.browsier

import android.print.PrintAttributes
import android.print.PrintManager

/** Tools that work on the page that is open right now. */
fun MainActivity.saveAsPdf() {
    val web = currentWeb()
    if (web == null || currentUrl().isEmpty()) return toast("Open a web page first")
    val name = currentTitle().ifEmpty { "Browsier page" }.take(60)
    val manager = getSystemService(PrintManager::class.java)
    expectingExternal = true
    val started = runCatching {
        manager.print(name, web.createPrintDocumentAdapter(name), PrintAttributes.Builder().build())
    }.isSuccess
    if (!started) {
        expectingExternal = false
        toast("Could not open print")
    }
}
