package com.pickup.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Home-screen widget: mic button (voice command) + status + Stop. */
class PickupWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) {
        for (id in ids) m.updateAppWidget(id, build(c))
        scheduleExpiry(c)
        scheduleTick(c)
    }

    override fun onEnabled(c: Context) { super.onEnabled(c); scheduleTick(c) }
    override fun onDisabled(c: Context) {
        super.onDisabled(c)
        try { c.getSystemService(AlarmManager::class.java).cancel(broadcast(c, ACTION_TICK, 88)) } catch (e: Exception) { }
    }

    override fun onReceive(c: Context, i: Intent) {
        super.onReceive(c, i)
        when (i.action) {
            ACTION_STOP -> { Store.stopBusy(c); refresh(c) }
            ACTION_QUICK -> { Store.startBusy(c, i.getIntExtra("m", 30)); refresh(c) }
            ACTION_POWER -> { Store.sp(c).edit().putBoolean("enabled", !Store.flag(c, "enabled", true)).apply(); refresh(c) }
            ACTION_VIP -> { Store.sp(c).edit().putBoolean("viptext", !Store.flag(c, "viptext", true)).apply(); refresh(c) }
            ACTION_OFFLINE -> Net.set(c, !Net.offline(c))
            ACTION_TICK -> refresh(c)
            ACTION_REFRESH -> { if (Store.busyUntil(c) <= System.currentTimeMillis()) Notifier.summary(c); refresh(c) }
        }
    }

    companion object {
        const val ACTION_STOP = "com.pickup.app.WIDGET_STOP"
        const val ACTION_QUICK = "com.pickup.app.WIDGET_QUICK"
        const val ACTION_REFRESH = "com.pickup.app.WIDGET_REFRESH"
        const val ACTION_OFFLINE = "com.pickup.app.WIDGET_OFFLINE"
        const val ACTION_POWER = "com.pickup.app.WIDGET_POWER"
        const val ACTION_VIP = "com.pickup.app.WIDGET_VIP"
        const val ACTION_TICK = "com.pickup.app.WIDGET_TICK"
        private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        private fun broadcast(c: Context, action: String, code: Int) =
            PendingIntent.getBroadcast(c, code, Intent(c, PickupWidget::class.java).setAction(action), FLAGS)

        private fun busyBtn(c: Context, mins: Int, code: Int) =
            PendingIntent.getBroadcast(c, code, Intent(c, PickupWidget::class.java).setAction(ACTION_QUICK).putExtra("m", mins), FLAGS)

            /** "8:00 PM", or "tomorrow 8:00 PM" when it is not today. */
            private fun at(c: Context, ms: Long): String {
                val t = android.text.format.DateFormat.getTimeFormat(c).format(Date(ms))
                val a = java.util.Calendar.getInstance().apply { timeInMillis = ms }; val n = java.util.Calendar.getInstance()
                return if (a.get(java.util.Calendar.DAY_OF_YEAR) == n.get(java.util.Calendar.DAY_OF_YEAR) && a.get(java.util.Calendar.YEAR) == n.get(java.util.Calendar.YEAR)) t else "tomorrow $t"
            }

        fun build(c: Context): RemoteViews {
            val v = RemoteViews(c.packageName, R.layout.widget_pickup)
            val until = Store.busyUntil(c)
            val active = until > System.currentTimeMillis()
            val good = android.graphics.Color.parseColor("#00796B")
            val bad = android.graphics.Color.parseColor("#B71C1C")
            val on = Store.flag(c, "enabled", true)
            val off = Net.offline(c)
            val curSch = Store.activeSchedule(c)
            // battery level (read when the widget refreshes: every ~15 min, and on every change of busy / offline)
            var lvl = -1; var chg = false
            try {
                val bi = c.registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                if (bi != null) {
                    val l = bi.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1); val sc = bi.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100)
                    if (l >= 0 && sc > 0) lvl = l * 100 / sc
                    val st = bi.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1)
                    chg = st == android.os.BatteryManager.BATTERY_STATUS_CHARGING || st == android.os.BatteryManager.BATTERY_STATUS_FULL
                }
            } catch (e: Exception) { }
            v.setTextViewText(R.id.battery, if (lvl < 0) "" else (if (chg) "⚡" else "") + lvl + "%")
            v.setTextColor(R.id.battery, if (lvl in 0..15 && !chg) bad else good)
            v.setTextViewText(R.id.status, when {
                !on -> "Pickup OFF · calls ring normally"
                active -> "Handling your calls"
                curSch != null -> Store.scheduleName(c, curSch) + " until " + at(c, Store.scheduleEnd(c, curSch))
                else -> "Listening for calls"
            })
            v.setTextColor(R.id.status, if (on) good else bad)
            v.setTextViewText(R.id.power, if (on) "Pickup on" else "Pickup off")
            v.setTextColor(R.id.power, if (on) good else bad)
            v.setOnClickPendingIntent(R.id.power, broadcast(c, ACTION_POWER, 96))
            v.setTextViewText(R.id.offline, if (off) "Offline" else "Online")
            v.setTextColor(R.id.offline, if (off) bad else good)
            v.setOnClickPendingIntent(R.id.offline, broadcast(c, ACTION_OFFLINE, 94))
            // Busy button: opens the time chooser (BusyTimeActivity); red and shows the end time while busy mode is running
            v.setTextViewText(R.id.busy, if (active) "Busy\n" + at(c, until) else "Busy")
            v.setInt(R.id.busy, "setBackgroundResource", if (active) R.drawable.busy_on_bg else R.drawable.busy_bg)
            v.setOnClickPendingIntent(R.id.busy, PendingIntent.getActivity(c, 89,
                Intent(c, BusyTimeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), FLAGS))
            return v
        }

        fun refresh(c: Context) {
            try {
                val m = AppWidgetManager.getInstance(c)
                for (id in m.getAppWidgetIds(ComponentName(c, PickupWidget::class.java))) m.updateAppWidget(id, build(c))
                scheduleExpiry(c)
            } catch (e: Exception) { }
        }

        /** Refreshes the battery level every ~15 min. Inexact and never wakes the phone, so it costs almost no battery. */
        fun scheduleTick(c: Context) {
            try {
                c.getSystemService(AlarmManager::class.java).setInexactRepeating(AlarmManager.ELAPSED_REALTIME,
                    android.os.SystemClock.elapsedRealtime() + 15 * 60_000L, 15 * 60_000L, broadcast(c, ACTION_TICK, 88))
            } catch (e: Exception) { }
        }

        /** Wake the widget when busy mode runs out so it goes back to its idle text. */
        fun scheduleExpiry(c: Context) {
            try {
                val am = c.getSystemService(AlarmManager::class.java)
                val p = broadcast(c, ACTION_REFRESH, 91)
                val until = Store.busyUntil(c)
                if (until > System.currentTimeMillis()) am.set(AlarmManager.RTC_WAKEUP, until + 500, p) else am.cancel(p)
                      // also when a weekly schedule starts or ends, so the status line stays right
                      val p2 = broadcast(c, ACTION_REFRESH, 100)
                      val cur = Store.activeSchedule(c)
                      val edge = if (cur != null) Store.scheduleEnd(c, cur) else Store.nextSchedule(c)?.second
                      if (edge != null) am.set(AlarmManager.RTC_WAKEUP, edge + 500, p2) else am.cancel(p2)
            } catch (e: Exception) { }
        }
    }
}
