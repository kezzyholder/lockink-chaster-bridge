package net.lockink.bridge.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import net.lockink.bridge.config.Settings

/** Restarts the bridge service after a reboot, if the app is configured. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            if (Settings(context).isConfigured) BridgeService.start(context)
        }
    }
}
