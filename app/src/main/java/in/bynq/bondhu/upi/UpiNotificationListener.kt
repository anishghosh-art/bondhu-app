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
import `in`.bynq.bondhu.whatsapp.WhatsAppInbox
import `in`.bynq.bondhu.whatsapp.WhatsAppRules
import `in`.bynq.bondhu.yantra.YantraConfig
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * One notification listener for two opt-in features, each OFF by default:
 *  - UPI Sync: payment notifications (GPay / PhonePe / ...) go to the owner's ledger;
 *  - WhatsApp Assist: WhatsApp notifications show in the Messages card (read aloud / draft / reply by tap).
 * Every notification from any other app is ignored without being read.
 *
 * UPI Sync details:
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
        val cfg = app.configStore.current()
        if (WhatsAppRules.isWatchedPackage(n.packageName)) {
            if (cfg.whatsappAssistEnabled) handleWhatsApp(n)
            return
        }
        if (!cfg.upiSyncEnabled) return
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

    /** WhatsApp Assist: cache the message (memory only) and its reply handle. Never replies by itself. */
    private fun handleWhatsApp(n: StatusBarNotification) {
        val notification = n.notification
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return // the "3 new messages" roll-up
        val extras = notification.extras
        val sender = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString().orEmpty()
        if (text.isBlank()) return
        val key = n.key
        val now = System.currentTimeMillis()
        // Reply action: the one that carries a free-text RemoteInput.
        val action = notification.actions?.firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }
        val pending = action?.actionIntent
        val inputs = action?.remoteInputs?.filter { it.allowFreeFormInput }?.toTypedArray()
        worker.execute {
            if (WhatsAppInbox.echo.isEcho(text, now)) return@execute // our own reply coming back
            if (!WhatsAppInbox.dedupe.shouldProcess(key, sender, text, now)) return@execute
            WhatsAppInbox.put(key, sender, text, n.postTime, pending, inputs)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val n = sbn ?: return
        // Same worker as the posts, so a quick post-then-dismiss cannot leave a stale entry behind.
        if (WhatsAppRules.isWatchedPackage(n.packageName)) {
            val key = n.key
            worker.execute { WhatsAppInbox.remove(key) }
        }
    }

    /** OEM task killers (Vivo etc.) can unbind the listener: ask Android to bind it again. */
    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        val app = application as? BondhuApp ?: return
        val cfg = app.configStore.current()
        if (cfg.upiSyncEnabled || cfg.whatsappAssistEnabled) {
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

        /** The component is on when ANY feature that needs it is on. */
        fun syncComponent(context: Context, cfg: YantraConfig) =
            setComponentEnabled(context, cfg.upiSyncEnabled || cfg.whatsappAssistEnabled)

        /** True when the user granted Notification access to this app in Android settings. */
        fun hasNotificationAccess(context: Context): Boolean =
            NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
    }
}
