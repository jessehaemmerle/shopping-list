package at.example.einkauf.push

import at.example.einkauf.data.repo.PushRepository
import at.example.einkauf.di.AppScope
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * FCM (SPEC §5.5). Notifications carry title/body loc keys and are shown by
 * the system while the app is in the background; in the foreground the SSE
 * stream already updates the list, so nothing is shown.
 */
@AndroidEntryPoint
class EinkaufMessagingService : FirebaseMessagingService() {
    @Inject lateinit var push: PushRepository
    @Inject @AppScope lateinit var scope: CoroutineScope

    /** FCM 26: called after FirebaseMessaging.register() and on token rotation. */
    override fun onRegistered(token: String) {
        scope.launch { runCatching { push.register(token) } }
    }

    override fun onMessageReceived(message: RemoteMessage) = Unit
}
