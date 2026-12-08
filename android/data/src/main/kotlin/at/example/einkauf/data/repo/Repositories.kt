package at.example.einkauf.data.repo

import at.example.einkauf.api.models.Category as ApiCategory
import at.example.einkauf.api.models.CreateHouseholdRequest
import at.example.einkauf.api.models.CreateItemRequest
import at.example.einkauf.api.models.CreateListRequest
import at.example.einkauf.api.models.Household
import at.example.einkauf.api.models.Invite
import at.example.einkauf.api.models.Item
import at.example.einkauf.api.models.JoinHouseholdRequest
import at.example.einkauf.api.models.Platform
import at.example.einkauf.api.models.Product
import at.example.einkauf.api.models.ProductOverrideRequest
import at.example.einkauf.api.models.PushTokenRequest
import at.example.einkauf.api.models.ScanHistoryEntry
import at.example.einkauf.api.models.ScanResult
import at.example.einkauf.api.models.SessionInfo
import at.example.einkauf.api.models.ShoppingList
import at.example.einkauf.api.models.SignInRequest
import at.example.einkauf.api.models.SignUpRequest
import at.example.einkauf.api.models.Suggestion
import at.example.einkauf.api.models.UnknownProduct
import at.example.einkauf.api.models.UpdateListRequest
import at.example.einkauf.core.Category
import at.example.einkauf.core.ItemChange
import at.example.einkauf.core.ItemStatus
import at.example.einkauf.data.api.ApiException
import at.example.einkauf.data.api.ApiFactory
import at.example.einkauf.data.api.bodyOrThrow
import at.example.einkauf.data.prefs.SessionStore
import at.example.einkauf.data.sync.CachedItem
import at.example.einkauf.data.sync.CachedProduct
import at.example.einkauf.data.sync.ItemCache
import at.example.einkauf.data.sync.ItemChangeStore
import at.example.einkauf.data.sync.PendingScan
import at.example.einkauf.data.sync.PendingScanStore
import at.example.einkauf.data.sync.ProductCache
import at.example.einkauf.data.sync.SyncCoordinator
import at.example.einkauf.data.sync.SyncEngine
import at.example.einkauf.data.sync.toCached
import at.example.einkauf.data.sync.upsertKeepingLocal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.builtins.ListSerializer
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.util.UUID

/** Wipes all local data (sign-out, account deletion, leaving a household). */
fun interface LocalDataCleaner {
    suspend fun clearAll()
}

class AccountRepository(
    private val api: ApiFactory,
    private val session: SessionStore,
    private val cleaner: LocalDataCleaner,
) {
    suspend fun signUp(email: String, password: String, name: String, deviceName: String): Household? {
        val r = api.authApi.signUp(SignUpRequest(email.trim(), password, name.trim(), Platform.ANDROID, deviceName)).bodyOrThrow(api)
        cleaner.clearAll()
        session.signedIn(r.token, r.user.id.toString(), r.user.name, r.household?.id?.toString())
        return r.household
    }

    suspend fun signIn(email: String, password: String, deviceName: String): Household? {
        val r = api.authApi.signIn(SignInRequest(email.trim(), password, Platform.ANDROID, deviceName)).bodyOrThrow(api)
        cleaner.clearAll()
        session.signedIn(r.token, r.user.id.toString(), r.user.name, r.household?.id?.toString())
        return r.household
    }

    /** Refreshes user and household from the server; returns null when offline. */
    suspend fun refresh(): at.example.einkauf.api.models.Me? = try {
        val me = api.me.getMe().bodyOrThrow(api)
        session.setUserName(me.user.name)
        val current = session.householdIdNow()
        val fresh = me.household?.id?.toString()
        if (current != fresh) {
            cleaner.clearAll()
            session.setHousehold(fresh)
        }
        me
    } catch (e: IOException) {
        null
    }

    suspend fun signOut() {
        session.pushToken()?.let { token -> runCatching { api.push.deletePushToken(token) } }
        runCatching { api.authApi.signOut() }
        cleaner.clearAll()
        session.clear()
    }

    suspend fun sessions(): List<SessionInfo> = api.me.listSessions().bodyOrThrow(api).sessions

    suspend fun revokeSession(id: String) = api.me.deleteSession(UUID.fromString(id)).bodyOrThrow(api)

    suspend fun deleteAccount() {
        api.me.deleteAccount().bodyOrThrow(api)
        cleaner.clearAll()
        session.clear()
    }
}

