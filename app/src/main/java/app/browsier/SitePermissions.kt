package app.browsier

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest

/** Asks before a site may use the camera, microphone, location or protected media. */
class SitePermissions(private val activity: Activity, private val store: Store) {
    private var waiting: ((Boolean) -> Unit)? = null

    fun request(request: PermissionRequest) {
        val kinds = request.resources.filter { it in NAMES }
        if (kinds.isEmpty()) return request.deny()
        val android = kinds.mapNotNull {
            when (it) {
                PermissionRequest.RESOURCE_VIDEO_CAPTURE -> Manifest.permission.CAMERA
                PermissionRequest.RESOURCE_AUDIO_CAPTURE -> Manifest.permission.RECORD_AUDIO
                else -> null
            }
        }
        ask(request.origin.toString(), kinds.map { NAMES.getValue(it) }, android) { allowed ->
            if (allowed) request.grant(kinds.toTypedArray()) else request.deny()
        }
    }

    fun location(origin: String, callback: GeolocationPermissions.Callback) {
        val android = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        ask(origin, listOf("location"), android) { callback.invoke(origin, it, false) }
    }

    private fun ask(origin: String, names: List<String>, android: List<String>, done: (Boolean) -> Unit) {
        val answers = names.map { store.permission(origin, it) }
        if (answers.any { it == false }) return done(false)
        if (answers.all { it == true }) return system(android, done)
        fun answer(allow: Boolean) {
            names.forEach { store.setPermission(origin, it, allow) }
            if (allow) system(android, done) else done(false)
        }
        AlertDialog.Builder(activity)
            .setTitle(origin)
            .setMessage("Allow this site to use your ${names.joinToString(" and ")}?")
            .setPositiveButton("Allow") { _, _ -> answer(true) }
            .setNegativeButton("Block") { _, _ -> answer(false) }
            .setOnCancelListener { done(false) }
            .show()
    }

    /** Android's own permission for Browsier itself. */
    private fun system(permissions: List<String>, done: (Boolean) -> Unit) {
        val missing = permissions.filter { activity.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) return done(true)
        waiting?.invoke(false)
        waiting = done
        activity.requestPermissions(missing.toTypedArray(), REQUEST)
    }

    fun result(requestCode: Int, results: IntArray) {
        if (requestCode != REQUEST) return
        // Approximate location alone is enough for location requests.
        waiting?.invoke(results.any { it == PackageManager.PERMISSION_GRANTED })
        waiting = null
    }

    private companion object {
        const val REQUEST = 91
        val NAMES = mapOf(
            PermissionRequest.RESOURCE_VIDEO_CAPTURE to "camera",
            PermissionRequest.RESOURCE_AUDIO_CAPTURE to "microphone",
            PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID to "protected media"
        )
    }
}
