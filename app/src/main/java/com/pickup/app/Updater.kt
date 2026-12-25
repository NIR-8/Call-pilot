package com.pickup.app

import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Looks for a newer GitHub release (rarely) and opens its APK download in the browser. Never installs anything itself. */
object Updater {
    private const val CH = "pickup_update"
    @Volatile private var dialogOpen = false

    fun installedCode(c: Context): Long = try { c.packageManager.getPackageInfo(c.packageName, 0).longVersionCode } catch (e: Exception) { 0L }
    fun installedName(c: Context): String = try { c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "" } catch (e: Exception) { "" }
    fun available(c: Context): Boolean = Store.sp(c).getLong("upd_code", 0L) > installedCode(c)

    /** True when the once-a-day background look is due and the internet may be used. */
    fun due(c: Context): Boolean = Net.usable(c) && System.currentTimeMillis() - Store.sp(c).getLong("upd_checked", 0L) >= 24 * 3600_000L

    /** Prefer the public signed-APK feed; retain GitHub Releases as a migration fallback. */
    private fun fetch(c: Context): Boolean {
        val sp = Store.sp(c)
        val fromFeed = try {
            val con = URL("https://nir8-releases.tvk-manojkumar.workers.dev/call-pilot/latest.json").openConnection() as HttpURLConnection
            try {
                con.connectTimeout = 12000; con.readTimeout = 12000
                if (con.responseCode != 200) throw IllegalStateException("Feed HTTP " + con.responseCode)
                val j = JSONObject(con.inputStream.bufferedReader().use { it.readText() })
                if (j.optString("app") != "call-pilot") throw IllegalStateException("wrong app feed")
                val code = j.optLong("versionCode", 0L)
                val version = j.optString("version")
                val apk = j.optString("apkUrl")
                val parsed = URL(apk)
                if (code < 1L || version.isBlank() || parsed.protocol != "https" ||
                    parsed.host != "nir8-releases.tvk-manojkumar.workers.dev" ||
                    !parsed.path.startsWith("/call-pilot/")) throw IllegalStateException("invalid release manifest")
                sp.edit().putLong("upd_checked", System.currentTimeMillis()).putLong("upd_code", code)
                    .putString("upd_name", "CallPilot $version · Released " + j.optString("releaseDate"))
                    .putString("upd_url", apk).apply()
                code > installedCode(c)
            } finally { con.disconnect() }
        } catch (_: Exception) { null }
        if (fromFeed != null) return fromFeed

        val con = URL("https://api.github.com/repos/" + Cfg.REPO + "/releases/latest").openConnection() as HttpURLConnection
        try {
            con.connectTimeout = 15000; con.readTimeout = 15000
            con.setRequestProperty("Accept", "application/vnd.github+json")
            if (con.responseCode != 200) throw IllegalStateException("HTTP " + con.responseCode)
            val j = JSONObject(con.inputStream.bufferedReader().use { it.readText() })
            val n = j.getString("tag_name").substringAfterLast('-').toIntOrNull() ?: throw IllegalStateException("bad tag")
            val assets = j.getJSONArray("assets")
            var url = ""
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.getString("name").endsWith(".apk")) { url = a.getString("browser_download_url"); break }
            }
            if (url.isEmpty()) throw IllegalStateException("no apk")
            val code = 1000L + n
            sp.edit().putLong("upd_checked", System.currentTimeMillis()).putLong("upd_code", code)
                .putString("upd_name", j.optString("name", "CallPilot APK " + n)).putString("upd_url", url).apply()
            return code > installedCode(c)
        } finally { con.disconnect() }
    }

    /** App opened: ask about a known update, and look for a new one at most every 6 hours. */
    fun autoCheck(a: Activity) {
        val sp = Store.sp(a)
        if (available(a) && sp.getLong("upd_snooze", 0L) != sp.getLong("upd_code", 0L)) { showDialog(a); return }
        if (!Net.usable(a) || System.currentTimeMillis() - sp.getLong("upd_checked", 0L) < 6 * 3600_000L) return
        Thread {
            try {
                if (fetch(a) && sp.getLong("upd_snooze", 0L) != sp.getLong("upd_code", 0L)) a.runOnUiThread { if (!a.isFinishing) showDialog(a) }
            } catch (e: Exception) { }
        }.start()
    }

    /** "Check for updates" button. */
    fun checkNow(a: Activity) {
        if (Net.offline(a)) { Toast.makeText(a, "Offline mode is on", Toast.LENGTH_SHORT).show(); return }
        Toast.makeText(a, "Checking for updates...", Toast.LENGTH_SHORT).show()
        Thread {
            val r: Boolean? = try { fetch(a) } catch (e: Exception) { null }
            a.runOnUiThread {
                if (!a.isFinishing) {
                    when (r) {
                        true -> showDialog(a)
                        false -> Toast.makeText(a, "You already have the latest version", Toast.LENGTH_SHORT).show()
                        null -> Toast.makeText(a, "Could not check for updates. Check your internet connection and try again.", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }.start()
    }

    /** Heartbeat, at most once a day: post a notification when a new release appears. */
    fun backgroundCheck(c: Context) {
        try {
            if (!due(c)) return
            val sp = Store.sp(c)
            if (!fetch(c)) return
            val code = sp.getLong("upd_code", 0L)
            if (sp.getLong("upd_notified", 0L) == code) return
            sp.edit().putLong("upd_notified", code).apply()
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH, "App updates", NotificationManager.IMPORTANCE_LOW))
            val pi = PendingIntent.getActivity(c, 77, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            nm.notify(77, NotificationCompat.Builder(c, CH).setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("CallPilot update available").setContentText((sp.getString("upd_name", "") ?: "") + " - tap to download")
                .setContentIntent(pi).setAutoCancel(true).build())
        } catch (e: Exception) { }
    }

    fun showDialog(a: Activity) {
        if (dialogOpen) return
        val sp = Store.sp(a)
        val code = sp.getLong("upd_code", 0L)
        val url = sp.getString("upd_url", "") ?: ""
        if (url.isEmpty()) return
        dialogOpen = true
        AlertDialog.Builder(a).setTitle("Update available")
            .setMessage((sp.getString("upd_name", "A new version") ?: "A new version") + " is ready. Download it, then open the file to install. Your settings are kept.")
            .setPositiveButton("Download") { _, _ ->
                sp.edit().putLong("upd_snooze", code).apply()
                try { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (e: Exception) { Toast.makeText(a, "No browser found", Toast.LENGTH_SHORT).show() }
            }
            .setNegativeButton("Later") { _, _ -> sp.edit().putLong("upd_snooze", code).apply() }
            .setOnCancelListener { sp.edit().putLong("upd_snooze", code).apply() }
            .setOnDismissListener { dialogOpen = false }
            .show()
    }
}
