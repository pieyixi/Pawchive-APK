package pw.pawchive.app

import androidx.lifecycle.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import pw.pawchive.data.*

class AppViewModel(val repo: PawRepository) : ViewModel() {
    val account = repo.account
    val later = repo.collected("later").stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val blocked = repo.blockedAuthors().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    fun later(post: Post) = action("later:${post.key}") {
        val selected = later.value.none { it.key == post.key }
        repo.localCollection("later", post, selected)
        messages.emit(if (selected) "已加入稍后再看" else "已移出稍后再看")
    }
    fun block(post: Post) = action("block:${post.authorKey}") {
        val selected = blocked.value.none { it.key == post.authorKey }
        repo.localCollection("blocked", post, selected)
        messages.emit(if (selected) "已屏蔽作者，可在我的页面管理" else "已取消屏蔽")
    }
    val follows = repo.followed().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    fun unblock(author: Creator) = action("block:${author.key}") { repo.blockAuthor(author, false); messages.emit("已取消屏蔽") }
    val favoriteLibrary = repo.favoriteLibrary().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), FavoriteLibrary())
    val favorites = favoriteLibrary.map { it.entries.map(FavoriteEntry::post) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val history = repo.collected("history").stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val localAuthorNames = combine(history, later, follows) { history, later, follows ->
        val cached = repo.favoriteAuthorNames((history + later).map(Post::authorKey))
        cached + follows.associate { it.key to it.name }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())
    val feed = repo.feed().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val transfers = repo.dao.downloads().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val downloadWorks = repo.dao.downloadWorks().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val downloadWorkOrder = repo.downloadWorkOrder.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    internal val downloadLibrary = combine(repo.dao.downloads(), repo.dao.downloadWorks(), downloadWorkOrder, ::buildDownloadLibrary)
        .flowOn(Dispatchers.Default).distinctUntilChanged().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DownloadLibrary())
    fun reorderDownloadWorks(keys: List<String>) = action { repo.setDownloadWorkOrder(keys) }
    val deleteArchiveAfterExtract = repo.deleteArchiveAfterExtract.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val hideMediaLessWorks = repo.hideMediaLessWorks.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val hideSuspectedNovels = repo.hideSuspectedNovels.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    private val requestedWorkLayout = MutableStateFlow<HomeWorkLayout?>(null)
    private val workLayoutWrites = Channel<HomeWorkLayout>(Channel.CONFLATED)
    val homeWorkLayout = combine(repo.homeWorkLayout, requestedWorkLayout) { saved, requested -> requested ?: saved }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val compactFeed = repo.compactFeed.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val authorSideCover = repo.authorSideCover.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    fun setAuthorSideCover(value: Boolean) = action { repo.setAuthorSideCover(value) }
    val feedPulse = MutableStateFlow(0)
    val scrollToTop = MutableSharedFlow<Int>(extraBufferCapacity = 1)
    private var feedJob: Job? = null
    private val pendingActions = mutableSetOf<String>()
    init {
        viewModelScope.launch {
            for (layout in workLayoutWrites) {
                try {
                    repo.setHomeWorkLayout(layout)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    requestedWorkLayout.compareAndSet(layout, null)
                    messages.emit(e.message ?: "无法保存作品布局")
                }
            }
        }
        viewModelScope.launch { repo.account.filter { !it.restoring }.map { it.owner }.distinctUntilChanged().collect {
            feedJob?.cancelAndJoin()
            repo.feedStatus.value = FeedStatus()
        } }
    }
    fun setWorkLayout(layout: HomeWorkLayout) {
        requestedWorkLayout.value = layout
        workLayoutWrites.trySend(layout)
    }
    fun refreshFeed(manual: Boolean = true) {
        if (feedJob?.isActive == true) return
        feedJob = viewModelScope.launch { repo.refreshFeed(manual) }
    }
    fun action(key: String = "", block: suspend () -> Unit) {
        if (key.isNotEmpty() && !pendingActions.add(key)) return
        viewModelScope.launch {
            try { block() } catch (e: Exception) { if (e is CancellationException) throw e; messages.emit(e.message ?: "操作未成功，请重试") }
            finally { pendingActions.remove(key) }
        }
    }
    fun follow(author: Creator) = action("follow:${author.key}") { repo.follow(author, follows.value.none { it.key == author.key }) }
    fun saveFavorite(owner: String, post: Post, folder: String?) = action("favorite:${post.key}") {
        repo.favorite(post, folder != null, folder, owner)
    }
    fun moveFavorites(owner: String, from: String, to: String, posts: Set<String>) = action("move-favorites") {
        repo.moveFavorites(owner, from, to, posts)
        messages.emit("已移动收藏")
    }
    suspend fun removeFavorites(owner: String, posts: List<Post>) {
        posts.forEach { repo.favorite(it, false, owner = owner) }
        messages.tryEmit("已取消收藏")
    }
    fun reorderFavorites(owner: String, folder: String, keys: List<String>) = action {
        repo.reorderFavorites(owner, folder, keys)
    }
}

