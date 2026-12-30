package pw.pawchive.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "creators", indices = [Index("name"), Index("updated"), Index("indexed"), Index("favorited"), Index("service")])
data class CreatorRow(@PrimaryKey val key: String, val name: String, val service: String, val updated: Long, val payload: String,
    @ColumnInfo(defaultValue = "0") val indexed: Long = 0, @ColumnInfo(defaultValue = "0") val favorited: Long = 0)
@Entity(tableName = "posts", primaryKeys = ["scope", "key"], indices = [Index(value = ["scope", "time"])])
data class PostRow(val scope: String, val key: String, val time: Long, val payload: String)
@Entity(tableName = "marks", primaryKeys = ["scope", "key"])
data class SyncMark(val scope: String, val key: String, val updated: Long, val checked: Long)
@Entity(tableName = "collections", primaryKeys = ["owner", "kind", "key"])
data class CollectionRow(
    val owner: String, val kind: String, val key: String, val time: Long, val payload: String,
    @ColumnInfo(defaultValue = "'default'") val folderId: String = DefaultFavoriteFolder,
    @ColumnInfo(defaultValue = "0") val favoriteRank: Long = 0,
) {
    val displayRank get() = favoriteRank.takeIf { it != 0L } ?: time
}
@Entity(tableName = "favorite_folders", primaryKeys = ["owner", "id"])
data class FavoriteFolderRow(val owner: String, val id: String, val name: String, val created: Long)
@Entity(tableName = "downloads", indices = [Index(value = ["postKey", "url"])])
data class DownloadRow(
    @PrimaryKey val id: String, val name: String, val url: String, val destination: String,
    val status: String = "queued", val bytes: Long = 0, val total: Long = -1,
    val etag: String? = null, val error: String? = null, val created: Long = System.currentTimeMillis(),
    val postKey: String? = null,
    @ColumnInfo(defaultValue = "''") val directory: String = "",
    val workOrder: Int? = null,
    val archiveId: String? = null,
    val archiveName: String? = null,
)
@Entity(tableName = "download_works")
data class DownloadWork(@PrimaryKey val key: String, val folder: String, val title: String, val author: String, val cover: String?)
@Entity(tableName = "metadata")
data class Metadata(@PrimaryKey val key: String, val value: String)

