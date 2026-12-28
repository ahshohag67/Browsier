package app.browsier

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView

/**
 * A private window. It runs in its own process with its own cookie and storage folder,
 * saves no history or tabs, and wipes its web data when opened and closed. Android 9+.
 */
class PrivateActivity : MainActivity() {
    override val isPrivate: Boolean get() = true

    override fun onCreate(savedInstanceState: Bundle?) {
        if (Build.VERSION.SDK_INT >= 28 && !separated) {
            WebView.setDataDirectorySuffix("private")
            separated = true
        }
        wipe()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        super.onCreate(savedInstanceState)
    }

    override fun onDestroy() {
        WebView(this).apply { clearCache(true); destroy() }
        wipe()
        super.onDestroy()
    }

    private fun wipe() {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        WebStorage.getInstance().deleteAllData()
    }

    private companion object {
        var separated = false
    }
}