data class HomeState(val creators: List<Creator> = emptyList(), val posts: List<Post> = emptyList(), val authorNames: Map<String, String> = emptyMap(), val loading: Boolean = false, val more: Boolean = true, val error: String? = null)
@OptIn(FlowPreview::class)
class HomeViewModel(
    private val repo: PawRepository,
    private val saved: SavedStateHandle,
    initialCategory: Int = 1,
    private val workSearchOnly: Boolean = false,
    initialFilters: SearchFilters = SearchFilters(),
) : ViewModel() {
    val query = saved.getStateFlow("query", "")
    val category = saved.getStateFlow("category", initialCategory)
    val filters = saved.getStateFlow("filters", wireJson.encodeToString(initialFilters)).map { wireJson.decodeFromString<SearchFilters>(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, saved.get<String>("filters")?.let { wireJson.decodeFromString<SearchFilters>(it) } ?: initialFilters)
    fun filters(value: SearchFilters) { saved["filters"] = wireJson.encodeToString(value) }
    val state = MutableStateFlow(HomeState(loading = true))
    private var request: Job? = null
    private var debounceJob: Job? = null
    private var offset = 0
    private var ascendingCursor: AscendingWorkCursor? = null
    private var requestId = 0L
    private val inMemoryPages = object : LinkedHashMap<String, CachedWorkPage>(10, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedWorkPage>?): Boolean = size > 10
    }
    init {
        if (initialCategory == 1) viewModelScope.launch {
            combine(repo.hideMediaLessWorks, repo.hideSuspectedNovels, ::Pair).distinctUntilChanged().drop(1).collect {
                if (query.value.isNotBlank() || !filters.value.isDefault) {
                    debounceJob?.cancel()
                    load(false)
                }
            }
        }
        viewModelScope.launch {
            var previous: Triple<String, Int, SearchFilters>? = null
            combine(query, category, filters) { q, c, f -> Triple(q, c, f) }.distinctUntilChanged().collect { value ->
                val debounce = value.second == 0 && previous != null && previous!!.second == value.second && previous!!.third == value.third
                previous = value
                debounceJob?.cancel()
                if (debounce) {
                    // The old request loses ownership as soon as the query changes.
                    requestId++
                    request?.cancel()
                    state.value = state.value.copy(loading = true, error = null)
                    debounceJob = viewModelScope.launch { delay(100); load(false) }
                }
                else load(false)
            }
        }
    }
    fun query(value: String) {
        if (workSearchOnly && value != query.value) {
            requestId++
            request?.cancel()
            state.value = HomeState(loading = value.isNotBlank())
        }
        saved["query"] = value
    }
    fun category(value: Int) { if (value != category.value) saved["category"] = value }
    private var authorMaintenanceStarted = false
    fun load(append: Boolean, force: Boolean = false) {
        if (force && !append) debounceJob?.cancel()
        if (append && (state.value.loading || !state.value.more)) return
        request?.cancel(); val token = ++requestId; val q = query.value; val type = category.value; val options = filters.value
        if (workSearchOnly && q.isBlank()) {
            state.value = HomeState()
            return
        }
        val started = android.os.SystemClock.elapsedRealtime()
        if (!append) {
            offset = 0
            ascendingCursor = null
        }
        state.value = state.value.copy(loading = true, error = null)
        request = viewModelScope.launch {
            var cacheHit = false
            try {
                if (type == 0) {
                    // Local sorts never wait on a full-site index download.
                    if (!repo.hasCreatorIndex()) repo.refreshCreatorIndex()
                    repo.prepareAuthorFilters(options)
                    val batch = repo.searchAuthors(q, offset, options)
                    if (token == requestId) { state.value = HomeState(creators = if (append) (state.value.creators + batch).distinctBy { it.key } else batch, more = batch.size == 50); offset += batch.size }
                    if (!authorMaintenanceStarted) {
                        authorMaintenanceStarted = true
                        viewModelScope.launch {
                            runCatching {
                                repo.prepareAuthorFilters(SearchFilters(sort = "hot"))
                                val checked = repo.dao.metadata("index.checked")?.toLongOrNull() ?: 0
                                if (System.currentTimeMillis() - checked > 86_400_000) repo.refreshCreatorIndex()
                            }.onFailure { if (it is CancellationException) throw it }
                        }
                    }
                } else {
                    val popular = q.isBlank() && options.isDefault
                    val mediaOnly = !popular && repo.hideMediaLessWorks.first()
                    val hideNovels = !popular && repo.hideSuspectedNovels.first()
                    val cache = if (popular) "public:home:popular" else "public:home:$q:${wireJson.encodeToString(options)}"
                    if (!append) state.value = HomeState(loading = true)
                    val emittedKeys = if (append) state.value.posts.mapTo(HashSet(state.value.posts.size + 50), Post::key) else HashSet()
                    suspend fun accept(posts: List<Post>): Int {
                        val candidates = posts.visibleWorks(mediaOnly)
                        suspend fun publish(chunk: List<Post>) {
                            if (token != requestId) return
                            val fresh = chunk.filter { emittedKeys.add(it.key) }
                            if (fresh.isEmpty()) return
                            val resolved = repo.cachedAuthors(fresh.map(Post::authorKey))
                                .mapValues { (_, creator) -> creator.name.ifBlank { creator.id } }
                            if (token != requestId) return
                            state.update {
                                it.copy(
                                    posts = it.posts + fresh,
                                    authorNames = if (resolved.isEmpty()) it.authorNames else it.authorNames + resolved,
                                )
                            }
                        }
                        return if (hideNovels) {
                            val prefetched = repo.cachedAuthors(candidates.map(Post::authorKey))
                                .mapValues { (_, creator) -> creator.name.ifBlank { creator.id } }
                            if (prefetched.isNotEmpty() && token == requestId) {
                                state.update { it.copy(authorNames = it.authorNames + prefetched) }
                            }
                            repo.filterSearchNovels(candidates) { chunk ->
                                if (token != requestId) return@filterSearchNovels
                                val fresh = chunk.filter { emittedKeys.add(it.key) }
                                if (fresh.isNotEmpty()) state.update { it.copy(posts = it.posts + fresh) }
                            }
                        } else {
                            publish(candidates.map(Post::compact))
                            candidates.size
                        }
                    }
                    var cachedFallback = emptyList<Post>()
                    var firstNetworkPage = !append
                    if (!append || popular) {
                        val memHit = if (!append && !popular && !force) inMemoryPages[cache] else null
                        val cachedPage = memHit ?: if (popular) repo.cachedPopularPage(offset) else repo.cachedWorkPage(cache)
                        val cached = cachedPage?.page?.rawPosts ?: repo.cachedPosts(cache)
                        if (token != requestId) return@launch
                        if ((cachedPage != null && !popular) || cached.isNotEmpty()) {
                            val maxAge = if (popular) POPULAR_CACHE_MS else 300_000L
                            val fresh = cachedPage != null && System.currentTimeMillis() - cachedPage.checkedAt in 0L until maxAge && (popular || !force)
                            if (fresh) {
                                val page = cachedPage!!.page
                                val accepted = accept(cached)
                                if (token != requestId) return@launch
                                offset = page.nextOffset
                                ascendingCursor = page.ascending
                                cacheHit = true
                                if (accepted > 0 || !hideNovels || !page.more) {
                                    state.update { it.copy(loading = false, more = page.more) }
                                    return@launch
                                }
                                firstNetworkPage = false
                            } else if (!append) {
                                if (!hideNovels) accept(cached) else cachedFallback = cached
                            }
                        }
                    }
                    var cursor = offset
                    var ascending = ascendingCursor
                    var more = true
                    val fetched = mutableListOf<Post>()
                    val pageLimit = if (hideNovels) 3 else 1
                    for (pageIndex in 0 until pageLimit) {
                        val batch = try {
                            if (popular) repo.fetchPopularPosts(cursor).let { WorkSearchPage(it, cursor + it.size, it.size == 50) }
                            else withTimeoutOrNull(if (options.workOrder == "asc") 35_000 else 20_000) {
                                repo.searchWorkPage(q, cursor, mediaOnly && !hideNovels, options, firstNetworkPage, ascending)
                            }
                                ?: throw java.io.IOException("网站响应较慢，请重试")
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            if (token == requestId && state.value.posts.isEmpty() && cachedFallback.isNotEmpty()) accept(cachedFallback)
                            throw e
                        }
                        if (token != requestId) return@launch
                        if (firstNetworkPage && !hideNovels) {
                            emittedKeys.clear()
                            state.update { it.copy(posts = emptyList(), authorNames = emptyMap()) }
                        }
                        val accepted = accept(batch.rawPosts)
                        if (token != requestId) return@launch
                        fetched += batch.rawPosts
                        more = batch.more
                        cursor = batch.nextOffset
                        ascending = batch.ascending
                        firstNetworkPage = false
                        if (!more || accepted > 0) break
                    }
                    if (!append && !popular && !cacheHit) {
                        val stored = WorkSearchPage(fetched, cursor, more, ascending)
                        inMemoryPages[cache] = CachedWorkPage(stored, System.currentTimeMillis())
                        viewModelScope.launch(Dispatchers.IO) {
                            runCatching { repo.storeWorkPage(cache, stored) }
                        }
                    }
                    if (token != requestId) return@launch
                    offset = cursor
                    ascendingCursor = ascending
                    state.update { it.copy(loading = false, more = more) }
                }
            } catch (e: Exception) { if (e is CancellationException) throw e; if (token == requestId) state.value = state.value.copy(loading = false, error = e.message ?: "加载失败") }
            finally { android.util.Log.d("PawSearch", "page type=$type sort=${options.sort} media=${options.media} cached=$cacheHit elapsedMs=${android.os.SystemClock.elapsedRealtime() - started}") }
        }
    }
}

