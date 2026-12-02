package `in`.bynq.bondhu.upi

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat
import `in`.bynq.bondhu.BondhuApp
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Reads payment notifications ONLY when the user switched "UPI Sync" ON in Yantra Settings.
 *
 * Off by default, twice over:
 *  1. the component is disabled in the manifest (android:enabled="false") until the toggle enables it;
 *  2. Android still requires the user to grant "Notification access" by hand in system settings.
 * Every notification from any other app is ignored without being read.
 */
class UpiNotificationListener : NotificationListenerService() {

    // onNotificationPosted runs on the main thread: do the parsing and SQLite work off it.
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val n = sbn ?: return
        val app = application as? BondhuApp ?: return
        if (!app.configStore.current().upiSyncEnabled) return
        if (!UpiParser.isWatchedPackage(n.packageName)) return
        if (n.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return

        val extras = n.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString().orEmpty()
        val pkg = n.packageName
        val postTime = n.postTime

        worker.execute {
            val event = UpiParser.parse(pkg, title, text, postTime) ?: return@execute
            val device = "${Build.MANUFACTURER} ${Build.MODEL}"
            if (app.upiOutbox.insert(event.localKey, event.toJson(device).toString())) {
                UpiSync.enqueue(applicationContext)
            }
        }
    }

    /** OEM task killers (Vivo etc.) can unbind the listener: ask Android to bind it again. */
    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        val app = application as? BondhuApp ?: return
        if (app.configStore.current().upiSyncEnabled) {
            try { requestRebind(component(this)) } catch (_: Exception) { }
        }
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        fun component(context: Context) = ComponentName(context, UpiNotificationListener::class.java)

        /** Turns the listener component on/off to match the in-app toggle. */
        fun setComponentEnabled(context: Context, enabled: Boolean) {
            context.packageManager.setComponentEnabledSetting(
                component(context),
                if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
        }

        /** True when the user granted Notification access to this app in Android settings. */
        fun hasNotificationAccess(context: Context): Boolean =
            NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
    }
}
