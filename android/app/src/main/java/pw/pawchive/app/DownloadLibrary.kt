package pw.pawchive.app

import pw.pawchive.data.DownloadRow
import pw.pawchive.data.DownloadWork

internal data class DownloadGroup(val ids: List<String>, val names: List<String>, val completed: Int, val latest: Long)
internal data class DownloadLibrary(val entries: List<DownloadWork> = emptyList(), val groups: Map<String, DownloadGroup> = emptyMap(), val legacy: List<DownloadRow> = emptyList())

/** Progress bytes belong to individual file rows, and must not rebuild the entire work library. */
internal fun buildDownloadLibrary(rows: List<DownloadRow>, works: List<DownloadWork>, savedOrder: List<String>): DownloadLibrary {
    val grouped = rows.asSequence().filter { it.status != "extracted" && it.postKey != null }.groupBy { it.postKey!! }
        .mapValues { (_, files) -> DownloadGroup(files.map { it.id }, files.map { it.name }, files.count { it.status == "complete" }, files.maxOf { it.created }) }
    val latest = works.filter { it.key in grouped }.sortedByDescending { grouped[it.key]?.latest ?: 0L }
    val byKey = latest.associateBy { it.key }
    return DownloadLibrary(orderDownloadedWorkKeys(latest.map { it.key }, savedOrder).mapNotNull(byKey::get), grouped, rows.filter { it.postKey == null })
}