data class AuthorState(val creator: Creator? = null, val posts: List<Post> = emptyList(), val loading: Boolean = true,
    val more: Boolean = true, val error: String? = null, val query: String = "", val oldest: Boolean = false)
class AuthorViewModel(private val repo: PawRepository, val service: String, val user: String) : ViewModel() {
    val state = MutableStateFlow(AuthorState())
    private val _similarCreators = MutableStateFlow<List<Creator>>(emptyList())
    val similarCreators = _similarCreators.asStateFlow()
    private var offset = 0
    private var request: Job? = null
    private var generation = 0
    init {
        load(false)
        viewModelScope.launch {
            try { withTimeoutOrNull(8_000) { repo.author(service, user) }?.let { creator -> state.update { it.copy(creator = creator) } } }
            catch (e: Exception) { if (e is CancellationException) throw e }
        }
        viewModelScope.launch {
            try {
                withTimeoutOrNull(8_000) { repo.similarCreators(service, user) }?.let { _similarCreators.value = it }
            } catch (e: Exception) { if (e is CancellationException) throw e }
        }
    }
    fun search(query: String) {
        if (query == state.value.query) return
        restart(query, state.value.oldest, debounce = true)
    }
    fun order(oldest: Boolean) {
        if (oldest == state.value.oldest) return
        restart(state.value.query, oldest, debounce = false)
    }
    private fun restart(query: String, oldest: Boolean, debounce: Boolean) {
        request?.cancel()
        generation++
        state.update { it.copy(query = query, oldest = oldest, posts = emptyList(), loading = true, more = true, error = null) }
        offset = 0
        request = null
        load(false, debounce)
    }
    fun load(append: Boolean, debounce: Boolean = false) {
        if (request?.isActive == true || (append && !state.value.more)) return
        val token = generation
        val query = state.value.query.trim()
        val oldest = state.value.oldest
        val force = state.value.error != null
        state.update { it.copy(loading = true, error = null) }
        request = viewModelScope.launch {
            try {
                if (debounce) delay(280)
                val cache = "public:author:$service:$user:$oldest:$query"
                if (!append) {
                    val cached = repo.cachedWorkPage(cache)
                    if (cached != null) {
                        state.update { it.copy(posts = cached.page.rawPosts) }
                        if (!force && System.currentTimeMillis() - cached.checkedAt in 0 until 300_000L) {
                            offset = cached.page.nextOffset
                            state.update { it.copy(loading = false, more = cached.page.more) }
                            return@launch
                        }
                    }
                    offset = 0
                }
                val page = repo.authorWorkPage(service, user, query, offset, oldest, firstPage = !append)
                if (token != generation) return@launch
                state.update { it.copy(posts = if (append) (it.posts + page.rawPosts).distinctBy(Post::key) else page.rawPosts,
                    loading = false, more = page.more, error = null) }
                offset = page.nextOffset
                viewModelScope.launch {
                    try {
                        if (!append) repo.storeWorkPage(cache, page)
                        repo.backfillDownloadArtwork(page.rawPosts)
                    } catch (e: Exception) { if (e is CancellationException) throw e }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (token == generation) state.update { it.copy(loading = false, error = e.message ?: "加载失败") }
            }
        }
    }
}
data class DetailState(val post: Post? = null, val creator: Creator? = null, val error: String? = null, val refreshing: Boolean = false)
class DetailViewModel(private val repo: PawRepository, val service: String, val user: String, val id: String) : ViewModel() {
    private val seed = repo.peekPostPreview(service, user, id)
    private val fullMemory = repo.memoryCachedPost(service, user, id)
    val state = MutableStateFlow(
        DetailState(
            post = fullMemory ?: seed?.first,
            creator = seed?.second,
            refreshing = !repo.isPostFresh(service, user, id),
        )
    )
    private var request: Job? = null
    private var historyRecorded = false
    init { load() }
    private fun recordHistory(post: Post) {
        if (historyRecorded) return
        historyRecorded = true
        viewModelScope.launch {
            delay(300) // Avoid competing with first-frame DB/network work during detail slide-in.
            val owner = repo.account.first { !it.restoring }.owner
            try { repo.history(post, owner) }
            catch (e: Exception) {
                if (e is CancellationException) throw e
                historyRecorded = false
            }
        }
    }
    fun load(force: Boolean = false) {
        if (request?.isActive == true) return
        if (!force && fullMemory != null && repo.isPostFresh(service, user, id) && state.value.post != null && state.value.creator != null) {
            recordHistory(state.value.post!!)
            state.update { it.copy(refreshing = false, error = null) }
            return
        }
        request = viewModelScope.launch {
            state.update { it.copy(error = null, refreshing = true) }
            try {
                val memoryPost = repo.memoryCachedPost(service, user, id)
                if (memoryPost != null) {
                    state.update { it.copy(post = memoryPost) }
                    recordHistory(memoryPost)
                    if (!force && repo.isPostFresh(service, user, id)) {
                        if (state.value.creator == null) {
                            withTimeoutOrNull(8_000) {
                                try { repo.author(service, user) }
                                catch (e: Exception) { if (e is CancellationException) throw e; null }
                            }?.let { creator -> state.update { it.copy(creator = creator) } }
                        }
                        state.update { it.copy(refreshing = false) }
                        return@launch
                    }
                }
                coroutineScope {
                    var networkWon = false
                    // Start Room cache hydration and network fetch in parallel so slow disk never delays the request.
                    val cachedJob = if (memoryPost != null) null else launch {
                        val cached = repo.cachedPost(service, user, id) ?: return@launch
                        if (!networkWon) {
                            state.update { it.copy(post = cached) }
                            recordHistory(cached)
                        }
                    }
                    val creatorJob = if (state.value.creator != null) null else async {
                        withTimeoutOrNull(8_000) {
                            try { repo.author(service, user) }
                            catch (e: Exception) { if (e is CancellationException) throw e; null }
                        }?.let { creator -> state.update { it.copy(creator = creator) } }
                    }
                    val post = withTimeoutOrNull(20_000) { repo.post(service, user, id) }
                        ?: throw java.io.IOException("作品加载超时，请重试")
                    networkWon = true
                    cachedJob?.cancel()
                    state.update { it.copy(post = post, refreshing = false) }
                    recordHistory(post)
                    creatorJob?.await()
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                state.update { it.copy(error = e.message ?: "加载失败", refreshing = false) }
            }
        }
    }
}

inline fun <reified T : ViewModel> vmFactory(crossinline make: (SavedStateHandle) -> T) = object : ViewModelProvider.Factory {
    override fun <VM : ViewModel> create(modelClass: Class<VM>, extras: androidx.lifecycle.viewmodel.CreationExtras): VM {
        @Suppress("UNCHECKED_CAST") return make(extras.createSavedStateHandle()) as VM
    }
}
