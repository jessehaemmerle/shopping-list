package at.example.einkauf.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import at.example.einkauf.data.prefs.SessionStore
import at.example.einkauf.data.repo.AccountRepository
import at.example.einkauf.data.repo.LocalDataCleaner
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class RootState { LOADING, SIGNED_OUT, NO_HOUSEHOLD, READY }

enum class Tab { SCAN, LIST, HISTORY, SETTINGS }

/** Deep links: `piepliste://scan`, `piepliste://join/CODE`, `https://<host>/join/CODE`. */
sealed interface DeepLink {
    data object Scan : DeepLink
    data class Join(val code: String) : DeepLink
}

fun parseDeepLink(scheme: String?, host: String?, path: String?): DeepLink? = when {
    scheme == "piepliste" && host == "scan" -> DeepLink.Scan
    scheme == "piepliste" && host == "join" -> path?.trim('/')?.takeIf { it.isNotEmpty() }?.let { DeepLink.Join(it) }
    scheme == "https" && path?.startsWith("/join/") == true -> DeepLink.Join(path.removePrefix("/join/").trim('/'))
    else -> null
}

@HiltViewModel
class AppViewModel @Inject constructor(
    private val session: SessionStore,
    private val accounts: AccountRepository,
    private val cleaner: LocalDataCleaner,
) : ViewModel() {
    val tab = MutableStateFlow(Tab.SCAN)
    val pendingJoinCode = MutableStateFlow<String?>(null)

    /** Server rejected the token: back to sign-in with a message. */
    val signedOut: SharedFlow<Unit> = session.signedOut

    val root: StateFlow<RootState> = combine(session.loaded, session.token, session.info) { loaded, token, info ->
        when {
            !loaded -> RootState.LOADING
            token == null -> RootState.SIGNED_OUT
            info.householdId == null -> RootState.NO_HOUSEHOLD
            else -> RootState.READY
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, RootState.LOADING)

    init {
        viewModelScope.launch {
            signedOut.collect { cleaner.clearAll() }
        }
        // Household membership may have changed on another device.
        viewModelScope.launch {
            session.awaitLoaded()
            if (session.token.value != null) runCatching { accounts.refresh() }
        }
    }

    fun open(link: DeepLink) {
        when (link) {
            DeepLink.Scan -> tab.value = Tab.SCAN
            is DeepLink.Join -> pendingJoinCode.value = link.code
        }
    }
}
