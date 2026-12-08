package at.example.einkauf.push

import android.content.Context
import at.example.einkauf.BuildConfig
import at.example.einkauf.data.repo.PushRepository
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging

/** Registers the FCM token after sign-in. Does nothing in builds without google-services.json. */
object PushRegistration {
    suspend fun register(context: Context, push: PushRepository) {
        if (!BuildConfig.PUSH_ENABLED || FirebaseApp.getApps(context).isEmpty()) return
        // A token known from before (e.g. before sign-out) goes to the new session right away.
        runCatching { push.registerStored() }
        // New or rotated tokens arrive in EinkaufMessagingService.onRegistered.
        FirebaseMessaging.getInstance().register()
    }
}
