package com.pickup.app

import android.content.Context
import java.text.SimpleDateFormat
import java.util.*

/** Small settings / VIP list / schedules / activity log helper. */
object Store {
    fun sp(c: Context) = c.getSharedPreferences("pickup", 0)
    fun key(number: String) = number.filter { it.isDigit() }.takeLast(10)
    fun flag(c: Context, name: String, def: Boolean) = sp(c).getBoolean(name, def)
    fun text(c: Context, name: String, def: String): String =
        sp(c).getString(name, null)?.takeIf { it.isNotBlank() } ?: def

    /**
     * Greeting names are opt-in. The saved contact name is never used in a reply, because
     * saved names are often a surname or nickname ("Shetty") and would sound rude to an elder.
     * Only a number with a greeting name set here (for example "Shetty Sir") is greeted by name.
     */
    fun greetings(c: Context): List<Pair<String, String>> =
        (sp(c).getString("greet_names", "") ?: "").split("\n").filter { it.contains("|") }
            .map { it.substringBefore("|") to it.substringAfter("|") }

    fun greetingFor(c: Context, number: String): String? {
        val k = key(number)
        if (k.isEmpty()) return null
        return greetings(c).firstOrNull { it.first == k }?.second?.trim()?.takeIf { it.isNotBlank() }
    }

    fun setGreeting(c: Context, number: String, name: String) {
        val k = key(number)
        if (k.isEmpty()) return
        val clean = name.replace("\n", " ").replace("|", " ").trim()
        val l = greetings(c).filter { it.first != k } + (if (clean.isBlank()) emptyList() else listOf(k to clean))
        sp(c).edit().putString("greet_names", l.joinToString("\n") { "${it.first}|${it.second}" }).apply()
    }

    fun removeGreeting(c: Context, k: String) = setGreeting(c, k, "")

    /**
     * Personalize every automatic courtesy SMS.
     * Custom messages may use {name}, {caller}, and {situation}. The greeting is neutral
     * ("Hello,") unless the number has a greeting name set by the user.
     */
    fun personalizedReply(c: Context, number: String, situation: String, template: String): String {
        val greet = greetingFor(c, number)
        val firstName = greet.orEmpty()
        val context = when (situation) {
            "busy_line" -> "already on another call"
            "busy" -> "temporarily busy"
            "sleeping" -> "resting"
            "schedule" -> "unavailable during the current schedule"
            "vip" -> "currently unavailable"
            else -> "unavailable right now"
        }
        var body = template.trim()
            .replace("{name}", greet ?: "there", ignoreCase = true)
            .replace("{caller}", greet ?: "there", ignoreCase = true)
            .replace("{situation}", context, ignoreCase = true)
        if (body.isBlank()) body = "I'm unavailable right now, but I'll get back to you as soon as I can."
        val hasPersonalizationToken = template.contains("{name}", true) ||
            template.contains("{caller}", true) || template.contains("{situation}", true)
        if (hasPersonalizationToken) return body
        // Don't greet twice: put the name into a greeting the template already has.
        val opening = Regex("^(hi|hey|hello)\\s*[,!]", RegexOption.IGNORE_CASE).find(body)
        if (opening != null) return if (firstName.isBlank()) body
            else "${opening.groupValues[1]} $firstName," + body.substring(opening.range.last + 1)
        // Never prefix an English greeting to a Hindi, Telugu, Kannada or Tamil text.
        if (body.any { it.isLetter() && it.code > 0x024F }) return body
        val greeting = if (firstName.isNotBlank()) "Hi $firstName," else "Hello,"
        return "$greeting $body"
    }

    fun vips(c: Context): List<Pair<String, String>> =
        (sp(c).getString("vips", "") ?: "").split("\n").filter { it.contains("|") }
            .map { it.substringBefore("|") to it.substringAfter("|") }

