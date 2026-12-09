package at.example.einkauf.di

import android.content.Context
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import at.example.einkauf.BuildConfig
import at.example.einkauf.data.api.ApiFactory
import at.example.einkauf.data.db.EinkaufDatabase
import at.example.einkauf.data.db.RoomItemCache
import at.example.einkauf.data.db.RoomItemChangeStore
import at.example.einkauf.data.db.RoomPendingScanStore
import at.example.einkauf.data.db.RoomProductCache
import at.example.einkauf.data.events.EventStream
import at.example.einkauf.data.prefs.KeystoreCipher
import at.example.einkauf.data.prefs.SessionStore
import at.example.einkauf.data.repo.AccountRepository
import at.example.einkauf.data.repo.HouseholdRepository
import at.example.einkauf.data.repo.ListRepository
import at.example.einkauf.data.repo.LocalDataCleaner
import at.example.einkauf.data.repo.ProductRepository
import at.example.einkauf.data.repo.PushRepository
import at.example.einkauf.data.repo.ScanRepository
import at.example.einkauf.data.sync.ItemCache
import at.example.einkauf.data.sync.ItemChangeStore
import at.example.einkauf.data.sync.PendingScanStore
import at.example.einkauf.data.sync.ProductCache
import at.example.einkauf.data.sync.SyncCoordinator
import at.example.einkauf.data.sync.SyncEngine
import at.example.einkauf.data.sync.SyncScheduler
import at.example.einkauf.sync.WorkSyncScheduler
import at.example.einkauf.ui.scan.BarcodeSourceFactory
import at.example.einkauf.ui.scan.CameraBarcodeSourceFactory
import at.example.einkauf.ui.scan.Feedback
import at.example.einkauf.ui.scan.SystemFeedback
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import javax.inject.Qualifier
import javax.inject.Singleton

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AppScope

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides @Singleton @AppScope
    fun appScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Provides @Singleton
    fun dataStore(@ApplicationContext context: Context, @AppScope scope: CoroutineScope): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(scope = scope) { context.preferencesDataStoreFile("session") }

    @Provides @Singleton
    fun session(store: DataStore<Preferences>, @AppScope scope: CoroutineScope): SessionStore =
        SessionStore(store, KeystoreCipher(), scope)

    @Provides @Singleton
    fun api(session: SessionStore): ApiFactory =
        ApiFactory(BuildConfig.API_URL, session, "Piepliste-Android/${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.RELEASE})")

    @Provides @Singleton
    fun database(@ApplicationContext context: Context): EinkaufDatabase =
        Room.databaseBuilder(context, EinkaufDatabase::class.java, "einkauf.db").build()

    @Provides @Singleton fun pendingScans(db: EinkaufDatabase): PendingScanStore = RoomPendingScanStore(db.pendingScans())
    @Provides @Singleton fun itemChanges(db: EinkaufDatabase): ItemChangeStore = RoomItemChangeStore(db.pendingItemChanges())
    @Provides @Singleton fun itemCache(db: EinkaufDatabase): ItemCache = RoomItemCache(db.cachedItems())
    @Provides @Singleton fun productCache(db: EinkaufDatabase): ProductCache = RoomProductCache(db.cachedProducts())

    @Provides @Singleton
    fun syncEngine(
        api: ApiFactory,
        scans: PendingScanStore,
        changes: ItemChangeStore,
        items: ItemCache,
        products: ProductCache,
        session: SessionStore,
    ): SyncEngine = SyncEngine(api, scans, changes, items, products, session)

    @Provides @Singleton
    fun scheduler(@ApplicationContext context: Context): SyncScheduler = WorkSyncScheduler(context)

    @Provides @Singleton
    fun coordinator(engine: SyncEngine, scheduler: SyncScheduler, @AppScope scope: CoroutineScope) =
        SyncCoordinator(engine, scheduler, scope)

    /** Clears cached data on sign-out / household change. Unsent scans are dropped too: they belong to the old household. */
    @Provides @Singleton
    fun cleaner(db: EinkaufDatabase, lists: dagger.Lazy<ListRepository>): LocalDataCleaner = LocalDataCleaner {
        withContext(Dispatchers.IO) { db.clearAllTables() }
        lists.get().reset()
    }

    @Provides @Singleton
    fun accounts(api: ApiFactory, session: SessionStore, cleaner: LocalDataCleaner) = AccountRepository(api, session, cleaner)

    @Provides @Singleton
    fun households(api: ApiFactory, session: SessionStore, cleaner: LocalDataCleaner) = HouseholdRepository(api, session, cleaner)

    @Provides @Singleton
    fun lists(api: ApiFactory, session: SessionStore, items: ItemCache, changes: ItemChangeStore, sync: SyncCoordinator) =
        ListRepository(api, session, items, changes, sync)

    @Provides @Singleton
    fun scans(
        api: ApiFactory,
        scans: PendingScanStore,
        products: ProductCache,
        engine: SyncEngine,
        sync: SyncCoordinator,
        items: ItemCache,
        changes: ItemChangeStore,
    ) = ScanRepository(api, scans, products, engine, sync, items, changes)

    @Provides @Singleton
    fun products(api: ApiFactory, products: ProductCache) = ProductRepository(api, products)

    @Provides @Singleton
    fun push(api: ApiFactory, session: SessionStore) = PushRepository(api, session)

    @Provides @Singleton
    fun events(api: ApiFactory) = EventStream(api)

    @Provides
    fun barcodeSources(): BarcodeSourceFactory = CameraBarcodeSourceFactory()

    @Provides
    fun feedback(@ApplicationContext context: Context): Feedback = SystemFeedback(context)
}
