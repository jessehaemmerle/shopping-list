package at.example.einkauf

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import androidx.glance.appwidget.updateAll
import at.example.einkauf.data.sync.ItemCache
import at.example.einkauf.di.AppScope
import at.example.einkauf.sync.NetworkMonitor
import at.example.einkauf.widget.OpenItemsWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class EinkaufApp : Application(), Configuration.Provider {
    @Inject lateinit var workerFactory: HiltWorkerFactory
    @Inject lateinit var networkMonitor: NetworkMonitor
    @Inject lateinit var items: ItemCache
    @Inject @AppScope lateinit var scope: CoroutineScope

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(PUSH_CHANNEL_ID, getString(R.string.push_channel), NotificationManager.IMPORTANCE_DEFAULT),
        )
        // Sends queued scans the moment the network comes back (SPEC §7 Offline).
        networkMonitor.start()
        // Keep the widget's open count current.
        scope.launch {
            items.openCount().distinctUntilChanged().collect { OpenItemsWidget().updateAll(this@EinkaufApp) }
        }
    }

    companion object {
        const val PUSH_CHANNEL_ID = "new_items"
    }
}
