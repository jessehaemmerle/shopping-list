package at.example.einkauf.testing

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import at.example.einkauf.data.api.ApiFactory
import at.example.einkauf.data.prefs.SecretCipher
import at.example.einkauf.data.prefs.SessionStore
import at.example.einkauf.data.repo.ListRepository
import at.example.einkauf.data.repo.ScanRepository
import at.example.einkauf.data.sync.SyncCoordinator
import at.example.einkauf.data.sync.SyncEngine
import at.example.einkauf.ui.scan.Feedback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okio.Path.Companion.toOkioPath
import java.io.File

class RecordingFeedback : Feedback {
    val events = mutableListOf<String>()
    override fun success() { events += "success" }
    override fun unknown() { events += "unknown" }
}

object PlainCipher : SecretCipher {
    override fun encrypt(plain: String) = plain
    override fun decrypt(encoded: String) = encoded
}

/** The data layer wired with in-memory stores, for ViewModel and UI tests. */
class TestGraph(baseUrl: String, dir: File) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val session = SessionStore(
        PreferenceDataStoreFactory.createWithPath(scope = scope) { File(dir, "s.preferences_pb").toOkioPath() },
        PlainCipher,
        scope,
    )
    val api = ApiFactory(baseUrl, session, "test")
    val scans = FakeScanStore()
    val changes = FakeChangeStore()
    val items = FakeItemCache()
    val products = FakeProductCache()
    val engine = SyncEngine(api, scans, changes, items, products, FakeCursorStore())
    var scheduled = 0
    val coordinator = SyncCoordinator(engine, { scheduled++ }, scope)
    val scanRepo = ScanRepository(api, scans, products, engine, coordinator, items, changes)
    val listRepo = ListRepository(api, session, items, changes, coordinator)
    val feedback = RecordingFeedback()
}