    /** Read membership directly from Android Contacts groups; no duplicate lists inside Pickup. */
    private fun inContactsGroup(c: Context, number: String, acceptedTitles: Set<String>): Boolean {
        val wanted = key(number)
        if (wanted.isEmpty()) return false
        return try {
            val groupIds = mutableListOf<String>()
            c.contentResolver.query(android.provider.ContactsContract.Groups.CONTENT_URI,
                arrayOf(android.provider.ContactsContract.Groups._ID, android.provider.ContactsContract.Groups.TITLE),
                "${android.provider.ContactsContract.Groups.DELETED}=0", null, null)?.use { cur ->
                val idCol = cur.getColumnIndex(android.provider.ContactsContract.Groups._ID)
                val titleCol = cur.getColumnIndex(android.provider.ContactsContract.Groups.TITLE)
                while (cur.moveToNext()) {
                    val title = cur.getString(titleCol)?.trim()?.lowercase(Locale.ROOT).orEmpty()
                    if (title in acceptedTitles) groupIds.add(cur.getString(idCol))
                }
            }
            if (groupIds.isEmpty()) return false
            val groupMarks = groupIds.joinToString(",") { "?" }
            val contactIds = linkedSetOf<String>()
            c.contentResolver.query(android.provider.ContactsContract.Data.CONTENT_URI,
                arrayOf(android.provider.ContactsContract.Data.CONTACT_ID),
                "${android.provider.ContactsContract.Data.MIMETYPE}=? AND ${android.provider.ContactsContract.CommonDataKinds.GroupMembership.GROUP_ROW_ID} IN ($groupMarks)",
                arrayOf(android.provider.ContactsContract.CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE) + groupIds.toTypedArray(), null)?.use { cur ->
                while (cur.moveToNext()) cur.getString(0)?.let { contactIds.add(it) }
            }
            if (contactIds.isEmpty()) return false
            val marks = contactIds.joinToString(",") { "?" }
            var found = false
            c.contentResolver.query(android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER),
                "${android.provider.ContactsContract.CommonDataKinds.Phone.CONTACT_ID} IN ($marks)",
                contactIds.toTypedArray(), null)?.use { cur ->
                while (cur.moveToNext()) {
                    if (key(cur.getString(0).orEmpty()) == wanted) { found = true; break }
                }
            }
            found
        } catch (_: Exception) { false }
    }

    // VIP and coworker membership is managed in Pickup itself, not inferred from OEM-specific
    // Contacts groups/labels (which are inconsistent across Google Contacts and manufacturers).
    fun isVip(c: Context, number: String): Boolean {
        val wanted = key(number)
        return wanted.isNotEmpty() && vips(c).any { key(it.first) == wanted }
    }
    fun isCoworker(c: Context, number: String): Boolean {
        val wanted = key(number)
        return wanted.isNotEmpty() && coworkers(c).any { key(it.first) == wanted }
    }

    private fun saveVips(c: Context, l: List<Pair<String, String>>) =
        sp(c).edit().putString("vips", l.joinToString("\n") { "${it.first}|${it.second}" }).apply()

    fun addVip(c: Context, number: String, name: String) {
        val k = key(number)
        if (k.isEmpty()) return
        saveVips(c, vips(c).filter { it.first != k } + (k to name.replace("\n", " ")))
    }

    fun removeVip(c: Context, k: String) = saveVips(c, vips(c).filter { it.first != k })
    /** Coworker contacts receive the playful auto-replies instead of the normal courtesy texts. */
    fun coworkers(c: Context): List<Pair<String, String>> =
        (sp(c).getString("coworkers", "") ?: "").split("\n").filter { it.contains("|") }
            .map { it.substringBefore("|") to it.substringAfter("|") }

    fun addCoworker(c: Context, number: String, name: String) {
        val k = key(number)
        if (k.isEmpty()) return
        val l = coworkers(c).filter { it.first != k } + (k to name.replace("\n", " "))
        sp(c).edit().putString("coworkers", l.joinToString("\n") { "${it.first}|${it.second}" }).apply()
    }

    fun removeCoworker(c: Context, k: String) {
        sp(c).edit().putString("coworkers", coworkers(c).filter { it.first != k }
            .joinToString("\n") { "${it.first}|${it.second}" }).apply()
    }

    /** Pick a fresh light-hearted coworker reply, with a clear status note in parentheses. */
    fun coworkerReply(c: Context, situation: String): String {
        val choices = when (situation) {
            "silent" -> listOf(
                "He may be trekking through the Himalayas with his phone taking a dip in the sea. (Phone is in silent/vibrate mode; will call you when noticed.)",
                "Currently exploring a signal-free corner of planet Earth. (Phone is in silent/vibrate mode; will call you when noticed.)",
                "Possibly on Mars. The network there is still a work in progress. (Phone is in silent/vibrate mode; will call you when noticed.)",
                "He has temporarily misplaced himself somewhere between airplane mode and the universe. (Phone is in silent/vibrate mode; will call you when noticed.)",
                "Last seen negotiating with a mountain for one bar of signal. (Phone is in silent/vibrate mode; will call you when noticed.)"
            )
            "busy" -> listOf(
                "He is currently trapped in a meeting that may qualify as a geological era. (Busy mode is enabled; will call you when free.)",
                "He is occupied saving the planet, or possibly just finishing a call. (Busy mode is enabled; will get back to you.)",
                "Please hold your horses; his calendar has declared independence. (Busy mode is enabled; will call you when available.)",
                "He is somewhere between a deadline and another dimension. (Busy mode is enabled; will get back to you.)",
                "He is temporarily out of office, orbit, and immediate availability. (Busy mode is enabled; will call you later.)"
            )
            else -> listOf(
                "He might be in the Himalayas, leaving his mobile in sea water, or somewhere on Earth where signals don't reach. (Missed your call; will call you when back in range.)",
                "He may have gone to Mars. The return shuttle has no confirmed schedule. (Missed your call; will get back to you.)",
                "Last spotted searching for network bars at the edge of civilization. (Missed your call; will call you when he sees this.)",
                "He is probably on an undercover mission in a no-signal zone. (Missed your call; will get back to you.)",
                "His phone and he are currently having separate adventures. (Missed your call; will call you when reunited.)",
                "He may be negotiating with the Himalayas, the ocean, or an exceptionally stubborn mobile tower. (Missed your call; will call you when reachable.)"
            )
        }
        return choices.random()
    }


    /** True if this caller already called within windowMs. Also records this call. */
    fun seenRecently(c: Context, k: String, windowMs: Long): Boolean {
        if (k.isEmpty()) return false
        val now = System.currentTimeMillis()
        val entries = (sp(c).getString("recent", "") ?: "").split(",").filter { it.contains(":") }
            .map { it.substringBefore(":") to (it.substringAfter(":").toLongOrNull() ?: 0L) }
            .filter { now - it.second < 10 * 60_000L }
        val hit = entries.any { it.first == k && now - it.second < windowMs }
        val updated = (listOf(k to now) + entries).take(10)
        sp(c).edit().putString("recent", updated.joinToString(",") { "${it.first}:${it.second}" }).apply()
        return hit
    }

    /** Mark a call already handled by CallScreeningService so the call-log fallback cannot send a second SMS. */
    fun markScreened(c: Context, number: String) {
        val p = sp(c)
        val k = key(number)
        if (k.isNotEmpty()) {
            val now = System.currentTimeMillis()
            val pendingNumber = p.getString("miss_pending_number", "").orEmpty()
            val pendingSince = p.getLong("miss_pending_since", 0L)
            val callSince = if (key(pendingNumber) == k && pendingSince > 0L) pendingSince else now
            p.edit().putString("miss_screened_key", k)
                .putLong("miss_screened_since", callSince)
                .putLong("miss_screened_at", now).apply()
        }
    }

    fun wasScreened(c: Context, number: String, since: Long): Boolean {
        val p = sp(c)
        val markedAt = p.getLong("miss_screened_at", 0L)
        val screenedSince = p.getLong("miss_screened_since", markedAt)
        val k = key(number)
        val now = System.currentTimeMillis()
        val match = k.isNotEmpty() && p.getString("miss_screened_key", "") == k &&
            screenedSince >= since - 15_000L && screenedSince <= since + 15_000L &&
            markedAt <= now + 5_000L && now - markedAt <= 3 * 60_000L
        if (match) p.edit().remove("miss_screened_key").remove("miss_screened_since").remove("miss_screened_at").apply()
        return match
    }

    /** Remember which SIM received the latest call so the SMS reply can go out from the same SIM. */
    /** Remember the SIM per caller; one global last-used SIM is wrong when callers use different SIMs. */
    fun rememberSub(c: Context, k: String, id: Int) {
        if (k.isEmpty()) return
        synchronized(this) {
            val now = System.currentTimeMillis()
            val entries = (sp(c).getString("sub_map", "") ?: "").split("\n").mapNotNull { line ->
                val p = line.split(":")
                if (p.size == 3) {
                    val at = p[2].toLongOrNull() ?: 0L
                    val sub = p[1].toIntOrNull()
                    if (sub != null && now - at < 7L * 24 * 60 * 60 * 1000) Triple(p[0], sub, at) else null
                } else null
            }.filterNot { it.first == k }
            val updated = (entries + Triple(k, id, now)).takeLast(100)
            sp(c).edit().putString("sub_map", updated.joinToString("\n") { "${it.first}:${it.second}:${it.third}" }).apply()
        }
    }

    fun subFor(c: Context, number: String): Int? {
        val k = key(number)
        if (k.isEmpty()) return null
        val now = System.currentTimeMillis()
        val mapped = (sp(c).getString("sub_map", "") ?: "").split("\n").firstNotNullOfOrNull { line ->
            val p = line.split(":")
            if (p.size == 3 && p[0] == k && (p[2].toLongOrNull() ?: 0L) > now - 7L * 24 * 60 * 60 * 1000) p[1].toIntOrNull() else null
        }
        if (mapped != null) return mapped
        // Preserve the last caller's SIM choice from versions that stored a single entry.
        val legacy = sp(c).getString("sub", "") ?: ""
        return if (legacy.startsWith("$k:")) legacy.substringAfter(":").toIntOrNull() else null
    }

    val defStart = intArrayOf(0, 23 * 60, 6 * 60, 14 * 60, 22 * 60, 10 * 60)
    val defEnd = intArrayOf(0, 7 * 60, 14 * 60, 22 * 60, 6 * 60, 18 * 60)
    fun busyUntil(c: Context): Long = sp(c).getLong("busy_until", 0L)

    fun scheduleName(c: Context, i: Int): String =
        sp(c).getString("s${i}_name", "")?.takeIf { it.isNotBlank() } ?: when (i) { 1 -> "Sleeping"; 2 -> "Shift A"; 3 -> "Shift B"; 4 -> "Shift C"; else -> "Custom" }

    /** When the currently active window of schedule i ends (millis). Only meaningful while it is active. */
    fun scheduleEnd(c: Context, i: Int): Long {
        val now = Calendar.getInstance().let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }
        val s = sp(c).getInt("s${i}_start", defStart[i]); val e = sp(c).getInt("s${i}_end", defEnd[i])
        val end = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, e / 60); set(Calendar.MINUTE, e % 60); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        if (s > e && now >= s) end.add(Calendar.DAY_OF_YEAR, 1)
        return end.timeInMillis
    }

    /** The next schedule window that has not started yet (within a week): schedule number and start time, or null. */
    fun nextSchedule(c: Context): Pair<Int, Long>? {
        var best: Pair<Int, Long>? = null
        val now = System.currentTimeMillis()
        for (i in 1..5) {
            if (!flag(c, "s${i}_on", false)) continue
            val days = sp(c).getInt("s${i}_days", 127)
            val s = sp(c).getInt("s${i}_start", defStart[i]); val e = sp(c).getInt("s${i}_end", defEnd[i])
            if (s == e) continue
            for (d in 0..7) {
                val cal = Calendar.getInstance().apply {
                    add(Calendar.DAY_OF_YEAR, d); set(Calendar.HOUR_OF_DAY, s / 60); set(Calendar.MINUTE, s % 60); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                }
                val dow = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7
                if (((days shr dow) and 1) == 1 && cal.timeInMillis > now) {
                    val b = best
                    if (b == null || cal.timeInMillis < b.second) best = i to cal.timeInMillis
                    break
                }
            }
        }
        return best
    }

    /** Number (1..5) of the weekly schedule active right now (day + time window, overnight windows supported), or null. */
    fun activeSchedule(c: Context): Int? {
        normalizeShifts(c)
        val cal = Calendar.getInstance()
        val now = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val today = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7   // Monday = 0 ... Sunday = 6
        val yesterday = (today + 6) % 7
        for (i in 1..5) {
            if (!flag(c, "s${i}_on", false)) continue
            val days = sp(c).getInt("s${i}_days", 127)
            val s = sp(c).getInt("s${i}_start", defStart[i])
            val e = sp(c).getInt("s${i}_end", defEnd[i])
            val onToday = ((days shr today) and 1) == 1
            val onYesterday = ((days shr yesterday) and 1) == 1
            val inside = if (s <= e) (onToday && now >= s && now < e) else ((onToday && now >= s) || (onYesterday && now < e))
            if (inside) return i
        }
        return null
    }

    /** Shifts A, B and C are schedules 2..4: only one of them may be on at a time. */
    val SHIFTS = intArrayOf(2, 3, 4)
    fun setShift(c: Context, i: Int, on: Boolean) {
        val e = sp(c).edit()
        if (on) for (j in SHIFTS) if (j != i) e.putBoolean("s${j}_on", false)
        e.putBoolean("s${i}_on", on).apply()
    }
    fun normalizeShifts(c: Context) {
        val on = SHIFTS.filter { flag(c, "s${it}_on", false) }
        if (on.size > 1) { val e = sp(c).edit(); on.drop(1).forEach { e.putBoolean("s${it}_on", false) }; e.apply() }
    }

    fun announceApps(c: Context): Set<String> =
        HashSet(sp(c).getStringSet("announce_apps", setOf("com.whatsapp", "com.whatsapp.w4b")) ?: emptySet<String>())

    /** Voice / widget busy mode: handle every call for m minutes and text callers to call back after the time that is left. */
    fun startBusy(c: Context, m: Int) {
        sp(c).edit().putLong("busy_until", System.currentTimeMillis() + m * 60_000L).putInt("busy_h", -1).putInt("busy_voice_mins", m)
            .remove("busy_callers").remove("busy_texted").remove("busy_custom").apply()
        log(c, "Handling calls for ${Actions.human(m)}")
    }

    fun stopBusy(c: Context) {
        sp(c).edit().putLong("busy_until", 0L).putInt("busy_h", 0).putInt("busy_voice_mins", 0).remove("busy_custom").apply()
        log(c, "Busy mode ended")
        Notifier.summary(c)
    }

    /** Minutes left in busy mode, rounded up to a multiple of 5, for the "please call me after ..." text. */
    fun busyLeftMinutes(c: Context): Int {
        val left = (busyUntil(c) - System.currentTimeMillis()) / 60_000.0
        return (Math.ceil(left / 5.0) * 5).toInt().coerceAtLeast(5)
    }

    /** Who called while busy (shown as one summary when busy mode ends). */
    fun noteBusyCaller(c: Context, number: String) {
        val l = busyCallers(c)
        if (number !in l) sp(c).edit().putString("busy_callers", (l + number).joinToString("\n")).apply()
    }
    fun busyCallers(c: Context): List<String> = (sp(c).getString("busy_callers", "") ?: "").split("\n").filter { it.isNotBlank() }
    fun takeBusyCallers(c: Context): List<String> { val l = busyCallers(c); sp(c).edit().remove("busy_callers").apply(); return l }

    /** VIPs get the "I'm at work" text once per 3 hours (they still ring through). */
    fun shouldTextVip(c: Context, k: String): Boolean {
        if (k.isEmpty()) return false
        val now = System.currentTimeMillis()
        val e = (sp(c).getString("vip_texted", "") ?: "").split(",").filter { it.contains(":") }
            .map { it.substringBefore(":") to (it.substringAfter(":").toLongOrNull() ?: 0L) }.filter { now - it.second < 3 * 3_600_000L }
        if (e.any { it.first == k }) return false
        sp(c).edit().putString("vip_texted", (e + (k to now)).takeLast(30).joinToString(",") { "${it.first}:${it.second}" }).apply()
        return true
    }

    /** One polite text per caller per 10 minutes while busy (no spamming someone who keeps calling). */
    fun shouldTextBusy(c: Context, k: String): Boolean {
        if (k.isEmpty()) return true
        val now = System.currentTimeMillis()
        val e = (sp(c).getString("busy_texted", "") ?: "").split(",").filter { it.contains(":") }
            .map { it.substringBefore(":") to (it.substringAfter(":").toLongOrNull() ?: 0L) }.filter { now - it.second < 600_000L }
        if (e.any { it.first == k }) return false
        sp(c).edit().putString("busy_texted", (e + (k to now)).takeLast(20).joinToString(",") { "${it.first}:${it.second}" }).apply()
        return true
    }
    /** One automatic schedule/missed-call SMS per number per 10 minutes. Reserve before sending; clear the reservation if Android rejects submission. */
    fun shouldTextAutoReply(c: Context, number: String): Boolean {
        val k = key(number)
        if (k.isEmpty()) return true
        synchronized(this) {
            val now = System.currentTimeMillis()
            val entries = (sp(c).getString("auto_reply_texted", "") ?: "").split(",")
                .filter { it.contains(":") }
                .map { it.substringBefore(":") to (it.substringAfter(":").toLongOrNull() ?: 0L) }
                .filter { now - it.second in 0..600_000L }
            if (entries.any { it.first == k }) return false
            sp(c).edit().putString("auto_reply_texted",
                (entries + (k to now)).takeLast(30).joinToString(",") { "${it.first}:${it.second}" }).apply()
            return true
        }
    }

    fun clearAutoReplyCooldown(c: Context, number: String) {
        val k = key(number)
        if (k.isEmpty()) return
        synchronized(this) {
            val now = System.currentTimeMillis()
            val entries = (sp(c).getString("auto_reply_texted", "") ?: "").split(",")
                .filter { it.contains(":") }
                .map { it.substringBefore(":") to (it.substringAfter(":").toLongOrNull() ?: 0L) }
                .filter { now - it.second in 0..600_000L && it.first != k }
            sp(c).edit().putString("auto_reply_texted",
                entries.joinToString(",") { "${it.first}:${it.second}" }).apply()
        }
    }

    /** Calls the app dealt with. Shown in the app with a Call button, because the phone's own call log may not show them. */
    fun addHandled(c: Context, number: String, what: String) {
        val clean = what.replace("|", "/").replace("\n", " ")
        val old = (sp(c).getString("handled", "") ?: "").split("\n").filter { it.isNotBlank() }
        sp(c).edit().putString("handled", (listOf("${System.currentTimeMillis()}|${number.replace("|", "")}|$clean") + old).take(60).joinToString("\n")).apply()
    }

    fun handled(c: Context): List<Triple<Long, String, String>> =
        (purgeOld(c).let { sp(c).getString("handled", "") ?: "" }).split("\n").mapNotNull {
            val p = it.split("|", limit = 3)
            if (p.size == 3) Triple(p[0].toLongOrNull() ?: 0L, p[1], p[2]) else null
        }

    fun clearHandled(c: Context) {
        sp(c).edit().remove("handled").apply()
    }

    fun log(c: Context, line: String) {
        val t = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date())
        purgeOld(c)
        val old = (sp(c).getString("log", "") ?: "").split("\n").filter { it.isNotBlank() }
        sp(c).edit().putString("log", (listOf("${System.currentTimeMillis()}|$t - ${line.replace("\n", " ")}") + old).take(40).joinToString("\n")).apply()
        CloudLog.push(c, line)
    }

    fun logText(c: Context): String {
        purgeOld(c)
        return (sp(c).getString("log", "") ?: "").split("\n").filter { it.isNotBlank() }.joinToString("\n") { it.substringAfter("|") }
    }

    /** Everything the app keeps on the phone about the past (activity log, handled calls, unsent website logs) is deleted after 6 days. */
    const val KEEP_MS = 6L * 24 * 60 * 60 * 1000
    fun purgeOld(c: Context) {
        try {
            val now = System.currentTimeMillis(); val cut = now - KEEP_MS
            val p = sp(c); val ed = p.edit(); var changed = false
            fun clean(key: String, stampOld: Boolean) {
                val cur = p.getString(key, "") ?: ""
                if (cur.isEmpty()) return
                val out = cur.split("\n").filter { it.isNotBlank() }.mapNotNull { l ->
                    val ts = l.substringBefore("|").toLongOrNull()
                    if (ts == null) (if (stampOld) "$now|$l" else null) else if (ts >= cut) l else null
                }.joinToString("\n")
                if (out != cur) { ed.putString(key, out); changed = true }
            }
            clean("log", true)       // older entries without a time stamp start their 6 days now
            clean("handled", false)
            clean("cl_queue", false)
            if (changed) ed.apply()
        } catch (e: Exception) { }
    }
}
