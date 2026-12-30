package pw.pawchive.data

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.Room
import androidx.room.withTransaction
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.*
import kotlinx.serialization.json.decodeToSequence
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.JsonPrimitive
import androidx.sqlite.db.SupportSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.room.migration.Migration
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.TimeUnit
import java.io.IOException
import java.util.UUID

const val POPULAR_CACHE_MS = 21_600_000L

private val Context.preferences by preferencesDataStore("pawchive")
data class AccountState(val username: String? = null, val restoring: Boolean = true) { val owner get() = username?.let { "account:$it" } ?: "guest" }
data class FeedStatus(val running: Boolean = false, val error: String? = null, val checked: Int = 0, val total: Int = 0)

@OptIn(ExperimentalCoroutinesApi::class)
class PawRepository(private val context: Context, private val scope: CoroutineScope,
    publicClient: OkHttpClient? = null, database: PawDatabase? = null, sessionClient: OkHttpClient? = null) {
    val localProfiles = LocalProfileStore(context.applicationContext)
    val db = database ?: Room.databaseBuilder(context, PawDatabase::class.java, "pawchive.db")
        .addMigrations(object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE creators ADD COLUMN indexed INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE creators ADD COLUMN favorited INTEGER NOT NULL DEFAULT 0")
            }
        }, object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE collections ADD COLUMN folderId TEXT NOT NULL DEFAULT 'default'")
                db.execSQL("ALTER TABLE collections ADD COLUMN favoriteRank INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE TABLE IF NOT EXISTS favorite_folders (owner TEXT NOT NULL, id TEXT NOT NULL, name TEXT NOT NULL, created INTEGER NOT NULL, PRIMARY KEY(owner, id))")
            }
        }, object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE downloads ADD COLUMN postKey TEXT")
                db.execSQL("ALTER TABLE downloads ADD COLUMN directory TEXT NOT NULL DEFAULT ''")
                db.execSQL("CREATE TABLE IF NOT EXISTS download_works (`key` TEXT NOT NULL PRIMARY KEY, folder TEXT NOT NULL, title TEXT NOT NULL, author TEXT NOT NULL, cover TEXT)")
            }
        }, object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE downloads ADD COLUMN workOrder INTEGER")
                db.execSQL("ALTER TABLE downloads ADD COLUMN archiveId TEXT")
                db.execSQL("ALTER TABLE downloads ADD COLUMN archiveName TEXT")
            }
        }, object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_creators_indexed` ON `creators` (`indexed`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_creators_favorited` ON `creators` (`favorited`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_creators_service` ON `creators` (`service`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_downloads_postKey_url` ON `downloads` (`postKey`, `url`)")
            }
        }).build()
    val dao = db.dao()
    val publicClient by lazy { publicClient ?: siteClient() }
    val api by lazy { pawApi(this.publicClient.newBuilder().readTimeout(25, TimeUnit.SECONDS).build()) }
    private val creatorCache = BoundedCache<String, Creator>(2_000)
    private val missingAuthorCache = BoundedCache<String, Long>(256)
    private val postCache = BoundedCache<String, Post>(64)
    private val previewPostSeeds = BoundedCache<String, Pair<Post, Creator?>>(32)
    private val creatorIndexVersion = AtomicLong(0)
    private val hasCreatorsFlag = AtomicBoolean(false)
    private val defaultAuthorPages = BoundedCache<SearchFilters, Pair<Long, List<Creator>>>(16)
    private fun invalidateAuthorCaches() {
        creatorIndexVersion.incrementAndGet()
        defaultAuthorPages.clear()
        missingAuthorCache.clear()
    }
    /** Seed lightweight in-memory preview data right before navigating to a detail screen. */
    fun seedPostPreview(post: Post, creator: Creator? = null) {
        val resolvedCreator = creator ?: creatorCache.get(post.authorKey)
        previewPostSeeds.put(post.key, post to resolvedCreator)
    }
    fun peekPostPreview(service: String, user: String, id: String): Pair<Post, Creator?>? =
        previewPostSeeds.get("$service:$user:$id")
    private val ascendingSearchRequests = AscendingSearchRequests()
    private val ascendingSearchApi by lazy {
        object : PawApi by api {
            override suspend fun posts(query: String, offset: Int, hide: String?, only: String?): List<Post> =
                ascendingSearchRequests.run { api.posts(query, offset, hide, only) }
        }
    }
    private val vault = SessionVault(context)
    private class AccountNetwork(createClient: () -> OkHttpClient) {
        val client by lazy(createClient)
        val api by lazy { pawApi(client) }
    }
    @Volatile private var accountNetwork = AccountNetwork { sessionClient ?: siteClient() }
    private val generation = AtomicLong(0)
    private val sessionMutex = Mutex()
    private val collectionMutex = Mutex()
    private val indexMutex = Mutex()
    private val feedMutex = Mutex()
    private val profileGate = Semaphore(3)
    private val profileLocks = Array(64) { Mutex() }
    val account = MutableStateFlow(AccountState())
    val feedStatus = MutableStateFlow(FeedStatus())
    val indexLoading = MutableStateFlow(false)
    val appearance = AppearancePreferences(context)
    val dark: Flow<Boolean?> = appearance.state.filterNotNull().map { it.dark }.distinctUntilChanged()
    val hideMediaLessWorks: Flow<Boolean> = context.preferences.data.map { it[booleanPreferencesKey("hide_media_less_works")] ?: false }.distinctUntilChanged()
    suspend fun setHideMediaLessWorks(value: Boolean) { context.preferences.edit { it[booleanPreferencesKey("hide_media_less_works")] = value } }
    val hideSuspectedNovels: Flow<Boolean> = context.preferences.data.map { it[booleanPreferencesKey("hide_suspected_novels")] ?: false }.distinctUntilChanged()
    suspend fun setHideSuspectedNovels(value: Boolean) { context.preferences.edit { it[booleanPreferencesKey("hide_suspected_novels")] = value } }
    private val homeWorkLayoutKey = stringPreferencesKey("home_work_layout")
    val homeWorkLayout: Flow<HomeWorkLayout> = context.preferences.data.map { preferences ->
        HomeWorkLayout.entries.firstOrNull { it.preference == preferences[homeWorkLayoutKey] } ?: HomeWorkLayout.TWO_COLUMNS
    }.distinctUntilChanged()
    suspend fun setHomeWorkLayout(value: HomeWorkLayout) {
        context.preferences.edit { it[homeWorkLayoutKey] = value.preference }
    }
    private val authorSideCoverKey = booleanPreferencesKey("author_side_cover")
    val authorSideCover = context.preferences.data.map { it[authorSideCoverKey] ?: false }.distinctUntilChanged()
    suspend fun setAuthorSideCover(value: Boolean) {
        context.preferences.edit { it[authorSideCoverKey] = value }
    }
    private val compactFeedKey = booleanPreferencesKey("compact_feed")
    private val deleteArchiveKey = booleanPreferencesKey("delete_archive_after_extract")
    val deleteArchiveAfterExtract = context.preferences.data.map { it[deleteArchiveKey] ?: false }.distinctUntilChanged()
    suspend fun setDeleteArchiveAfterExtract(value: Boolean) {
        context.preferences.edit { it[deleteArchiveKey] = value }
    }
    private val downloadWorkOrderKey = stringPreferencesKey("download_work_order")
    val downloadWorkOrder: Flow<List<String>> = context.preferences.data.map { preferences ->
        preferences[downloadWorkOrderKey]?.let { raw ->
            runCatching { wireJson.decodeFromString<List<String>>(raw) }.getOrNull()
        }.orEmpty()
    }.distinctUntilChanged()
    suspend fun setDownloadWorkOrder(keys: List<String>) {
        context.preferences.edit { it[downloadWorkOrderKey] = wireJson.encodeToString(keys) }
    }
    val compactFeed: Flow<Boolean> = context.preferences.data.map { it[compactFeedKey] ?: false }.distinctUntilChanged()
    suspend fun setCompactFeed(value: Boolean) {
        context.preferences.edit { it[compactFeedKey] = value }
    }
    private val novelGate = Semaphore(3)

    /** Emit ready results in site order, before they can enter the visible list. */
    suspend fun filterSearchNovels(posts: List<Post>, onKept: (List<Post>) -> Unit): Int = coroutineScope {
        val candidates = withContext(Dispatchers.Default) { posts.map { it.takeIf(Post::novelCandidate)?.let { post -> "novel.v1:${post.key}" } } }
        val keys = candidates.filterNotNull()
        val cached = if (keys.isEmpty()) emptyMap() else dao.metadataRows(keys).associate { it.key to it.value }
        val decisions = posts.mapIndexed { index, post ->
            candidates[index]?.let { key ->
                async(Dispatchers.Default) {
                    decideNovelVisibility(post, key, cached[key]) {
                        novelGate.withPermit { api.post(post.service, post.user, post.id) }
                    }
                }
            }
        }
        val ready = mutableListOf<Post>()
        val updates = mutableListOf<Metadata>()
        var keptCount = 0
        for ((index, post) in posts.withIndex()) {
            val decision = decisions[index]
            if (decision != null && !decision.isCompleted && ready.isNotEmpty()) {
                onKept(ready.toList())
                ready.clear()
            }
            val result = decision?.await()
            result?.second?.let(updates::add)
            if (decision == null || result?.first == true) {
                ready += post.compact()
                keptCount++
            }
        }
        if (ready.isNotEmpty()) onKept(ready)
        if (updates.isNotEmpty()) db.withTransaction {
            dao.metadata(updates)
            dao.novelVerdictMetadata()
                .sortedByDescending { row -> runCatching { wireJson.decodeFromString<NovelVerdict>(row.value).checkedAt }.getOrDefault(0) }
                .drop(1000).forEach { dao.removeMetadata(it.key) }
        }
        keptCount
    }

    val readerSettings: Flow<ReaderSettings> = context.preferences.data.map {
        it[stringPreferencesKey("reader_options")]?.let { raw -> runCatching { wireJson.decodeFromString<ReaderSettings>(raw) }.getOrNull() } ?: ReaderSettings()
    }.flowOn(Dispatchers.Default)
    suspend fun setReaderSettings(value: ReaderSettings) { context.preferences.edit { it[stringPreferencesKey("reader_options")] = wireJson.encodeToString(value) } }
    suspend fun setDark(dark: Boolean) { appearance.setDark(dark) }

    init { scope.launch(Dispatchers.IO) {
        appearance.migrate { context.preferences.data.first()[booleanPreferencesKey("dark")] }
    } }

    init { scope.launch(Dispatchers.IO) {
        val saved = vault.load()
        if (saved != null) {
            val jar = persistentJar(saved.username, saved.cookies)
            accountNetwork = AccountNetwork { siteClient(jar) }
            account.value = AccountState(saved.username, false)
            // Network failure retains encrypted login; only explicit unauthorized invalidates it.
            runCatching { syncFollowedAuthors() }.onFailure {
                if (it is retrofit2.HttpException && it.code() == 401) logout()
            }
        } else account.value = AccountState(restoring = false)
    } }

    private fun persistentJar(username: String, initial: List<String>): SiteCookieJar {
        val token = generation.get()
        return SiteCookieJar(initial) { cookies -> if (generation.get() == token) vault.save(StoredSession(username, cookies)) }
    }

    suspend fun login(username: String, password: String) = withContext(Dispatchers.IO) { sessionMutex.withLock {
        require(username.isNotBlank() && password.isNotEmpty()) { "请输入用户名和密码" }
        val jar = SiteCookieJar()
        val candidate = siteClient(jar)
        val html = candidate.newCall(Request.Builder().url("$SITE/account/login").build()).await().requireSuccess().use { it.body!!.string() }
        val form = FormBody.Builder().add("username", username.trim()).add("password", password).add("location", "/account")
        Jsoup.parse(html).select("form#login_form input[type=hidden][name]").forEach {
            if (it.attr("name") !in setOf("username", "password", "location")) form.add(it.attr("name"), it.attr("value"))
        }
        candidate.newCall(Request.Builder().url("$SITE/account/login").header("Origin", SITE).post(form.build()).build()).await().requireSuccess().close()
        // A 302 or a cookie is insufficient: verify an authenticated endpoint before adopting session.
        val verified = pawApi(candidate).favoriteAuthors()
        generation.incrementAndGet()
        vault.save(StoredSession(username.trim(), jar.snapshot()))
        val authenticatedJar = persistentJar(username.trim(), jar.snapshot())
        accountNetwork = AccountNetwork { siteClient(authenticatedJar) }
        account.value = AccountState(username.trim(), false)
        replaceAuthors(account.value.owner, verified)
        syncFavorites()
    } }

    suspend fun logout() = withContext(Dispatchers.IO) {
        val oldClient = accountNetwork.client
        expireSession(generation.get())
        runCatching { oldClient.newCall(Request.Builder().url("$SITE/account/logout").build()).await().close() }
    }
    private fun expireSession(token: Long) {
        if (!generation.compareAndSet(token, token + 1)) return
        accountNetwork = AccountNetwork { siteClient() }
        vault.clear(); account.value = AccountState(restoring = false)
    }

    fun followed(): Flow<List<Creator>> = account.flatMapLatest { state -> dao.watchCollection(state.owner, "author").map { rows -> rows.map { wireJson.decodeFromString<Creator>(it.payload) } } }.flowOn(Dispatchers.Default)
    private val historyLimit = 500
    fun collected(kind: String): Flow<List<Post>> = account.flatMapLatest { state ->
        val rows = if (kind == "history") dao.watchHistory(state.owner, historyLimit) else dao.watchCollection(state.owner, kind)
        var parsed = emptyMap<String, Pair<String, Post>>()
        rows.map { collection ->
            val next = HashMap<String, Pair<String, Post>>(collection.size)
            collection.map { row ->
                val entry = parsed[row.key]?.takeIf { it.first == row.payload }
                    ?: (row.payload to wireJson.decodeFromString<Post>(row.payload))
                next[row.key] = entry
                entry.second
            }.also { parsed = next }
        }
    }.flowOn(Dispatchers.Default)
    fun favoriteLibrary(): Flow<FavoriteLibrary> = account.map { it.owner }.distinctUntilChanged().flatMapLatest { owner ->
        combine(dao.watchFavoriteFolders(owner), dao.watchFavoriteRows(owner)) { folders, works ->
            FavoriteLibrary(owner, listOf(DefaultFavorites) + folders.map { FavoriteFolder(it.id, it.name) },
                works.map { FavoriteEntry(wireJson.decodeFromString(it.payload), it.folderId) })
        }
    }.flowOn(Dispatchers.Default)

    suspend fun favoriteAuthorNames(authorKeys: Collection<String>): Map<String, String> =
        cachedAuthors(authorKeys).mapValues { it.value.name }

    suspend fun cachedAuthors(authorKeys: Collection<String>): Map<String, Creator> = withContext(Dispatchers.IO) {
        val unique = authorKeys.distinct()
        if (unique.isEmpty()) return@withContext emptyMap()
        val result = HashMap<String, Creator>(unique.size)
        val misses = ArrayList<String>()
        for (key in unique) {
            val hit = creatorCache.get(key)
            if (hit != null) result[key] = hit else misses += key
        }
        if (misses.isNotEmpty()) {
            misses.chunked(400).forEach { chunk ->
                dao.creatorsByKey(chunk).forEach { row ->
                    val creator = wireJson.decodeFromString<Creator>(row.payload)
                    creatorCache.put(row.key, creator)
                    result[row.key] = creator
                }
            }
        }
        result
    }

    suspend fun hasCreatorIndex(): Boolean = withContext(Dispatchers.IO) {
        if (hasCreatorsFlag.get()) return@withContext true
        (dao.creatorCount() > 0).also { if (it) hasCreatorsFlag.set(true) }
    }
    fun blockedAuthors(): Flow<List<Creator>> = account.flatMapLatest { state -> dao.watchCollection(state.owner, "blocked").map { rows -> rows.map { row ->
        // 0.1.6 stored a representative post under the author key. Read it as an author.
        val json = wireJson.parseToJsonElement(row.payload).jsonObject
        if ("user" in json) {
            val post = wireJson.decodeFromString<Post>(row.payload)
            dao.creator(post.authorKey)?.let { wireJson.decodeFromString<Creator>(it.payload) } ?: Creator(post.user, post.service, post.user)
        } else wireJson.decodeFromString<Creator>(row.payload)
    }.distinctBy { it.key } } }.flowOn(Dispatchers.IO)
    suspend fun blockAuthor(creator: Creator, selected: Boolean) {
        val owner = account.value.owner
        if (selected) dao.collect(CollectionRow(owner, "blocked", creator.key, System.currentTimeMillis(), wireJson.encodeToString(creator)))
        else dao.uncollect(owner, "blocked", creator.key)
    }
    suspend fun localCollection(kind: String, post: Post, selected: Boolean) {
        require(kind == "later" || kind == "blocked")
        if (kind == "blocked") {
            val creator = cachedAuthors(listOf(post.authorKey))[post.authorKey] ?: Creator(post.user, post.service, post.user)
            blockAuthor(creator, selected); return
        }
        val owner = account.value.owner
        if (selected) dao.collect(CollectionRow(owner, kind, post.key, System.currentTimeMillis(), wireJson.encodeToString(post.compact())))
        else dao.uncollect(owner, kind, post.key)
    }
    fun feed(): Flow<List<Post>> = account.flatMapLatest { state ->
        val rows = dao.watchPosts("${state.owner}:feed")
        var parsed = emptyMap<String, Pair<String, Post>>()
        rows.map { list ->
            val next = HashMap<String, Pair<String, Post>>(list.size)
            var sorted = true
            var previousTime = Long.MAX_VALUE
            val decoded = list.map { row ->
                val entry = parsed[row.key]?.takeIf { it.first == row.payload }
                    ?: (row.payload to wireJson.decodeFromString<Post>(row.payload))
                next[row.key] = entry
                val time = entry.second.feedTimestamp
                if (time > previousTime) sorted = false
                previousTime = time
                entry.second
            }
            parsed = next
            if (sorted) decoded else decoded.sortedByDescending { it.feedTimestamp }
        }
    }.flowOn(Dispatchers.Default)
    suspend fun cachedPosts(scope: String): List<Post> = withContext(Dispatchers.Default) { dao.posts(scope).map { wireJson.decodeFromString<Post>(it.payload) } }
    private suspend fun cachedDownloadPosts(key: String): List<Post> {
        val parts = key.split(':', limit = 3)
        if (parts.size != 3) return emptyList()
        val scopes = listOf("post:$key", "public:author:${parts[0]}:${parts[1]}", "public:home:popular")
        return dao.cachedPostPayloads(key, scopes).mapNotNull { payload ->
            runCatching { wireJson.decodeFromString<Post>(payload) }.getOrNull()
        }
    }

    suspend fun cachedDownloadArtwork(key: String): RemoteFile? = cachedDownloadPosts(key).firstNotNullOfOrNull(Post::cover)

    suspend fun cachedDownloadFiles(key: String): List<RemoteFile> = cachedDownloadPosts(key).maxByOrNull { it.files.size }?.files.orEmpty()

    suspend fun downloadedArtwork(key: String): RemoteFile? = dao.metadata(downloadArtworkKey(key))?.let {
        runCatching { wireJson.decodeFromString<RemoteFile>(it) }.getOrNull()
    }

    suspend fun rememberDownloadArtwork(work: DownloadWork, artwork: RemoteFile) = db.withTransaction {
        if (work.cover != artwork.thumbnail) dao.downloadWork(work.copy(cover = artwork.thumbnail))
        dao.metadata(Metadata(downloadArtworkKey(work.key), wireJson.encodeToString(artwork)))
    }

    suspend fun backfillDownloadArtwork(posts: List<Post>) = withContext(Dispatchers.IO) {
        val artworkByWork = posts.mapNotNull { post -> post.cover?.let { post.key to it } }.toMap()
        if (artworkByWork.isEmpty()) return@withContext
        db.withTransaction {
            val existing = dao.downloadWorksByKey(artworkByWork.keys.toList())
            if (existing.isEmpty()) return@withTransaction
            val recorded = dao.metadataRows(existing.map { downloadArtworkKey(it.key) }).mapTo(HashSet()) { it.key }
            for (work in existing) {
                if (downloadArtworkKey(work.key) in recorded) continue
                val artwork = artworkByWork.getValue(work.key)
                if (work.cover != artwork.thumbnail) dao.downloadWork(work.copy(cover = artwork.thumbnail))
                dao.metadata(Metadata(downloadArtworkKey(work.key), wireJson.encodeToString(artwork)))
            }
        }
    }

    private fun downloadArtworkKey(key: String): String = "download.artwork:$key"

    private suspend fun replaceAuthors(owner: String, authors: List<Creator>) = db.withTransaction {
        val previous = dao.collection(owner, "author").associate { it.key to it.payload }
        if (previous.size == authors.size && authors.all { previous[it.key] == wireJson.encodeToString(it) }) return@withTransaction
        dao.clearCollection(owner, "author")
        authors.forEach { dao.collect(CollectionRow(owner, "author", it.key, it.timestamp, wireJson.encodeToString(it))) }
    }
    suspend fun syncFollowedAuthors(): List<Creator> = withContext(Dispatchers.IO) { collectionMutex.withLock {
        val state = account.value
        if (state.username == null) return@withLock dao.collection(state.owner, "author").map { wireJson.decodeFromString<Creator>(it.payload) }
        val token = generation.get()
        val authors = try { accountNetwork.api.favoriteAuthors() } catch (e: retrofit2.HttpException) {
            if (e.code() == 401) { expireSession(token); throw IOException("登录已失效，请重新登录") }; throw e
        }
        if (token != generation.get()) throw CancellationException("Account changed")
        db.withTransaction { replaceAuthors(state.owner, authors) }
        authors
    } }

    suspend fun syncFavorites() = withContext(Dispatchers.IO) { collectionMutex.withLock {
        val state = account.value; if (state.username == null) return@withLock
        val token = generation.get(); val requestApi = accountNetwork.api
        val authors: List<Creator>
        val posts: List<Post>
        try { authors = requestApi.favoriteAuthors(); posts = requestApi.favoritePosts() }
        catch (e: retrofit2.HttpException) {
            if (e.code() == 401) { expireSession(token); throw IOException("登录已失效，请重新登录") }
            throw e
        }
        if (token != generation.get()) return@withLock
        db.withTransaction {
            replaceAuthors(state.owner, authors)
            val previous = dao.favoriteRows(state.owner)
            val incoming = reconcileFavorites(state.owner, previous, posts, System.currentTimeMillis())
            val keys = incoming.mapTo(HashSet(), CollectionRow::key)
            previous.filterNot { it.key in keys }.map(CollectionRow::key).chunked(400).forEach { dao.removeFavoriteRows(state.owner, it) }
            val oldByKey = previous.associateBy(CollectionRow::key)
            val changed = incoming.filter { oldByKey[it.key] != it }
            if (changed.isNotEmpty()) dao.collectAll(changed)
        }
    } }

    suspend fun follow(author: Creator, selected: Boolean) = changeCollection("author", author.key, author.service, author.id, null, wireJson.encodeToString(author), selected)
    suspend fun createFavoriteFolder(name: String, owner: String): FavoriteFolder = withContext(Dispatchers.IO) { collectionMutex.withLock {
        requireFavoriteOwner(owner)
        val cleanName = validateFavoriteFolderName(owner, name)
        val id = UUID.randomUUID().toString()
        dao.insertFavoriteFolder(FavoriteFolderRow(owner, id, cleanName, System.currentTimeMillis()))
        FavoriteFolder(id, cleanName)
    } }

    suspend fun renameFavoriteFolder(owner: String, id: String, name: String): FavoriteFolder = withContext(Dispatchers.IO) { collectionMutex.withLock {
        requireFavoriteOwner(owner)
        require(id != DefaultFavoriteFolder) { "默认收藏夹不可重命名" }
        val cleanName = validateFavoriteFolderName(owner, name, exceptId = id)
        require(dao.renameFavoriteFolder(owner, id, cleanName) == 1) { "收藏夹已不可用" }
        FavoriteFolder(id, cleanName)
    } }

    private suspend fun validateFavoriteFolderName(owner: String, name: String, exceptId: String? = null): String {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty() && cleanName.length <= 40) { "收藏夹名称需为 1–40 个字符" }
        require(!cleanName.equals(DefaultFavorites.name, true) &&
            dao.favoriteFolders(owner).none { it.id != exceptId && it.name.equals(cleanName, true) }) { "已有同名收藏夹" }
        return cleanName
    }

    suspend fun favorite(post: Post, selected: Boolean, folderId: String? = null, owner: String = account.value.owner) = withContext(Dispatchers.IO) { collectionMutex.withLock {
        val state = requireFavoriteOwner(owner)
        val token = generation.get()
        val existing = dao.favoriteRow(owner, post.key)
        val target = folderId ?: existing?.folderId ?: DefaultFavoriteFolder
        if (selected) requireFavoriteFolder(owner, target)
        if (selected == (existing != null) && (!selected || target == existing?.folderId)) return@withLock
        if (state.username != null && selected != (existing != null)) {
            updateSiteFavorite(post.service, post.user, post.id, selected, token)
        }
        if (token != generation.get()) throw CancellationException("Account changed")
        db.withTransaction {
            if (selected) {
                val now = System.currentTimeMillis()
                val rank = (dao.favoriteRows(owner).maxOfOrNull(CollectionRow::displayRank) ?: 0L).coerceAtLeast(now) + 1
                dao.collect(existing?.copy(folderId = target, favoriteRank = rank)
                    ?: CollectionRow(owner, "favorite", post.key, now, wireJson.encodeToString(post.compact()), target, rank))
            } else dao.uncollect(owner, "favorite", post.key)
        }
    } }

    suspend fun moveFavorites(owner: String, source: String, target: String, keys: Set<String>) = withContext(Dispatchers.IO) { collectionMutex.withLock {
        requireFavoriteOwner(owner)
        if (target == source || keys.isEmpty()) return@withLock
        requireFavoriteFolder(owner, target)
        db.withTransaction {
            val all = dao.favoriteRows(owner)
            val moving = all.filter { it.folderId == source && it.key in keys }
            val top = (all.maxOfOrNull(CollectionRow::displayRank) ?: 0L).coerceAtLeast(System.currentTimeMillis())
            if (moving.isNotEmpty()) dao.collectAll(moving.mapIndexed { index, row ->
                row.copy(folderId = target, favoriteRank = top + moving.size - index)
            })
        }
    } }

    suspend fun deleteFavoriteFolders(owner: String, ids: Set<String>) = withContext(Dispatchers.IO) { collectionMutex.withLock {
        requireFavoriteOwner(owner)
        val custom = (ids - DefaultFavoriteFolder).toList()
        db.withTransaction {
            custom.chunked(500).forEach { batch ->
                dao.reassignFavoriteFolders(owner, batch, DefaultFavoriteFolder)
                dao.deleteFavoriteFolders(owner, batch)
            }
        }
    } }

    suspend fun reorderFavorites(owner: String, folder: String, keys: List<String>) = withContext(Dispatchers.IO) { collectionMutex.withLock {
        requireFavoriteOwner(owner)
        db.withTransaction {
            val all = dao.favoriteRows(owner)
            val rows = all.filter { it.folderId == folder }
            val requested = keys.toSet()
            val byKey = rows.associateBy(CollectionRow::key)
            val ordered = rows.filterNot { it.key in requested } + keys.distinct().mapNotNull(byKey::get)
            if (rows == ordered) return@withTransaction
            val top = (all.maxOfOrNull(CollectionRow::displayRank) ?: 0L).coerceAtLeast(System.currentTimeMillis())
            dao.collectAll(ordered.mapIndexed { index, row -> row.copy(favoriteRank = top + ordered.size - index) })
        }
    } }

    private fun requireFavoriteOwner(owner: String): AccountState = account.value.also {
        if (it.owner != owner || it.restoring) throw CancellationException("Account changed")
    }

    private suspend fun requireFavoriteFolder(owner: String, id: String) {
        require(id == DefaultFavoriteFolder || dao.favoriteFolders(owner).any { it.id == id }) { "收藏夹已不可用" }
    }

    private suspend fun updateSiteFavorite(service: String, user: String, post: String?, selected: Boolean, token: Long) {
        val path = "${if (post == null) "creator" else "post"}/${segment(service)}/${segment(user)}" + (post?.let { "/${segment(it)}" } ?: "")
        val request = Request.Builder().url("$SITE/api/v1/favorites/$path")
        if (selected) request.post(ByteArray(0).toRequestBody()) else request.delete()
        accountNetwork.client.newCall(request.build()).await().use { response ->
            if (response.code == 401) { expireSession(token); throw IOException("登录已失效，请重新登录") }
            response.requireSuccess()
        }
    }

    private suspend fun changeCollection(kind: String, key: String, service: String, user: String, post: String?, payload: String, selected: Boolean) = withContext(Dispatchers.IO) { collectionMutex.withLock {
        val state = account.value; val token = generation.get()
        if (state.username != null) updateSiteFavorite(service, user, post, selected, token)
        if (token == generation.get()) {
            if (selected) dao.collect(CollectionRow(state.owner, kind, key, System.currentTimeMillis(), payload)) else dao.uncollect(state.owner, kind, key)
        }
    } }
    suspend fun history(post: Post, owner: String) = withContext(Dispatchers.IO) {
        if (owner != account.value.owner || account.value.restoring) return@withContext
        val row = CollectionRow(owner, "history", post.key, System.currentTimeMillis(), wireJson.encodeToString(post.compact()))
        db.withTransaction {
            dao.collect(row)
            dao.trimHistory(owner, historyLimit)
        }
    }

    suspend fun removeLocalWorks(owner: String, kind: String, keys: Set<String>) = withContext(Dispatchers.IO) {
        require(kind == "history" || kind == "later")
        requireFavoriteOwner(owner)
        db.withTransaction { keys.toList().chunked(500).forEach { dao.uncollectMany(owner, kind, it) } }
    }

    @OptIn(ExperimentalSerializationApi::class)
    suspend fun refreshCreatorIndex(force: Boolean = false) = withContext(Dispatchers.IO) { indexMutex.withLock {
        val last = dao.metadata("index.checked")?.toLongOrNull() ?: 0
        if (!force && System.currentTimeMillis() - last < 120_000 && dao.creatorCount() > 0) return@withLock
        indexLoading.value = true
        try {
            val builder = Request.Builder().url("$SITE/api/v1/creators")
            dao.metadata("index.modified")?.let { builder.header("If-Modified-Since", it) }
            publicClient.newCall(builder.build()).await().use { response ->
                if (response.code != 304) {
                    response.requireSuccess()
                    val sequence = wireJson.decodeToSequence<Creator>(response.body!!.byteStream(), DecodeSequenceMode.ARRAY_WRAPPED)
                    var anyChanged = false
                    sequence.chunked(500).forEach { chunk ->
                        currentCoroutineContext().ensureActive()
                        val existing = dao.creatorsByKey(chunk.map { it.key }).associateBy { it.key }
                        val changed = chunk.map { it to it.creatorRow() }.filter { existing[it.second.key] != it.second }
                        if (changed.isNotEmpty()) {
                            dao.creators(changed.map { it.second })
                            changed.forEach { (creator, _) -> creatorCache.put(creator.key, creator) }
                            anyChanged = true
                        }
                    }
                    if (anyChanged) {
                        hasCreatorsFlag.set(true)
                        invalidateAuthorCaches()
                    }
                    response.header("Last-Modified")?.let { dao.metadata(Metadata("index.modified", it)) }
                }
            }
            dao.metadata(Metadata("index.checked", System.currentTimeMillis().toString()))
        } finally { indexLoading.value = false }
    } }
    private fun Creator.creatorRow() = CreatorRow(key, name, service, timestamp, wireJson.encodeToString(this), timeValue(indexed), timeValue(favorited) / 1000)

    /** Backfill only new sort columns after the non-destructive v1 -> v2 migration. */
    suspend fun prepareAuthorFilters(filters: SearchFilters) = withContext(Dispatchers.IO) {
        val needsSort = filters.sort in setOf("indexed", "hot") && dao.metadata("index.sort-fields") != "2"
        val needsAi = filters.ai != "all" && System.currentTimeMillis() - (dao.metadata("creator.ai.checked")?.toLongOrNull() ?: 0) > 86_400_000
        if (!needsSort && !needsAi) return@withContext
        indexMutex.withLock {
        if (filters.sort in setOf("indexed", "hot") && dao.metadata("index.sort-fields") != "2") {
            // Update the numeric columns in one transaction. Re-encoding/upserting 100k
            // unchanged creator payloads for a sort selection was needless disk work.
            db.withTransaction {
                db.openHelper.writableDatabase.compileStatement("UPDATE creators SET indexed = ?, favorited = ? WHERE `key` = ?").use { statement ->
                    var offset = 0
                    do {
                        val rows = dao.creatorPage(offset)
                        rows.forEach { row ->
                            val creator = wireJson.decodeFromString<Creator>(row.payload)
                            statement.clearBindings(); statement.bindLong(1, timeValue(creator.indexed)); statement.bindLong(2, timeValue(creator.favorited) / 1000); statement.bindString(3, row.key)
                            statement.executeUpdateDelete()
                        }
                        offset += rows.size
                    } while (rows.size == 500)
                }
                dao.metadata(Metadata("index.sort-fields", "2"))
            }
            invalidateAuthorCaches()
        }
        if (filters.ai != "all" && System.currentTimeMillis() - (dao.metadata("creator.ai.checked")?.toLongOrNull() ?: 0) > 86_400_000) {
            val tagged = publicClient.newCall(Request.Builder().url("$SITE/api/v1/creators?only=ai").build()).await().requireSuccess().use {
                wireJson.decodeFromString<List<Creator>>(it.body!!.string())
            }
            db.withTransaction {
                dao.clearAiCreators()
                dao.metadata(tagged.map { Metadata("creator.ai:${it.key}", "1") })
                dao.metadata(Metadata("creator.ai.checked", System.currentTimeMillis().toString()))
            }
            invalidateAuthorCaches()
        }
    } }
    suspend fun searchAuthors(query: String, offset: Int = 0, filters: SearchFilters = SearchFilters()): List<Creator> = withContext(Dispatchers.IO) {
        val cacheKey = filters.takeIf { query.isEmpty() && offset == 0 }
        val version = creatorIndexVersion.get()
        if (cacheKey != null) {
            defaultAuthorPages.get(cacheKey)?.takeIf { it.first == version }?.second?.let { return@withContext it }
        }
        val args = mutableListOf<Any>()
        val conditions = mutableListOf<String>()
        if (query.isNotEmpty()) {
            val escaped = query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
            conditions += "name LIKE ? ESCAPE '\\'"
            args += "%$escaped%"
        }
        if (filters.service != "all") {
            conditions += "service = ?"
            args += filters.service
        }
        if (filters.ai != "all") {
            conditions += "${if (filters.ai == "hide") "NOT " else ""}EXISTS (SELECT 1 FROM metadata m WHERE m.`key` = 'creator.ai:' || creators.`key`)"
        }
        val whereClause = if (conditions.isEmpty()) "" else "WHERE ${conditions.joinToString(" AND ")} "
        val column = when (filters.sort) { "updated" -> "updated"; "indexed" -> "indexed"; "hot" -> "favorited"; else -> "name COLLATE NOCASE" }
        val direction = if (filters.order == "desc") "DESC" else "ASC"
        args += offset
        val result = dao.filterCreators(SimpleSQLiteQuery("SELECT * FROM creators WHERE `key` IN (SELECT `key` FROM creators ${whereClause}ORDER BY $column $direction, name COLLATE NOCASE ASC, `key` ASC LIMIT 50 OFFSET ?) ORDER BY $column $direction, name COLLATE NOCASE ASC, `key` ASC", args.toTypedArray())).map { row ->
            wireJson.decodeFromString<Creator>(row.payload).also { creatorCache.put(row.key, it) }
        }
        if (cacheKey != null && version == creatorIndexVersion.get()) {
            defaultAuthorPages.put(cacheKey, version to result)
        }
        result
    }
    suspend fun cachedWorkPage(cache: String): CachedWorkPage? = withContext(Dispatchers.IO) {
        val cursor = dao.metadata("search.page:$cache")?.let { runCatching { wireJson.decodeFromString<SearchPageCursor>(it) }.getOrNull() } ?: return@withContext null
        val rows = cachedPosts(cache)
        if (rows.size != cursor.rawCount) return@withContext null
        CachedWorkPage(WorkSearchPage(rows, cursor.nextOffset, cursor.more, cursor.ascending), cursor.checkedAt)
    }
    suspend fun storeWorkPage(cache: String, page: WorkSearchPage) = withContext(Dispatchers.IO) { db.withTransaction {
        val unique = page.rawPosts.distinctBy { it.key }.map { it.compact() }
        // Search relevance/order belongs to the server, not publication timestamps. Write once.
        storePosts(cache, unique) { index, _ -> -index.toLong() }
        dao.metadata(Metadata("search.page:$cache", wireJson.encodeToString(
            SearchPageCursor(page.nextOffset, page.more, System.currentTimeMillis(), unique.size, page.ascending)
        )))
        dao.searchPageMetadata().sortedByDescending { row -> runCatching { wireJson.decodeFromString<SearchPageCursor>(row.value).checkedAt }.getOrDefault(0) }.drop(10).forEach { dao.removeMetadata(it.key) }
    } }

    suspend fun searchWorkPage(
        query: String, offset: Int, mediaOnly: Boolean, filters: SearchFilters, firstPage: Boolean,
        ascending: AscendingWorkCursor? = null,
    ): WorkSearchPage = withContext(Dispatchers.IO) {
        if (filters.workOrder != "asc") return@withContext loadWorkSearchPage(api, query, offset, mediaOnly, filters)
        loadGlobalAscendingWorks(ascendingSearchApi, query, filters, offset, firstPage, mediaOnly, ascending) { terms ->
            val url = SITE.toHttpUrl().newBuilder().addPathSegment("posts").addQueryParameter("q", terms)
            if (filters.ai == "hide") url.addQueryParameter("hide", "ai")
            if (filters.ai == "only") url.addQueryParameter("only", "ai")
            val html = ascendingSearchRequests.run {
                publicClient.newCall(Request.Builder().url(url.build()).build()).await().use { response ->
                    if (response.code == 429) throw WorkSearchRateLimited(response.header("Retry-After"))
                    response.requireSuccess().body!!.string()
                }
            }
            parseResultTotal(html)?.takeIf { it <= Int.MAX_VALUE }?.toInt()
                ?: throw IOException("网站暂未提供结果总数，无法全局升序，请重试")
        }
    }

    suspend fun cachedPopularPage(offset: Int): CachedWorkPage = db.withTransaction {
        val checked = dao.metadata("popular.checked")?.toLongOrNull() ?: 0L
        val rows = if (offset == 0 && System.currentTimeMillis() - checked !in 0L until POPULAR_CACHE_MS)
            dao.posts("public:home:popular") // Keep the full offline fallback while revalidating.
        else dao.postPage("public:home:popular", offset)
        val posts = rows.map { wireJson.decodeFromString<Post>(it.payload) }
        CachedWorkPage(WorkSearchPage(posts, offset + posts.size, posts.size == 50), checked)
    }

    suspend fun fetchPopularPosts(offset: Int): List<Post> = withContext(Dispatchers.IO) {
        val cache = "public:home:popular"
        val html = publicClient.newCall(Request.Builder().url("$SITE/posts/popular?o=$offset").build()).await().requireSuccess().use { it.body!!.string() }
        val posts = Jsoup.parse(html).select("article.post-card[data-id]").map { card ->
            val thumbnail = card.selectFirst("img.post-card__image")?.attr("src").orEmpty()
            val path = thumbnail.substringAfter("/thumbnail/data", "")
            Post(card.attr("data-id"), card.attr("data-user"), card.attr("data-service"), card.selectFirst(".post-card__header")?.text().orEmpty(),
                file = path.takeIf { it.startsWith('/') }?.let { RemoteFile(it.substringAfterLast('/'), it) })
        }
        require(posts.isNotEmpty() || offset > 0) { "热门列表暂不可用" }
        scope.launch(Dispatchers.IO) {
            db.withTransaction {
                if (offset == 0) {
                    dao.clearPosts(cache)
                    dao.posts(posts.mapIndexed { index, post -> PostRow(cache, post.key, -index.toLong(), wireJson.encodeToString(post)) })
                    dao.metadata(Metadata("popular.checked", System.currentTimeMillis().toString()))
                } else if (posts.isNotEmpty()) {
                    // Append only the new slice instead of reading/rewriting all prior pages.
                    dao.posts(posts.mapIndexed { index, post -> PostRow(cache, post.key, -(offset + index).toLong(), wireJson.encodeToString(post)) })
                }
            }
        }
        posts
    }
    suspend fun authorWorkPage(service: String, user: String, query: String, offset: Int, oldest: Boolean, firstPage: Boolean): WorkSearchPage = withContext(Dispatchers.IO) {
        val start = if (oldest && firstPage) {
            val key = "author.end:$service:$user:$query"
            val cached = dao.metadata(key)?.let { runCatching { wireJson.decodeFromString<AuthorPageEnd>(it) }.getOrNull() }
            if (cached != null && System.currentTimeMillis() - cached.checkedAt in 0 until 300_000L) cached.offset
            else {
                val url = SITE.toHttpUrl().newBuilder().addPathSegment(service).addPathSegment("user").addPathSegment(user)
                    .addQueryParameter("q", query).build()
                val html = publicClient.newCall(Request.Builder().url(url).build()).await().requireSuccess().use { it.body!!.string() }
                authorLastPage(html).also { dao.metadata(Metadata(key, wireJson.encodeToString(AuthorPageEnd(System.currentTimeMillis(), it)))) }
            }
        } else offset
        loadAuthorWorkPage(api, service, user, query, start, oldest)
    }

    suspend fun similarCreators(service: String, user: String): List<Creator> = withContext(Dispatchers.IO) {
        val url = "$SITE/${segment(service)}/user/${segment(user)}/recommended"
        val html = publicClient.newCall(Request.Builder().url(url).build()).await().requireSuccess().use { it.body!!.string() }
        val origin = SITE.toHttpUrl()
        Jsoup.parse(html, url).select(".card-list__items a.user-card[href]").mapNotNull { card ->
            val link = origin.resolve(card.attr("href")) ?: return@mapNotNull null
            val path = link.pathSegments
            if (link.scheme != origin.scheme || link.host != origin.host || link.port != origin.port ||
                path.size != 3 || path[1] != "user" || path[0].isBlank() || path[2].isBlank() ||
                (path[0] == service && path[2] == user)) return@mapNotNull null
            val name = card.selectFirst(".user-card__name")?.text().orEmpty()
            Creator(id = path[2], service = path[0], name = name.ifBlank { path[2] })
        }.distinctBy { it.key }
    }

    suspend fun author(service: String, user: String): Creator = withContext(Dispatchers.IO) {
        val key = "$service:$user"
        creatorCache.get(key)?.let { return@withContext it }
        missingAuthorCache.get(key)?.let { failedAt ->
            if (System.currentTimeMillis() - failedAt in 0L until 300_000L) {
                throw IOException("作者信息暂不可用")
            }
        }
        profileLocks[(key.hashCode() and Int.MAX_VALUE) % profileLocks.size].withLock {
            creatorCache.get(key)?.let { return@withLock it }
            val loaded = dao.creator(key)?.let { wireJson.decodeFromString<Creator>(it.payload) }
                ?: try {
                    profileGate.withPermit { api.author(service, user) }.also { dao.creators(listOf(it.creatorRow())) }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    // Negative-cache failures briefly so fast scrolling never re-hammers missing creators.
                    missingAuthorCache.put(key, System.currentTimeMillis())
                    throw e
                }
            creatorCache.put(key, loaded)
            loaded
        }
    }
    private val postFetchTime = BoundedCache<String, Long>(64)
    fun memoryCachedPost(service: String, user: String, id: String): Post? = postCache.get("$service:$user:$id")
    fun isPostFresh(service: String, user: String, id: String, maxAgeMs: Long = 60_000L): Boolean {
        val checked = postFetchTime.get("$service:$user:$id") ?: return false
        return System.currentTimeMillis() - checked in 0L until maxAgeMs
    }
    suspend fun cachedPost(service: String, user: String, id: String): Post? = withContext(Dispatchers.IO) {
        val postKey = "$service:$user:$id"
        postCache.get(postKey)?.let { return@withContext it }
        dao.posts("post:$postKey").firstOrNull()?.let { row ->
            wireJson.decodeFromString<Post>(row.payload).also { postCache.put(postKey, it) }
        }
    }
    suspend fun post(service: String, user: String, id: String): Post = withContext(Dispatchers.IO) {
        val postKey = "$service:$user:$id"
        val cacheScope = "post:$postKey"
        try {
            api.post(service, user, id).also {
                postCache.put(postKey, it)
                postFetchTime.put(postKey, System.currentTimeMillis())
                // Persist asynchronously so detail content renders without waiting on Room trims.
                scope.launch(Dispatchers.IO) {
                    runCatching { storePosts(cacheScope, listOf(it)) }
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            cachedPost(service, user, id) ?: throw e
        }
    }
    suspend fun storePosts(
        scope: String,
        posts: List<Post>,
        timeOf: (Int, Post) -> Long = { _, post -> if (scope.endsWith(":feed")) post.feedTimestamp else post.timestamp },
    ) = db.withTransaction {
        dao.clearPosts(scope)
        if (posts.isNotEmpty()) {
            dao.posts(posts.mapIndexed { index, post -> PostRow(scope, post.key, timeOf(index, post), wireJson.encodeToString(post)) })
        }
        dao.metadata(Metadata("cache.access:$scope", System.currentTimeMillis().toString()))
        trimCachesFor(scope)
    }
    private suspend fun trimCachesFor(scope: String) {
        when {
            scope.startsWith("post:") -> dao.trimCaches("post:%", "cache.access:post:%", 200)
            scope.startsWith("public:home:") -> dao.trimCaches("public:home:%", "cache.access:public:home:%", 10)
            scope.startsWith("public:author:") -> dao.trimCaches("public:author:%", "cache.access:public:author:%", 30)
            scope.endsWith(":feed") -> dao.trimCaches("%:feed", "cache.access:%:feed", 3)
        }
        dao.trimCacheMetadata()
    }

    data class FeedMetrics(val elapsedMs: Long = 0, val authorListRequests: Int = 0, val postRequests: Int = 0,
        val targets: Int = 0, val received: Int = 0, val pendingBackfills: Int = 0)
    val feedMetrics = MutableStateFlow(FeedMetrics())

    suspend fun refreshFeed(manual: Boolean = true) = withContext(Dispatchers.IO) {
        if (!feedMutex.tryLock()) return@withContext
        val started = android.os.SystemClock.elapsedRealtime()
        val token = generation.get(); val state = account.value; val cacheScope = "${state.owner}:feed"
        var listRequests = 0; var postRequests = 0; var received = 0; var pending = 0; var targetCount = 0
        feedStatus.value = FeedStatus(running = true)
        try {
            // Logged-in API returns timestamps for only followed creators in one request.
            // No favorite-post sync, global index refresh or eight-author audit in this path.
            val follows = if (state.username != null) { listRequests++; withTimeoutOrNull(12_000) { syncFollowedAuthors() } ?: throw IOException("网站响应超时，已保留旧动态") }
                else dao.collection(state.owner, "author").map { wireJson.decodeFromString<Creator>(it.payload) }
            if (follows.isEmpty()) { if (generation.get() == token) dao.clearPosts(cacheScope); return@withContext }
            val creators = if (state.username != null && follows.all { it.timestamp > 0 }) follows else {
                // Guest/missing server timestamps: retain a complete, conditionally fetched discovery fallback.
                listRequests++; refreshCreatorIndex()
                follows.map { a -> dao.creator(a.key)?.let { wireJson.decodeFromString<Creator>(it.payload) } ?: a }
            }
            val marks = dao.marks(cacheScope).associateBy { it.key }
            val now = System.currentTimeMillis()
            val cursors = creators.associate { a -> a.key to (dao.metadata("feed.backfill:$cacheScope:${a.key}")?.split(',') ?: emptyList()) }
            // Site timestamps can be rounded to an hour; overlap only two recently updated creators.
            val overlap = if (manual) creators.filter { a -> a.timestamp > now - 3_600_000 && now - (marks[a.key]?.checked ?: 0) > 300_000 }
                .sortedByDescending { it.timestamp }.take(2).map { it.key }.toSet() else emptySet()
            val targets = creators.filter { a -> marks[a.key] == null || a.timestamp != marks[a.key]!!.updated || cursors[a.key]!!.isNotEmpty() || a.key in overlap }
                .sortedByDescending { it.timestamp }
            targetCount = targets.size
            feedStatus.value = FeedStatus(true, total = targets.size)
            val followedKeys = follows.map { it.key }.toSet()
            val storedRows = dao.posts(cacheScope)
            val persisted = storedRows.associateBy { it.key }.toMutableMap()
            var current = storedRows.map { wireJson.decodeFromString<Post>(it.payload) }.filter { it.authorKey in followedKeys }
            // Re-index legacy cached rows by added time, without clearing visible content.
            if (generation.get() == token && (dao.metadata("feed.sort:$cacheScope") != "added" || current.size != storedRows.size)) {
                current = mergeFeed(current, emptyList())
                writeFeedChanges(cacheScope, persisted, current) {
                    dao.metadata(Metadata("feed.sort:$cacheScope", "added"))
                }
            }
            val previousByAuthor = current.groupBy { it.authorKey }.mapValues { (_, posts) -> posts.map { it.key }.toSet() }
            val mutex = Mutex(); val gate = Semaphore(3); val errors = mutableListOf<String>()
            coroutineScope { targets.map { author -> async { gate.withPermit {
                try {
                    val mark = marks[author.key]
                    val cursor = cursors[author.key].orEmpty()
                    val pendingOffset = cursor.takeIf { it.size == 2 && it[0].toLongOrNull() != null }?.get(1)?.toIntOrNull()?.takeIf { it > 0 && it % 50 == 0 }
                    val needsHead = mark == null || mark.updated != author.timestamp || author.key in overlap
                    var resumeAfterHead = pendingOffset.takeIf { needsHead }
                    val previousIds = previousByAuthor[author.key].orEmpty()
                    val batch = mutableListOf<Post>()
                    var offset = if (needsHead) 0 else pendingOffset ?: 0
                    var continuing = offset > 0
                    var backfill = false
                    // Most updates need just the first page. A changed creator with no fresh imports
                    // there is a historical-import candidate; continue up to three pages, saving a cursor.
                    for (page in 0..2) {
                        mutex.withLock { postRequests++ }
                        val posts = withTimeoutOrNull(20_000) { api.authorPosts(author.service, author.id, offset) } ?: throw IOException("作者更新超时")
                        batch += posts
                        // A new import must not reset an unfinished historical scan to page one.
                        // Read the fresh head, then resume the saved historical page.
                        if (resumeAfterHead != null && posts.size >= 50) {
                            offset = resumeAfterHead; resumeAfterHead = null; continuing = true; backfill = true
                            continue
                        }
                        resumeAfterHead = null
                        offset += posts.size
                        backfill = posts.size >= 50 && (continuing || (mark != null && author.timestamp != mark.updated &&
                            (posts.none { timeValue(it.added) >= author.timestamp } || (previousIds.isNotEmpty() && posts.none { it.key in previousIds }))))
                        if (posts.size < 50 || !backfill) break
                        if (page < 2) yield()
                    }
                    mutex.withLock {
                        if (generation.get() != token) throw CancellationException("Account changed")
                        val merged = mergeFeed(current, batch.map { it.compact() })
                        writeFeedChanges(cacheScope, persisted, merged, current) {
                            dao.mark(SyncMark(cacheScope, author.key, author.timestamp, now))
                            val key = "feed.backfill:$cacheScope:${author.key}"
                            if (backfill) dao.metadata(Metadata(key, "${author.timestamp},$offset")) else dao.removeMetadata(key)
                        }
                        if (backfill) pending++
                        current = merged
                        received += batch.size
                        feedStatus.value = feedStatus.value.copy(checked = feedStatus.value.checked + 1)
                    }
                } catch (e: Exception) { if (e is CancellationException) throw e; mutex.withLock { errors.add(author.key) } }
            } } }.awaitAll() }
            if (generation.get() == token) {
                if (targetCount > 0) db.withTransaction {
                    dao.trimCaches("%:feed", "cache.access:%:feed", 3)
                    dao.trimCacheMetadata()
                }
                feedStatus.value = FeedStatus(error = if (errors.isEmpty()) null else "${errors.size} 位作者更新失败，已保留旧动态")
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (generation.get() == token) feedStatus.value = FeedStatus(error = e.message ?: "刷新失败，已保留旧动态")
        } finally {
            feedMetrics.value = FeedMetrics(android.os.SystemClock.elapsedRealtime() - started, listRequests, postRequests, targetCount, received, pending)
            android.util.Log.d("PawFeed", "refresh=${feedMetrics.value}")
            if (generation.get() == token) feedStatus.value = feedStatus.value.copy(running = false)
            feedMutex.unlock()
        }
    }

    /** Write changed rows and sync marks together before updating the in-memory index. */
    private suspend fun writeFeedChanges(
        scope: String,
        persisted: MutableMap<String, PostRow>,
        posts: List<Post>,
        previous: List<Post> = emptyList(),
        writeMarks: suspend () -> Unit,
    ) {
        val keys = posts.mapTo(HashSet(posts.size)) { it.key }
        val deleted = persisted.keys.filterNot(keys::contains)
        val previousByKey = previous.associateBy { it.key }
        val changed = posts.asSequence().filter {
            previousByKey[it.key] != it || persisted[it.key]?.time != it.feedTimestamp
        }.map { PostRow(scope, it.key, it.feedTimestamp, wireJson.encodeToString(it)) }
            .filter { persisted[it.key] != it }
            .toList()
        db.withTransaction {
            deleted.chunked(500).forEach { dao.removePosts(scope, it) }
            if (changed.isNotEmpty()) dao.posts(changed)
            if (changed.isNotEmpty() || deleted.isNotEmpty()) {
                dao.metadata(Metadata("cache.access:$scope", System.currentTimeMillis().toString()))
            }
            writeMarks()
        }
        deleted.forEach { persisted.remove(it) }
        changed.forEach { persisted[it.key] = it }
    }
}

/** Thread-safe pure-Kotlin LRU cache so core repositories stay JVM-testable. */
internal class BoundedCache<K, V>(private val maxEntries: Int) {
    private val map = object : LinkedHashMap<K, V>(minOf(maxEntries, 32), 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > maxEntries
    }
    @Synchronized fun get(key: K): V? = map[key]
    @Synchronized fun put(key: K, value: V) { map[key] = value }
    @Synchronized fun clear() { map.clear() }
}
