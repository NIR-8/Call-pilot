package com.pickup.app

import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Offline mode: while on, CallPilot makes no internet requests at all (website link, AI, cloud voices, update checks). Calls are still handled and logged. */
object Net {
    fun offline(c: Context): Boolean = Store.flag(c, "offline", false)

    /** Is there a working connection right now? Used to skip pointless network wake-ups. */
    fun connected(c: Context): Boolean = try {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    } catch (e: Exception) { true }

    fun usable(c: Context): Boolean = !offline(c) && connected(c)

    /** Switch from the app, the widget or the quick-settings tile. */
    fun set(c: Context, off: Boolean) {
        val app = c.applicationContext
        Store.sp(app).edit().putBoolean("offline", off).apply()
        changed(app)
    }

    /** Starts or stops everything that uses the internet to match the mode. */
    fun changed(c: Context) {
        val app = c.applicationContext
        try { Heartbeat.schedule(app); LiveService.sync(app) } catch (e: Exception) { }
        try { PickupWidget.refresh(app); OfflineTile.refresh(app) } catch (e: Exception) { }
        if (!offline(app)) CloudLog.sendQueued(app)   // back online: send what piled up
    }
}

/** Quick-settings tile (swipe down from the top) to flip offline mode. */
class OfflineTile : TileService() {
    override fun onStartListening() { paint() }
    override fun onClick() { Net.set(this, !Net.offline(this)); paint() }

    private fun paint() {
        val t = qsTile ?: return
        val off = Net.offline(this)
        t.state = if (off) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = "CallPilot offline"
        t.subtitle = if (off) "On" else "Off"
        t.updateTile()
    }

    companion object {
        fun refresh(c: Context) {
            try { TileService.requestListeningState(c, ComponentName(c, OfflineTile::class.java)) } catch (e: Exception) { }
        }
    }
}
