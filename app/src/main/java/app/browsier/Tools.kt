package app.browsier

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.print.PrintAttributes
import android.print.PrintManager
import android.provider.MediaStore
import android.speech.RecognizerIntent
import android.view.PixelCopy
import android.webkit.WebView
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal const val SCREENSHOT_PERMISSION_REQUEST = 95
internal const val VOICE_REQUEST = 96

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

fun MainActivity.takeScreenshot() {
    val web = currentWeb()
    if (web == null || currentUrl().isEmpty() || web.width == 0 || web.height == 0) {
        return toast("Open a web page first")
    }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
        checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
        requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), SCREENSHOT_PERMISSION_REQUEST)
        return
    }
    // Wait for the menu and dock to slide away so they are not in the picture.
    web.postDelayed({
        if (!isFinishing && !isDestroyed && web === currentWeb()) captureScreenshot(web)
    }, 460)
}

internal fun MainActivity.screenshotPermissionResult(granted: Boolean) {
    if (!granted) return toast("Storage permission is needed to save screenshots")
    val web = currentWeb()
    if (web == null || currentUrl().isEmpty()) return toast("Open a web page first")
    web.postDelayed({
        if (!isFinishing && !isDestroyed && web === currentWeb()) captureScreenshot(web)
    }, 100)
}

private fun MainActivity.captureScreenshot(web: WebView) {
    val loc = IntArray(2)
    web.getLocationInWindow(loc)
    val decor = window.decorView
    val src = Rect(loc[0], loc[1], loc[0] + web.width, loc[1] + web.height)
    val visible = Rect(0, 0, decor.width, decor.height)
    if (!src.intersect(visible) || src.width() <= 0 || src.height() <= 0) {
        drawScreenshot(web)
        return
    }
    val bitmap = runCatching { Bitmap.createBitmap(src.width(), src.height(), Bitmap.Config.ARGB_8888) }.getOrNull()
    if (bitmap == null) {
        drawScreenshot(web)
        return
    }
    val requested = runCatching {
        PixelCopy.request(window, src, bitmap, { result ->
            if (result == PixelCopy.SUCCESS) saveScreenshot(bitmap) else {
                bitmap.recycle()
                drawScreenshot(web)
            }
        }, Handler(Looper.getMainLooper()))
        true
    }.getOrDefault(false)
    if (!requested) {
        bitmap.recycle()
        drawScreenshot(web)
    }
}

private fun MainActivity.drawScreenshot(web: WebView) {
    val bitmap = runCatching {
        val bmp = Bitmap.createBitmap(web.width, web.height, Bitmap.Config.ARGB_8888)
        web.draw(Canvas(bmp))
        bmp
    }.getOrNull()
    if (bitmap == null) return toast("Could not take screenshot")
    saveScreenshot(bitmap)
}

private fun MainActivity.saveScreenshot(bitmap: Bitmap) {
    val name = "Browsier_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.png"
    Thread {
        val ok = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) saveToMediaStore(name, bitmap)
            else saveToPictures(name, bitmap)
        }.getOrDefault(false)
        bitmap.recycle()
        runOnUiThread {
            if (!isFinishing && !isDestroyed) toast(if (ok) "Screenshot saved" else "Could not save screenshot")
        }
    }.start()
}

private fun MainActivity.saveToMediaStore(name: String, bitmap: Bitmap): Boolean {
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name)
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Browsier")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
    val ok = runCatching {
        contentResolver.openOutputStream(uri)?.use { out ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) error("compress failed")
        } ?: error("no stream")
    }.isSuccess
    if (!ok) {
        runCatching { contentResolver.delete(uri, null, null) }
        return false
    }
    val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
    contentResolver.update(uri, done, null, null)
    return true
}

@Suppress("DEPRECATION")
private fun MainActivity.saveToPictures(name: String, bitmap: Bitmap): Boolean {
    val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Browsier")
    if (!dir.exists() && !dir.mkdirs()) return false
    val file = File(dir, name)
    val ok = FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    if (ok) MediaScannerConnection.scanFile(applicationContext, arrayOf(file.absolutePath), arrayOf("image/png"), null)
    return ok
}

fun MainActivity.voiceSearch() {
    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_PROMPT, "Search or say a web address")
    expectingExternal = true
    try {
        @Suppress("DEPRECATION")
        startActivityForResult(intent, VOICE_REQUEST)
    } catch (e: ActivityNotFoundException) {
        expectingExternal = false
        toast("No speech recognition app is available")
    } catch (e: SecurityException) {
        expectingExternal = false
        toast("No speech recognition app is available")
    }
}

internal fun MainActivity.finishVoiceSearch(resultCode: Int, data: Intent?) {
    if (resultCode != android.app.Activity.RESULT_OK || data == null) return
    val text = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim().orEmpty()
    if (text.isEmpty()) return
    load(text)
}