@Dao
interface PawDao {
    @Upsert suspend fun creators(rows: List<CreatorRow>)
    @Query("SELECT * FROM creators WHERE `key` IN (:keys)") suspend fun creatorsByKey(keys: List<String>): List<CreatorRow>
    @Query("SELECT * FROM creators WHERE name LIKE '%' || :query || '%' ESCAPE '\\' ORDER BY name COLLATE NOCASE ASC, `key` ASC LIMIT :limit OFFSET :offset")
    suspend fun searchCreators(query: String, offset: Int = 0, limit: Int = 50): List<CreatorRow>
    @androidx.room.RawQuery suspend fun filterCreators(query: androidx.sqlite.db.SupportSQLiteQuery): List<CreatorRow>
    @Query("SELECT * FROM creators ORDER BY `key` LIMIT :limit OFFSET :offset") suspend fun creatorPage(offset: Int, limit: Int = 500): List<CreatorRow>
    @Query("DELETE FROM metadata WHERE `key` LIKE 'creator.ai:%'") suspend fun clearAiCreators()
    @Upsert suspend fun metadata(rows: List<Metadata>)
    @Query("SELECT * FROM metadata WHERE `key` LIKE 'search.page:%'") suspend fun searchPageMetadata(): List<Metadata>
    @Query("SELECT * FROM metadata WHERE `key` LIKE 'novel.v1:%'") suspend fun novelVerdictMetadata(): List<Metadata>
    @Query("SELECT COUNT(*) FROM creators") suspend fun creatorCount(): Int
    @Query("SELECT * FROM creators WHERE `key` = :key") suspend fun creator(key: String): CreatorRow?
    @Upsert suspend fun posts(rows: List<PostRow>)
    @Query("SELECT * FROM posts WHERE scope = :scope ORDER BY time DESC") fun watchPosts(scope: String): Flow<List<PostRow>>
    @Query("SELECT * FROM posts WHERE scope = :scope ORDER BY time DESC") suspend fun posts(scope: String): List<PostRow>
    @Query("SELECT payload FROM posts WHERE `key` = :key AND scope IN (:scopes)")
    suspend fun cachedPostPayloads(key: String, scopes: List<String>): List<String>
    @Query("SELECT * FROM posts WHERE scope = :scope ORDER BY time DESC LIMIT :limit OFFSET :offset")
    suspend fun postPage(scope: String, offset: Int, limit: Int = 50): List<PostRow>
    @Query("DELETE FROM posts WHERE scope = :scope") suspend fun clearPosts(scope: String)
    @Query("DELETE FROM posts WHERE scope = :scope AND `key` IN (:keys)") suspend fun removePosts(scope: String, keys: List<String>)
    @Query("DELETE FROM posts WHERE scope LIKE :pattern AND scope NOT IN (SELECT substr(`key`,14) FROM metadata WHERE `key` LIKE :metadataPattern ORDER BY CAST(value AS INTEGER) DESC LIMIT :limit)")
    suspend fun trimCaches(pattern: String, metadataPattern: String, limit: Int)
    @Query("DELETE FROM metadata WHERE `key` LIKE 'cache.access:%' AND substr(`key`,14) NOT IN (SELECT DISTINCT scope FROM posts)")
    suspend fun trimCacheMetadata()
    @Upsert suspend fun mark(value: SyncMark)
    @Query("SELECT * FROM marks WHERE scope = :scope") suspend fun marks(scope: String): List<SyncMark>
    @Upsert suspend fun collect(row: CollectionRow)
    @Upsert suspend fun collectAll(rows: List<CollectionRow>)
    @Insert suspend fun insertFavoriteFolder(row: FavoriteFolderRow)
    @Query("UPDATE favorite_folders SET name = :name WHERE owner = :owner AND id = :id")
    suspend fun renameFavoriteFolder(owner: String, id: String, name: String): Int
    @Query("SELECT * FROM favorite_folders WHERE owner = :owner ORDER BY created ASC, id ASC")
    fun watchFavoriteFolders(owner: String): Flow<List<FavoriteFolderRow>>
    @Query("SELECT * FROM favorite_folders WHERE owner = :owner")
    suspend fun favoriteFolders(owner: String): List<FavoriteFolderRow>
    @Query("UPDATE collections SET folderId = :target WHERE owner = :owner AND kind = 'favorite' AND folderId IN (:sources)")
    suspend fun reassignFavoriteFolders(owner: String, sources: List<String>, target: String)
    @Query("DELETE FROM favorite_folders WHERE owner = :owner AND id IN (:ids)")
    suspend fun deleteFavoriteFolders(owner: String, ids: List<String>)
    @Query("SELECT * FROM collections WHERE owner = :owner AND kind = 'favorite' AND `key` = :key")
    suspend fun favoriteRow(owner: String, key: String): CollectionRow?
    @Query("SELECT * FROM collections WHERE owner = :owner AND kind = 'favorite' ORDER BY CASE WHEN favoriteRank = 0 THEN time ELSE favoriteRank END DESC, `key` ASC")
    fun watchFavoriteRows(owner: String): Flow<List<CollectionRow>>
    @Query("SELECT * FROM collections WHERE owner = :owner AND kind = 'favorite' ORDER BY CASE WHEN favoriteRank = 0 THEN time ELSE favoriteRank END DESC, `key` ASC")
    suspend fun favoriteRows(owner: String): List<CollectionRow>
    @Query("DELETE FROM collections WHERE owner = :owner AND kind = 'favorite' AND `key` IN (:keys)")
    suspend fun removeFavoriteRows(owner: String, keys: List<String>)
    @Query("DELETE FROM collections WHERE owner = :owner AND kind = :kind AND `key` = :key") suspend fun uncollect(owner: String, kind: String, key: String)
    @Query("DELETE FROM collections WHERE owner = :owner AND kind = :kind AND `key` IN (:keys)")
    suspend fun uncollectMany(owner: String, kind: String, keys: List<String>)
    @Query("SELECT * FROM collections WHERE owner = :owner AND kind = 'history' ORDER BY time DESC, `key` ASC LIMIT :limit")
    fun watchHistory(owner: String, limit: Int): Flow<List<CollectionRow>>
    @Query("DELETE FROM collections WHERE owner = :owner AND kind = 'history' AND `key` IN (SELECT `key` FROM collections WHERE owner = :owner AND kind = 'history' ORDER BY time DESC, `key` ASC LIMIT -1 OFFSET :keep)")
    suspend fun trimHistory(owner: String, keep: Int)
    @Query("SELECT * FROM collections WHERE owner = :owner AND kind = :kind ORDER BY time DESC") fun watchCollection(owner: String, kind: String): Flow<List<CollectionRow>>
    @Query("SELECT * FROM collections WHERE owner = :owner AND kind = :kind ORDER BY time DESC") suspend fun collection(owner: String, kind: String): List<CollectionRow>
    @Query("SELECT * FROM collections WHERE owner = :owner AND kind = :kind AND `key` = :key")
    suspend fun collectionRow(owner: String, kind: String, key: String): CollectionRow?
    @Transaction suspend fun replaceLocalActivity(
        owner: String, id: String, activity: CollectionRow?, cleanup: CollectionRow?,
    ) {
        if (activity == null) uncollect(owner, "local-activity", id) else collect(activity)
        if (cleanup == null) uncollect(owner, "local-activity-cleanup", id) else collect(cleanup)
    }
    @Query("DELETE FROM collections WHERE owner = :owner AND kind = :kind") suspend fun clearCollection(owner: String, kind: String)
    @Upsert suspend fun download(row: DownloadRow)
    @Upsert suspend fun downloadFiles(rows: List<DownloadRow>)
    @Upsert suspend fun downloadWork(work: DownloadWork)
    @Query("SELECT * FROM download_works WHERE `key` = :key") suspend fun downloadWork(key: String): DownloadWork?
    @Query("SELECT * FROM download_works WHERE `key` IN (:keys)")
    suspend fun downloadWorksByKey(keys: List<String>): List<DownloadWork>
    @Query("SELECT * FROM download_works") fun downloadWorks(): Flow<List<DownloadWork>>
    @Query("SELECT EXISTS(SELECT 1 FROM download_works WHERE folder = :folder COLLATE NOCASE)") suspend fun hasDownloadFolder(folder: String): Boolean
    @Query("SELECT * FROM downloads WHERE postKey = :key AND url = :url AND status != 'cancelled' ORDER BY created DESC LIMIT 1")
    suspend fun matchingDownload(key: String, url: String): DownloadRow?
    @Query("UPDATE downloads SET status = 'extracted' WHERE id = :id AND status = 'complete'") suspend fun markArchiveExtracted(id: String)
    @Transaction suspend fun finishExtraction(rows: List<DownloadRow>, manifest: Metadata, encoding: Metadata? = null) {
        if (rows.isNotEmpty()) downloadFiles(rows)
        metadata(manifest)
        encoding?.let { metadata(it) }
    }
    @Query("SELECT * FROM downloads WHERE postKey = :key AND status = 'complete' AND url = ''")
    suspend fun extractedFilesForWork(key: String): List<DownloadRow>
    @Query("SELECT id FROM downloads WHERE postKey = :key AND (name LIKE '%.zip' OR name LIKE '%.rar')")
    suspend fun archiveIdsForWork(key: String): List<String>
    @Query("""SELECT EXISTS(SELECT 1 FROM downloads WHERE postKey = :key AND directory = :directory
        AND id != :id AND name = :name COLLATE NOCASE AND status != 'extracted')""")
    suspend fun hasDownloadName(key: String, directory: String, id: String, name: String): Boolean
    @Transaction suspend fun finishDownloadRename(row: DownloadRow, manifests: List<Metadata>) {
        download(row)
        manifests.forEach { metadata(it) }
    }
    @Query("DELETE FROM downloads WHERE id = :id AND status NOT IN ('queued','running')") suspend fun removeDownloadRecord(id: String)
    @Query("DELETE FROM downloads WHERE status NOT IN ('queued','running')") suspend fun clearDownloadRecords()
    @Query("SELECT * FROM downloads WHERE id = :id") suspend fun download(id: String): DownloadRow?
    @Query("SELECT * FROM downloads ORDER BY created DESC") fun downloads(): Flow<List<DownloadRow>>
    @Query("SELECT * FROM downloads WHERE postKey = :key ORDER BY created") fun downloadsForWork(key: String): Flow<List<DownloadRow>>
    @Query("SELECT * FROM downloads WHERE status IN ('queued','running')") suspend fun unfinishedDownloads(): List<DownloadRow>
    @Upsert suspend fun metadata(row: Metadata)
    @Query("SELECT value FROM metadata WHERE `key` = :key") suspend fun metadata(key: String): String?
    @Query("SELECT * FROM metadata WHERE `key` IN (:keys)") suspend fun metadataRows(keys: List<String>): List<Metadata>
    @Query("DELETE FROM metadata WHERE `key` = :key") suspend fun removeMetadata(key: String)
}

@Database(entities = [CreatorRow::class, PostRow::class, SyncMark::class, CollectionRow::class, FavoriteFolderRow::class, DownloadRow::class, DownloadWork::class, Metadata::class], version = 6, exportSchema = true)
abstract class PawDatabase : RoomDatabase() { abstract fun dao(): PawDao }
