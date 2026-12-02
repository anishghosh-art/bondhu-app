package `in`.bynq.bondhu

import android.app.Application
import `in`.bynq.bondhu.bench.FailureLog
import `in`.bynq.bondhu.upi.SqliteUpiOutbox
import `in`.bynq.bondhu.upi.UpiNotificationListener
import `in`.bynq.bondhu.yantra.YantraApiClient
import `in`.bynq.bondhu.yantra.YantraConfigStore

/**
 * App-wide singletons (one config store, one API client so the failover cache and the
 * transport badge are shared by every screen, the notification listener and the sync worker).
 */
class BondhuApp : Application() {

    val configStore: YantraConfigStore by lazy { YantraConfigStore(this) }

    val api: YantraApiClient by lazy {
        YantraApiClient(config = { configStore.current() }, userAgent = "BonDhu/${BuildConfig.VERSION_NAME}")
    }

    val upiOutbox: SqliteUpiOutbox by lazy { SqliteUpiOutbox(this) }

    override fun onCreate() {
        super.onCreate()
        FailureLog.init(this)
        // Keep the listener component in step with the saved toggle (e.g. after an app update).
        kotlin.concurrent.thread(name = "bondhu-init") {
            try {
                UpiNotificationListener.setComponentEnabled(this, configStore.current().upiSyncEnabled)
            } catch (e: Exception) {
                FailureLog.logError("UPI_COMPONENT_TOGGLE", e)
            }
        }
    }
}
