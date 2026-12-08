package at.example.einkauf.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import at.example.einkauf.data.api.TokenProvider
import at.example.einkauf.data.sync.CursorStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** Encrypts secrets at rest; [KeystoreCipher] on devices, a fake in JVM tests. */
interface SecretCipher {
    fun encrypt(plain: String): String
    fun decrypt(encoded: String): String?
}

/** What the app remembers about the signed-in user (no secrets besides the encrypted token). */
data class SessionInfo(
    val userId: String?,
    val userName: String?,
    val householdId: String?,
    val selectedListId: String?,
)

/**
 * DataStore-backed session. The bearer token is only stored encrypted with
 * a Keystore key and kept decrypted in memory for the HTTP interceptor.
 */
class SessionStore(
    private val store: DataStore<Preferences>,
    private val cipher: SecretCipher,
    private val scope: CoroutineScope,
) : TokenProvider, CursorStore {
    private val _token = MutableStateFlow<String?>(null)
    val token: StateFlow<String?> = _token
    private val _signedOut = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Emits when the server rejected the token (401): the UI returns to onboarding. */
    val signedOut: SharedFlow<Unit> = _signedOut

    init {
        // Called once at app start on a background thread (Hilt singleton created off the main thread).
        _token.value = runBlocking { store.data.first()[TOKEN]?.let(cipher::decrypt) }
    }

    val info: Flow<SessionInfo> = store.data.map {
        SessionInfo(it[USER_ID], it[USER_NAME], it[HOUSEHOLD_ID], it[SELECTED_LIST])
    }

    override fun token(): String? = _token.value

    suspend fun householdIdNow(): String? = store.data.first()[HOUSEHOLD_ID]

    override fun onUnauthorized() {
        if (_token.value == null) return
        scope.launch { clear() }
        _signedOut.tryEmit(Unit)
    }

    suspend fun signedIn(token: String, userId: String, userName: String, householdId: String?) {
        _token.value = token
        store.edit {
            it[TOKEN] = cipher.encrypt(token)
            it[USER_ID] = userId
            it[USER_NAME] = userName
            if (householdId != null) it[HOUSEHOLD_ID] = householdId else it.remove(HOUSEHOLD_ID)
        }
    }

    suspend fun setHousehold(householdId: String?) = store.edit {
        if (householdId != null) it[HOUSEHOLD_ID] = householdId else it.remove(HOUSEHOLD_ID)
        it.remove(SELECTED_LIST)
        it.asMap().keys.filter { k -> k.name.startsWith(CURSOR_PREFIX) }.forEach { k ->
            @Suppress("UNCHECKED_CAST")
            it.remove(k as Preferences.Key<Any>)
        }
    }

    suspend fun setUserName(name: String) = store.edit { it[USER_NAME] = name }

    suspend fun selectList(listId: String) = store.edit { it[SELECTED_LIST] = listId }

    /** Last known lists as JSON, so the list tab and shopping mode work offline after a restart. */
    suspend fun cachedLists(): String? = store.data.first()[LISTS_JSON]

    suspend fun setCachedLists(json: String) = store.edit { it[LISTS_JSON] = json }

    suspend fun pushToken(): String? = store.data.first()[PUSH_TOKEN]

    suspend fun setPushToken(token: String?) = store.edit { if (token != null) it[PUSH_TOKEN] = token else it.remove(PUSH_TOKEN) }

    /** Signs out locally: token, user data, cursors. The FCM device token is kept (it belongs to the device). */
    suspend fun clear() {
        _token.value = null
        store.edit {
            val push = it[PUSH_TOKEN]
            it.clear()
            if (push != null) it[PUSH_TOKEN] = push
        }
    }

    override suspend fun get(listId: String): String? = store.data.first()[stringPreferencesKey(CURSOR_PREFIX + listId)]

    override suspend fun set(listId: String, cursor: String?) {
        store.edit {
            val key = stringPreferencesKey(CURSOR_PREFIX + listId)
            if (cursor != null) it[key] = cursor else it.remove(key)
        }
    }

    private companion object {
        val TOKEN = stringPreferencesKey("token_enc")
        val USER_ID = stringPreferencesKey("user_id")
        val USER_NAME = stringPreferencesKey("user_name")
        val HOUSEHOLD_ID = stringPreferencesKey("household_id")
        val SELECTED_LIST = stringPreferencesKey("selected_list")
        val PUSH_TOKEN = stringPreferencesKey("push_token")
        val LISTS_JSON = stringPreferencesKey("lists_json")
        const val CURSOR_PREFIX = "cursor_"
    }
}
