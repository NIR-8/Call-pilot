package com.pickup.app

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/** Local-only imported audio library for announcement backing music. */
object AnnouncementMusic {
    private const val PREFS_KEY = "announcement_music_library"

    fun tracks(context: Context): List<Pair<Uri, String>> {
        val raw = Store.sp(context).getString(PREFS_KEY, "[]") ?: "[]"
        return try {
            val json = JSONArray(raw)
            (0 until json.length()).mapNotNull { i ->
                val item = json.optJSONObject(i) ?: return@mapNotNull null
                val uri = item.optString("uri")
                if (uri.isBlank()) null else Uri.parse(uri) to item.optString("name", "Announcement audio")
            }
        } catch (_: Exception) { emptyList() }
    }

    fun add(context: Context, uri: Uri, name: String) {
        val all = tracks(context).filterNot { it.first == uri }.toMutableList()
        all.add(uri to name)
        save(context, all)
        if (Store.sp(context).getString("announcement_music_selected", null) == null)
            Store.sp(context).edit().putString("announcement_music_selected", uri.toString()).apply()
    }

    fun remove(context: Context, uri: Uri) {
        val remaining = tracks(context).filterNot { it.first == uri }
        save(context, remaining)
        if (Store.sp(context).getString("announcement_music_selected", "") == uri.toString())
            Store.sp(context).edit().putString("announcement_music_selected", remaining.firstOrNull()?.first?.toString() ?: "").apply()
    }

    fun clear(context: Context) {
        tracks(context).forEach { try { context.contentResolver.releasePersistableUriPermission(it.first, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) { } }
        Store.sp(context).edit().putString(PREFS_KEY, "[]").putString("announcement_music_selected", "").apply()
    }

    fun select(context: Context, uri: Uri) {
        Store.sp(context).edit().putString("announcement_music_selected", uri.toString()).apply()
    }

    /** Mode 1 uses the selected track; mode 2 chooses a random library entry for each call. */
    fun choose(context: Context): Pair<Uri, String>? {
        val all = tracks(context)
        if (all.isEmpty()) return null
        return when (Store.sp(context).getInt("announcement_music_mode", 0)) {
            1 -> all.firstOrNull { it.first.toString() == Store.sp(context).getString("announcement_music_selected", "") } ?: all.first()
            2 -> all.random()
            else -> null
        }
    }

    private fun save(context: Context, tracks: List<Pair<Uri, String>>) {
        val json = JSONArray()
        tracks.forEach { (uri, name) -> json.put(JSONObject().put("uri", uri.toString()).put("name", name)) }
        Store.sp(context).edit().putString(PREFS_KEY, json.toString()).apply()
    }
}
