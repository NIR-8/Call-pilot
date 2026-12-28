package com.pickup.app

import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput

object Notifier {
    // Use a fresh channel ID: Android locks sound settings after a channel is first created.
    // The old "pickup_calls" channel may still have a default notification chime enabled.
    const val CH = "pickup_calls_silent"
    const val NID = 4242

    fun hasContactAccess(c: Context) =
        c.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun lookup(c: Context, number: String): String? = try {
        val u = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        c.contentResolver.query(u, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (e: Exception) { null }

    fun name(c: Context, number: String): String = lookup(c, number) ?: number

    private fun pi(c: Context, action: String, number: String, code: Int, mutable: Boolean = false): PendingIntent {
        val i = Intent(c, ActionReceiver::class.java).setAction(action).putExtra("number", number)
        val flag = PendingIntent.FLAG_UPDATE_CURRENT or (if (mutable) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE)
        return PendingIntent.getBroadcast(c, code, i, flag)
    }

    fun channel(c: Context) {
        val channel = NotificationChannel(CH, "Call controls (silent)", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
            description = "Silent call controls; CallPilot plays the selected ringtone separately."
        }
        c.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    /** When busy mode ends: one notification listing everyone who called meanwhile. */
    fun summary(c: Context) {
        try {
            val l = Store.takeBusyCallers(c)
            if (l.isEmpty()) return
            channel(c)
            val names = l.take(6).joinToString(", ") { name(c, it) } + if (l.size > 6) " +${l.size - 6} more" else ""
            val n = NotificationCompat.Builder(c, CH).setSmallIcon(android.R.drawable.sym_action_call)
                .setContentTitle("Missed while busy (${l.size})").setContentText(names)
                .setStyle(NotificationCompat.BigTextStyle().bigText(names)).setAutoCancel(true)
                .setSilent(true).build()
            c.getSystemService(NotificationManager::class.java).notify(4343, n)
        } catch (e: Exception) { }
    }
    fun canShow(c: Context): Boolean = try {
        channel(c)
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < 26 || nm.getNotificationChannel(CH)?.importance != NotificationManager.IMPORTANCE_NONE)
    } catch (_: Exception) { false }

    fun remoteSmsQueued(c: Context, number: String) {
        try {
            val manager = c.getSystemService(NotificationManager::class.java)
            val channelId = "callpilot_remote_sms"
            if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
                NotificationChannel(channelId, "Remote SMS activity", NotificationManager.IMPORTANCE_DEFAULT))
            val n = NotificationCompat.Builder(c, channelId)
                .setSmallIcon(android.R.drawable.sym_action_email)
                .setContentTitle("CallPilot sent a remote SMS")
                .setContentText("A message was queued for " + number)
                .setAutoCancel(true).build()
            manager.notify(59001, n)
        } catch (_: Exception) { }
    }

    fun smsFailed(c: Context, number: String, action: String) {
        try {
            val manager = c.getSystemService(NotificationManager::class.java)
            val channelId = "callpilot_sms_failed"
            if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
                NotificationChannel(channelId, "SMS send failures", NotificationManager.IMPORTANCE_HIGH))
            val open = PendingIntent.getActivity(c, 61002,
                Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val who = name(c, number)
            val n = NotificationCompat.Builder(c, channelId)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle("CallPilot couldn't send the reply")
                .setContentText("Message to $who was not submitted. The call was left ringing.")
                .setStyle(NotificationCompat.BigTextStyle().bigText("The $action reply to $who could not be submitted. The call was not ended; check SMS permission, SIM availability and network coverage."))
                .setContentIntent(open).setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_ERROR).build()
            manager.notify(61002, n)
        } catch (_: Exception) { }
    }

    fun newSms(c: Context, address: String, receivedAt: Long) {
        try {
            val manager = c.getSystemService(NotificationManager::class.java)
            val channelId = "callpilot_messages"
            if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
                NotificationChannel(channelId, "Messages", NotificationManager.IMPORTANCE_HIGH))
            val intent = Intent(c, SmsAppActivity::class.java).putExtra("address", address)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val notificationId = 50000 + ((receivedAt / 1000L).toInt() xor address.hashCode()).and(0x3fff)
            val pending = PendingIntent.getActivity(c, notificationId, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val n = NotificationCompat.Builder(c, channelId)
                .setSmallIcon(android.R.drawable.sym_action_email)
                .setContentTitle("New message from " + name(c, address))
                .setContentText("Tap to read your message")
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setContentIntent(pending).setAutoCancel(true).build()
            manager.notify(notificationId, n)
        } catch (_: Exception) { }
    }

    fun ask(c: Context, number: String) {
        val nm = c.getSystemService(NotificationManager::class.java)
        channel(c)
        val who = name(c, number)
        val reply = NotificationCompat.Action.Builder(android.R.drawable.ic_menu_edit, "Custom reply",
            pi(c, "CUSTOM", number, 5, true)).addRemoteInput(RemoteInput.Builder("text").setLabel("Message").build()).build()
        val n = NotificationCompat.Builder(c, CH)
            .setSmallIcon(android.R.drawable.sym_action_call)
            .setContentTitle("$who is calling")
            .setContentText("What should I do?")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setOngoing(true)
            .setTimeoutAfter(45_000)
            .setSilent(true)
            .addAction(0, "Answer", pi(c, "ANSWER", number, 1))
            .addAction(0, "I'll call later", pi(c, "LATER", number, 2))
            .addAction(0, "In a meeting", pi(c, "MEETING", number, 3))
            .addAction(0, "Decline", pi(c, "DECLINE", number, 4))
            .addAction(0, "Who is it?", pi(c, "ASK", number, 6))
            .addAction(reply)
            .build()
        nm.notify(NID, n)
    }
}
