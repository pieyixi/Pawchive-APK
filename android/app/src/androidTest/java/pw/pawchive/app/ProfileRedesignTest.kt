package pw.pawchive.app

import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextRange
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import pw.pawchive.data.*
import pw.pawchive.download.DownloadCoordinator
import java.io.File
import java.util.Collections

@RunWith(AndroidJUnit4::class)
class ProfileRedesignTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = ViewModelStore()
    private lateinit var repo: PawRepository
    private lateinit var db: PawDatabase
    private lateinit var vault: File
    private lateinit var app: AppViewModel
    private var previousAuthorSideCover: Boolean? = null
    private val ownerName = "profile-redesign-fixture"
    private val requests = Collections.synchronizedList(mutableListOf<HttpUrl>())
    @Before fun setup() = runBlocking {
        vault = File(compose.activity.cacheDir, "profile-redesign-private").apply { mkdirs() }
        val context = object : ContextWrapper(compose.activity) { override fun getNoBackupFilesDir() = vault }
        db = Room.inMemoryDatabaseBuilder(context, PawDatabase::class.java).build()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            requests.add(url)
            val body = when {
                url.encodedPath.endsWith("/profile") -> wireJson.encodeToString(Creator("fixture", "fanbox", "Fixture Artist"))
                url.encodedPath.endsWith("/fancards") -> "[]"
                url.encodedPath.endsWith("/recommended") -> "<html></html>"
                !url.encodedPath.startsWith("/api/") -> "<p>Showing 1 - 50 of 93</p>"
                else -> {
                    val query = url.queryParameter("q").orEmpty()
                    val offset = url.queryParameter("o")?.toInt() ?: 0
                    val rows = if (query.isNotBlank()) listOf(Post("search", "fixture", "fanbox", "$query 作品"))
                    else (offset until minOf(offset + 50, 93)).map { Post("$it", "fixture", "fanbox", "作品 $it") }
                    wireJson.encodeToString(rows)
                }
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        repo = PawRepository(context, scope, client, db, client)
        withTimeout(5000) { repo.account.first { !it.restoring } }
        repo.account.value = AccountState(ownerName, false)
        compose.runOnUiThread { app = AppViewModel(repo); store.put("app", app) }
    }
    @After fun cleanup(): Unit = runBlocking {
        compose.runOnUiThread { compose.activity.setContent {}; store.clear() }
        repo.localProfiles.clear("account:$ownerName")
        previousAuthorSideCover?.let { repo.setAuthorSideCover(it) }
        scope.cancel()
        db.close()
        vault.listFiles()?.forEach { it.delete() }
        vault.delete()
    }
    private fun capture(name: String) {
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(compose.activity.cacheDir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    @Test fun fileRenameRequiresOneSelectionAndDeletingExitsManagement() {
        val work = DownloadWork("fixture-download", "fixture-download", "文件测试", "QA", null)
        val first = File(vault, "one.bin").apply { writeText("first") }
        val second = File(vault, "two.txt").apply { writeText("second") }
        runBlocking {
            repo.dao.downloadWork(work)
            repo.dao.downloadFiles(listOf(first, second).map {
                DownloadRow(it.name, it.name, "", Uri.fromFile(it).toString(), "complete", postKey = work.key)
            })
        }
        compose.runOnUiThread {
            val coordinator = DownloadCoordinator(compose.activity, repo)
            compose.activity.setContent { PawTheme(false) { DownloadedWorkScreen(work.key, app, coordinator, {}, {}) } }
        }
        compose.waitUntil(5000) { compose.onAllNodesWithText(first.name).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("批量管理").performClick()
        val rename = compose.onNodeWithText("重命名")
        rename.assertIsNotEnabled()
        compose.onNodeWithText(first.name).performClick()
        rename.assertIsEnabled()
        compose.onNodeWithText(second.name).performClick()
        rename.assertIsNotEnabled()
        compose.onNodeWithText(second.name).performClick()
        rename.performClick()
        compose.onNodeWithTag("download_file_name").assertTextContains(first.name)
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("删除").performClick()
        compose.onNode(hasText("取消") and hasAnyAncestor(isDialog())).performClick()
        assertTrue(first.exists())
        rename.assertIsEnabled()
        compose.onNodeWithText("删除").performClick()
        compose.onNode(hasText("删除") and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(5000) {
            !first.exists() && compose.onAllNodesWithContentDescription("批量管理").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("批量管理").assertIsDisplayed()
        rename.assertDoesNotExist()
        compose.onNodeWithText(second.name).assertIsDisplayed()
        assertTrue(second.exists())
    }

    @Test fun avatarReversesAndPencilPersistsNickname() {
        runBlocking {
            val owner = "account:$ownerName"
            repo.dao.collectAll((0 until 59).map { i ->
                val creator = Creator("$i", "fixture", "Author $i")
                CollectionRow(owner, "author", creator.key, i.toLong(), wireJson.encodeToString(creator))
            } + (0 until 4).map { i ->
                val creator = Creator("blocked-$i", "fixture", "Blocked $i")
                CollectionRow(owner, "blocked", creator.key, i.toLong(), wireJson.encodeToString(creator))
            })
        }
        compose.waitUntil(5000) { app.follows.value.size == 59 && app.blocked.value.size == 4 }
        compose.runOnUiThread { compose.activity.setContent { PawTheme(false) { MineScreen(app, false, {}, {}) } } }
        compose.waitForIdle()
        capture("profile-mine-collapsed.png")
        val avatar = compose.onNodeWithTag("mine_avatar")
        val small = avatar.fetchSemanticsNode().boundsInRoot.width
        avatar.performClick()
        compose.waitForIdle()
        assertTrue(avatar.fetchSemanticsNode().boundsInRoot.width > small * 1.7f)
        val followCount = compose.onNodeWithTag("mine_follow_count", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val followLabel = compose.onNodeWithTag("mine_follow_label", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val blockedCount = compose.onNodeWithTag("mine_blocked_count", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("Expanded label and number must be side by side", followCount.left > followLabel.right)
        assertEquals(followCount.center.y, followLabel.center.y, 1f)
        assertEquals("Expanded number fields must share a fixed start", followCount.left, blockedCount.left, 1f)
        val blockedLabel = compose.onNodeWithTag("mine_blocked_label", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals("Expanded labels must share a fixed start", followLabel.left, blockedLabel.left, 1f)
        capture("profile-mine-expanded.png")
        avatar.performClick()
        compose.waitForIdle()
        assertEquals(small, avatar.fetchSemanticsNode().boundsInRoot.width, 1f)
        compose.onNodeWithTag("edit_local_profile").performClick()
        compose.onNodeWithTag("local_nickname_input").performTextReplacement("本地昵称测试")
        compose.onNodeWithTag("save_local_profile").performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithTag("local_nickname_input").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("mine_nickname").assertTextEquals("本地昵称测试")
        runBlocking { assertEquals("本地昵称测试", repo.localProfiles.profile("account:$ownerName").first().nickname) }
        compose.onNodeWithTag("edit_local_profile").performClick()
        compose.onNodeWithTag("local_nickname_input").performTextReplacement("取消后不保存")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        androidx.test.espresso.Espresso.pressBack()
        compose.waitForIdle()
        compose.onNodeWithTag("mine_nickname").assertTextEquals("本地昵称测试")
    }
    @Test fun settingsUseMeasuredRowsAndSwitchInsteadOfMaterialDefaults() {
        compose.runOnUiThread { compose.activity.setContent { PawTheme(false) { SettingsSectionScreen("search", app, false, {}, {}, {}) } } }
        val density = compose.activity.resources.displayMetrics.density
        val row = compose.onNodeWithTag("settings_media_switch").fetchSemanticsNode().boundsInRoot
        assertEquals(64f * density, row.height, 2f)
        val track = compose.onNodeWithTag("settings_media_switch_visual", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals(32f * density, track.width, 1f)
        assertEquals(20f * density, track.height, 1f)
        capture("profile-settings-search.png")
        compose.runOnUiThread { compose.activity.setContent { PawTheme(false) { SettingsSectionScreen("home_layout", app, false, {}, {}, {}) } } }
        compose.onNodeWithText("双列").assertIsDisplayed()
        compose.onNodeWithText("单列大封面").assertIsDisplayed()
        compose.onNodeWithText("单列左封面").assertIsDisplayed()
        capture("profile-settings-choices.png")
    }
    @Test fun photoIsDownsampledAndSurvivesSourceDeletion(): Unit = runBlocking {
        val source = File(vault, "avatar.png")
        val bitmap = Bitmap.createBitmap(1600, 1000, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.MAGENTA)
        source.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        repo.localProfiles.save("account:$ownerName", "头像测试", Uri.fromFile(source))
        val saved = repo.localProfiles.profile("account:$ownerName").first()
        assertTrue(source.delete())
        assertTrue(File(saved.avatar!!).exists())
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(saved.avatar, bounds)
        assertTrue(maxOf(bounds.outWidth, bounds.outHeight) <= 768)
        assertEquals(saved, LocalProfileStore(compose.activity).profile("account:$ownerName").first())
        assertEquals(LocalProfile(), repo.localProfiles.profile("different-fixture-account").first())
    }
    @Test fun authorCollapsesSearchesAllWorksAndSwitchesGlobalOrder() {
        runBlocking {
            previousAuthorSideCover = repo.authorSideCover.first()
            repo.setAuthorSideCover(false)
        }
        lateinit var vm: AuthorViewModel
        val detail = mutableStateOf(false)
        compose.runOnUiThread {
            vm = AuthorViewModel(repo, "fanbox", "fixture"); store.put("author", vm)
            compose.activity.setContent { PawTheme(false) {
                val holder = rememberSaveableStateHolder()
                if (detail.value) androidx.compose.material3.Text("作品详情占位")
                else holder.SaveableStateProvider("author") { AuthorScreen(vm, app, {}, { detail.value = true }, {}) }
            } }
        }
        compose.waitUntil(10000) { !vm.state.value.loading && vm.state.value.posts.isNotEmpty() }
        val avatarBounds = compose.onNodeWithTag("author_top_avatar").fetchSemanticsNode().boundsInRoot
        assertEquals("Author avatar must stay square before circle clipping", avatarBounds.width, avatarBounds.height, 1f)
        capture("profile-author-expanded.png")
        compose.onNodeWithTag("author_work_order").performClick()
        compose.waitUntil(10000) { !vm.state.value.loading && vm.state.value.oldest && vm.state.value.posts.firstOrNull()?.id == "92" }
        assertTrue(requests.any { it.queryParameter("o") == "50" })
        compose.onNodeWithTag("author_work_layout").performClick()
        compose.waitUntil(5000) { app.authorSideCover.value == true }
        compose.onNodeWithTag("author_works_grid").performScrollToIndex(11)
        compose.waitForIdle()
        capture("profile-author-collapsed.png")
        compose.onNodeWithText("作品 82").assertIsDisplayed().performClick()
        compose.onNodeWithText("作品详情占位").assertExists()
        compose.runOnUiThread { detail.value = false }
        compose.waitForIdle()
        compose.onNodeWithText("作品 82").assertIsDisplayed()
        compose.onNodeWithTag("author_toolbar_top").assertTextEquals("Fixture Artist")
        compose.onNodeWithTag("author_search").performClick()
        compose.onNodeWithTag("author_search_input").performTextInput("水着")
        compose.waitUntil(10000) { !vm.state.value.loading && vm.state.value.posts.firstOrNull()?.id == "search" }
        assertTrue(requests.any { it.encodedPath.startsWith("/api/") && it.queryParameter("q") == "水着" })
        fun imeVisible() = ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
            ?.isVisible(WindowInsetsCompat.Type.ime()) == true
        compose.waitUntil(5000) { imeVisible() }
        compose.onNodeWithText("水着 作品").performClick()
        compose.onNodeWithText("作品详情占位").assertExists()
        compose.runOnUiThread { detail.value = false }
        val search = compose.onNodeWithTag("author_search_input")
        search.assertTextContains("水着").assertIsNotFocused()
        compose.waitUntil(5000) { !imeVisible() }
        search.performTouchInput { click(Offset(width * .16f, height * .5f)) }
        search.assertIsFocused().assert(SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(2)))
        compose.waitUntil(5000) { imeVisible() }
        search.performImeAction()
        compose.onNodeWithTag("author_back").performClick()
        compose.onNodeWithTag("author_search").assertExists()
        compose.onNodeWithTag("author_search").performClick()
        compose.onNodeWithTag("author_search_input").assertExists()
        androidx.test.espresso.Espresso.pressBack()
        compose.waitForIdle()
        compose.onNodeWithTag("author_search_input").assertDoesNotExist()
        compose.waitUntil(10000) { !vm.state.value.loading && vm.state.value.posts.size > 12 }
        compose.onNodeWithTag("author_works_grid").performScrollToIndex(12)
        compose.onNodeWithTag("author_toolbar_top").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("author_work_layout").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "单列左封面")
        )
        compose.onNodeWithTag("author_top_avatar").assertIsDisplayed().assertHasNoClickAction()
        compose.onNodeWithTag("author_search").performClick()
        compose.onNodeWithTag("author_banner").performTouchInput { click(center) }
        compose.waitForIdle()
        compose.onNodeWithTag("author_search_input").assertDoesNotExist()
    }
}