class HouseholdRepository(
    private val api: ApiFactory,
    private val session: SessionStore,
    private val cleaner: LocalDataCleaner,
) {
    suspend fun create(name: String): Household {
        val h = api.households.createHousehold(CreateHouseholdRequest(name.trim())).bodyOrThrow(api)
        cleaner.clearAll()
        session.setHousehold(h.id.toString())
        return h
    }

    suspend fun join(code: String): Household {
        val h = api.households.joinHousehold(JoinHouseholdRequest(code.trim())).bodyOrThrow(api)
        if (session.householdIdNow() != h.id.toString()) {
            cleaner.clearAll()
            session.setHousehold(h.id.toString())
        }
        return h
    }

    suspend fun current(): Household = api.households.getHousehold().bodyOrThrow(api)

    suspend fun invite(): Invite = api.households.createInvite().bodyOrThrow(api)

    suspend fun leave() {
        api.households.leaveHousehold().bodyOrThrow(api)
        cleaner.clearAll()
        session.setHousehold(null)
    }
}

class ListRepository(
    private val api: ApiFactory,
    private val session: SessionStore,
    private val items: ItemCache,
    private val changes: ItemChangeStore,
    private val sync: SyncCoordinator,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val listSerializer = ListSerializer(ShoppingList.serializer())
    private val _lists = MutableStateFlow<List<ShoppingList>>(emptyList())
    val lists: StateFlow<List<ShoppingList>> = _lists

    /**
     * Loads lists from the server. Any failure (offline, 5xx during a deploy,
     * 404 after leaving the household elsewhere) falls back to the last known
     * lists instead of failing the caller.
     */
    suspend fun refreshLists(): List<ShoppingList> {
        val fresh = try {
            api.lists.getLists().bodyOrThrow(api).lists.also { session.setCachedLists(api.json.encodeToString(listSerializer, it)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return fallbackLists()
        }
        _lists.value = fresh
        // Items of lists deleted elsewhere must not count in the widget any more.
        items.retainLists(fresh.map { it.id.toString() }.toSet())
        return fresh
    }

    private suspend fun fallbackLists(): List<ShoppingList> {
        val cached = session.cachedLists()?.let { runCatching { api.json.decodeFromString(listSerializer, it) }.getOrNull() }
        return (cached ?: _lists.value).also { _lists.value = it }
    }

    /** Forgets the lists of the previous account or household. */
    fun reset() {
        _lists.value = emptyList()
    }

    fun observeItems(listId: String): Flow<List<CachedItem>> = items.observe(listId)

    fun openCount(): Flow<Int> = items.openCount()

    suspend fun sync(listIds: List<String>) = sync.syncNow(listIds)

    /**
     * Optimistic local change, sent now or later (SPEC §5.4). Starts from the
     * current cached row (not the UI's copy, which may be older) and queues one
     * change for all edited fields.
     */
    suspend fun update(itemId: String, status: ItemStatus? = null, quantity: Int? = null, name: String? = null) {
        val current = items.get(itemId) ?: return
        val q = quantity?.coerceIn(1, 999)?.takeIf { it != current.quantity }
        val n = name?.trim()?.take(200)?.takeIf { it.isNotEmpty() && it != current.name }
        val st = status?.takeIf { it != current.status }
        if (q == null && n == null && st == null) return
        items.upsert(
            listOf(
                current.copy(
                    status = st ?: current.status,
                    quantity = q ?: current.quantity,
                    name = n ?: current.name,
                    needsName = if (n != null) false else current.needsName,
                ),
            ),
        )
        changes.add(ItemChange(itemId, current.version, status = st, quantity = q, name = n, changedAtMillis = clock.millis()))
        sync.kick()
    }

    suspend fun setStatus(item: CachedItem, status: ItemStatus) = update(item.id, status = status)

    suspend fun setQuantity(item: CachedItem, quantity: Int) = update(item.id, quantity = quantity)

    suspend fun rename(item: CachedItem, name: String) = update(item.id, name = name)

    /** Deleting needs the network (no tombstone queue on the device); restores the row on failure. */
    suspend fun delete(item: CachedItem) {
        items.delete(listOf(item.id))
        try {
            val r = api.items.deleteItem(UUID.fromString(item.id))
            if (!r.isSuccessful && r.code() != 404) throw ApiException(r.code(), api.errorCode(r))
            changes.removeForItem(item.id)
        } catch (e: Exception) {
            items.upsert(listOf(item))
            throw e
        }
    }

    suspend fun add(listId: String, name: String, quantity: Int, category: Category?): Item {
        val item = api.items.createItem(
            UUID.fromString(listId),
            CreateItemRequest(name.trim(), quantity.coerceIn(1, 999), category?.let { ApiCategory.decode(it.apiValue) }),
        ).bodyOrThrow(api)
        items.upsert(listOf(item.toCached()))
        return item
    }

    suspend fun suggestions(query: String): List<Suggestion> =
        if (query.isBlank()) emptyList() else api.items.getItemSuggestions(query.trim()).bodyOrThrow(api).suggestions

    suspend fun clearChecked(listId: String) {
        val deleted = api.items.clearCheckedItems(UUID.fromString(listId)).bodyOrThrow(api)
        items.delete(deleted.deleted.map { it.toString() })
    }

    suspend fun createList(name: String): ShoppingList =
        api.lists.createList(CreateListRequest(name.trim())).bodyOrThrow(api).also { refreshLists() }

    suspend fun renameList(id: String, name: String) {
        api.lists.updateList(UUID.fromString(id), UpdateListRequest(name = name.trim())).bodyOrThrow(api)
        refreshLists()
    }

    suspend fun makeDefault(id: String) {
        api.lists.updateList(UUID.fromString(id), UpdateListRequest(isDefault = true)).bodyOrThrow(api)
        refreshLists()
    }

    suspend fun deleteList(id: String) {
        api.lists.deleteList(UUID.fromString(id)).bodyOrThrow(api)
        items.replaceList(id, emptyList())
        session.set(id, null)
        refreshLists()
    }

    /** Applies a live event (SSE) to the cache; queued local taps stay visible. */
    suspend fun applyRemote(item: Item) {
        val local = items.get(item.id.toString())
        // Ignore stale events (an older version arriving after a newer local state).
        if (local != null && local.version > item.version) return
        items.upsertKeepingLocal(listOf(item.toCached()), changes)
    }

    suspend fun applyRemoteDelete(id: String) = items.delete(listOf(id))
}

/** Result of a scan as far as the device knows it right away. */
data class LocalScan(val clientEventId: String, val ean: String, val mode: String, val quantity: Int, val cached: CachedProduct?)

sealed interface UndoOutcome {
    data object Undone : UndoOutcome
    data object Expired : UndoOutcome
}

class ScanRepository(
    private val api: ApiFactory,
    private val scans: PendingScanStore,
    private val products: ProductCache,
    private val engine: SyncEngine,
    private val sync: SyncCoordinator,
    private val items: ItemCache,
    private val changes: ItemChangeStore,
    private val clock: Clock = Clock.systemUTC(),
) {
    /** Server results of sent scans. */
    val results: SharedFlow<ScanResult> = engine.results

    val pendingCount: Flow<Int> = scans.count()

    /** Queues a normalized EAN (SPEC §7: always `pending_scans` first) and starts sending. */
    suspend fun submit(
        ean: String,
        add: Boolean,
        quantity: Int,
        listId: String?,
        clientEventId: String = UUID.randomUUID().toString(),
    ): LocalScan {
        val scan = PendingScan(
            clientEventId = clientEventId,
            ean = ean,
            mode = if (add) "add" else "remove",
            quantity = quantity.coerceIn(1, 99),
            scannedAt = Instant.now(clock).toString(),
            listId = listId,
        )
        scans.add(scan)
        sync.kick()
        return LocalScan(scan.clientEventId, ean, scan.mode, scan.quantity, products.get(ean))
    }

    suspend fun undo(clientEventId: String): UndoOutcome {
        if (engine.cancelPending(clientEventId)) return UndoOutcome.Undone
        // The scan was sent (maybe without an answer): make sure the server has it before undoing.
        if (engine.flushScans() == at.example.einkauf.data.sync.SyncOutcome.Retry) throw IOException("scan not delivered yet")
        val r = api.scans.undoScan(UUID.fromString(clientEventId))
        return when {
            r.isSuccessful -> {
                r.body()?.let { body ->
                    body.item?.let { items.upsertKeepingLocal(listOf(it.toCached()), changes) }
                    body.deletedItemId?.let { items.delete(listOf(it.toString())) }
                }
                UndoOutcome.Undone
            }
            r.code() == 409 || r.code() == 404 -> UndoOutcome.Expired
            else -> throw ApiException(r.code(), api.errorCode(r))
        }
    }

    suspend fun history(): List<ScanHistoryEntry> = api.scans.getScanHistory(50).bodyOrThrow(api).scans

    suspend fun cachedProduct(ean: String): CachedProduct? = products.get(ean)
}

class ProductRepository(private val api: ApiFactory, private val products: ProductCache) {
    suspend fun unknown(): List<UnknownProduct> = api.products.getUnknownProducts().bodyOrThrow(api).products

    suspend fun name(ean: String, name: String, category: Category?): Product {
        val p = api.products.putProductOverride(
            ean,
            ProductOverrideRequest(name.trim(), category?.let { ApiCategory.decode(it.apiValue) }),
        ).bodyOrThrow(api)
        products.upsert(p.toCached())
        return p
    }
}

class PushRepository(private val api: ApiFactory, private val session: SessionStore) {
    /** Registers the FCM token; called on start and whenever FCM rotates it. */
    suspend fun register(token: String) {
        session.setPushToken(token)
        if (session.token() == null) return
        api.push.registerPushToken(PushTokenRequest(PushTokenRequest.Platform.FCM, token)).bodyOrThrow(api)
    }

    /** Server-side push tokens belong to a session; a new sign-in needs the device token again. */
    suspend fun registerStored() {
        session.pushToken()?.let { register(it) }
    }
}
