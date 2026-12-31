package com.pickup.app

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/** Local-only imported audio library for announcement backing music. */
object AnnouncementMusic {
    private const val PREFS_KEY = "announcement_music_library"

    fun tracks(context: Context): List<Pair<Uri, String>> = builtIn(context) + imported(context)

    /** Tones shipped with the app: res/raw/tone1, tone2, tone3. Missing files are skipped. */
    private fun builtIn(context: Context) = (1..3).mapNotNull { i ->
        val id = context.resources.getIdentifier("tone$i", "raw", context.packageName)
        if (id == 0) null else Uri.parse("android.resource://${context.packageName}/raw/tone$i") to "CallPilot tone $i"
    }

    private fun imported(context: Context): List<Pair<Uri, String>> {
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
        val all = imported(context).filterNot { it.first == uri }.toMutableList()
        all.add(uri to name)
        save(context, all)
        if (Store.sp(context).getString("announcement_music_selected", null) == null)
            Store.sp(context).edit().putString("announcement_music_selected", uri.toString()).apply()
    }

    fun remove(context: Context, uri: Uri) {
        val remaining = imported(context).filterNot { it.first == uri }
        save(context, remaining)
        if (Store.sp(context).getString("announcement_music_selected", "") == uri.toString())
            Store.sp(context).edit().putString("announcement_music_selected", remaining.firstOrNull()?.first?.toString() ?: "").apply()
    }

    fun clear(context: Context) {
        imported(context).forEach { try { context.contentResolver.releasePersistableUriPermission(it.first, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) { } }
        Store.sp(context).edit().putString(PREFS_KEY, "[]").putString("announcement_music_selected", "").apply()
    }

    fun select(context: Context, uri: Uri) {
        Store.sp(context).edit().putString("announcement_music_selected", uri.toString()).apply()
    }

    /** Mode 1 uses the selected track; mode 2 chooses a random library entry for each call. */
    fun choose(context: Context): Pair<Uri, String>? {
        val all = tracks(context)
        if (all.isEmpty()) return chime(context)
        return when (Store.sp(context).getInt("announcement_music_mode", 0)) {
            1 -> all.firstOrNull { it.first.toString() == Store.sp(context).getString("announcement_music_selected", "") } ?: all.first()
            2 -> all.random()
            else -> chime(context)
        }
    }

    /** CallPilot's own ringtone, generated on the phone, so the system default is never needed. */
    fun chime(context: Context): Pair<Uri, String>? = try {
        val file = java.io.File(context.filesDir, "callpilot_chime.wav")
        if (file.length() < 1000L) writeChime(file)
        Uri.fromFile(file) to "CallPilot chime"
    } catch (_: Exception) { null }

    /** Two soft notes and a pause (2 seconds, 16-bit mono WAV); the player loops it. */
    private fun writeChime(file: java.io.File) {
        val rate = 22050
        val samples = rate * 2
        val data = java.nio.ByteBuffer.allocate(44 + samples * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        data.put("RIFF".toByteArray()).putInt(36 + samples * 2).put("WAVEfmt ".toByteArray())
        data.putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        data.put("data".toByteArray()).putInt(samples * 2)
        val note = rate * 2 / 5
        for (i in 0 until samples) {
            val value = if (i < note * 2) {
                val hz = if (i < note) 880.0 else 1174.7
                val fade = 1.0 - (i % note).toDouble() / note
                val attack = minOf(1.0, (i % note) / 200.0)
                Math.sin(2 * Math.PI * hz * i / rate) * fade * attack * 0.8
            } else 0.0
            data.putShort((value * Short.MAX_VALUE).toInt().toShort())
        }
        file.writeBytes(data.array())
    }

    private fun save(context: Context, tracks: List<Pair<Uri, String>>) {
        val json = JSONArray()
        tracks.forEach { (uri, name) -> json.put(JSONObject().put("uri", uri.toString()).put("name", name)) }
        Store.sp(context).edit().putString(PREFS_KEY, json.toString()).apply()
    }
}
