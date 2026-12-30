/*
 *     Pupil, Hitomi.la viewer for Android
 *     Copyright (C) 2026  tom5079
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package pw.pawchive.media.reader

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.RadioButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import pw.pawchive.data.RemoteFile
import pw.pawchive.media.reader.PreviewReaderSource as Cache

private const val PAGE_GRID_COLUMNS = 3

private val PageThumbnailRatio = 3f / 4f
private val PageGridSpacing = 8.dp

@Composable
fun ReaderThumbnailGrid(
    state: LazyGridState,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(PageGridSpacing),
    content: LazyGridScope.() -> Unit,
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(PAGE_GRID_COLUMNS),
        modifier = modifier,
        state = state,
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(PageGridSpacing),
        verticalArrangement = Arrangement.spacedBy(PageGridSpacing),
        content = content,
    )
}

@Composable
fun ReaderThumbnail(model: Any?, interaction: Modifier, overlay: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit = {}) {
    Box(
        Modifier.aspectRatio(PageThumbnailRatio).clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceVariant).then(interaction)
    ) {
        if (model != null) {
            AsyncImage(model = model, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        overlay()
    }
}

/**
 * Every page of the gallery as a thumbnail, for reading on from one of them.
 *
 * The sheet opens over the row [currentPage] is in, since the pages around the
 * one being read are the ones worth looking at first.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderPageGridSheet(
    cache: Cache?,
    pageCount: Int,
    currentPage: Int,
    downloadedPages: List<Boolean>,
    onPageSelected: (Int) -> Unit,
    onDismiss: () -> Unit,
    selectedPages: Set<Int>? = null,
    onSelectAll: (Boolean) -> Unit = {},
    original: Boolean = false,
    onOriginalChange: (Boolean) -> Unit = {},
    onDownload: () -> Unit = {},
    files: List<RemoteFile> = emptyList(),
    localPages: List<Uri> = emptyList(),
) {
    val navigationBars = WindowInsets.navigationBars.asPaddingValues()
    val layoutDirection = LocalLayoutDirection.current

    val gridState = rememberLazyGridState(
        initialFirstVisibleItemIndex =
            (currentPage - 1).coerceAtLeast(0) / PAGE_GRID_COLUMNS * PAGE_GRID_COLUMNS
    )

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = selectedPages != null)) {
        Column {
        Box(Modifier.weight(1f, fill = false)) {
            ReaderThumbnailGrid(
                modifier = Modifier.testTag("reader_page_grid"),
                state = gridState,
                // The grid scrolls under the navigation bar rather than stopping
                // above it, so the last row can still be reached.
                contentPadding = PaddingValues(
                    start = PageGridSpacing + navigationBars.calculateStartPadding(layoutDirection),
                    top = PageGridSpacing,
                    end = PageGridSpacing + navigationBars.calculateEndPadding(layoutDirection),
                    bottom = PageGridSpacing + navigationBars.calculateBottomPadding(),
                ),
            ) {
                items(pageCount) { index ->
                    PageThumbnail(
                        cache = cache,
                        page = index + 1,
                        downloaded = downloadedPages.getOrElse(index) { false },
                        current = index + 1 == currentPage,
                        selected = selectedPages?.contains(index + 1),
                        directModel = localPages.getOrNull(index) ?: files.getOrNull(index)?.thumbnail,
                        onClick = { onPageSelected(index + 1) },
                    )
                }
            }

            // A gallery is hundreds of pages long, and the thumb is the only way
            // across it that does not mean flinging the grid over and over.
            FastScroller(
                state = gridState,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .fillMaxHeight()
                    .padding(
                        end = navigationBars.calculateEndPadding(layoutDirection),
                        bottom = navigationBars.calculateBottomPadding(),
                    ),
            )
        }
        if (selectedPages != null) {
            val allSelected = pageCount > 0 && selectedPages.size == pageCount
            val gap = with(LocalDensity.current) { MaterialTheme.typography.bodyLarge.fontSize.toDp() }
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.heightIn(min = 48.dp).toggleable(allSelected, enabled = pageCount > 0,
                    role = Role.Checkbox, onValueChange = onSelectAll).testTag("reader_download_all"),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(allSelected, onCheckedChange = null)
                    Spacer(Modifier.size(6.dp))
                    Text("全选")
                }
                Spacer(Modifier.width(gap))
                Row(Modifier.heightIn(min = 48.dp).toggleable(original, role = Role.RadioButton,
                    onValueChange = onOriginalChange).testTag("reader_download_original"),
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(original, onClick = null)
                    Spacer(Modifier.size(6.dp))
                    Text("原图")
                }
                Spacer(Modifier.weight(1f))
                Button(onClick = onDownload, enabled = selectedPages.isNotEmpty()) { Text("下载") }
            }
        }
        }
    }
}

@Composable
private fun PageThumbnail(
    cache: Cache?,
    page: Int,
    downloaded: Boolean,
    current: Boolean,
    selected: Boolean?,
    directModel: Any? = null,
    onClick: () -> Unit,
) {
    // Prefer Coil's existing memory/disk cache directly; only fall back to the reader
    // file cache when no direct URI or thumbnail URL was supplied.
    val model = if (directModel != null || cache == null) directModel else {
        val uri by produceState<Uri?>(null, cache, page, downloaded) {
            value = withContext(Dispatchers.IO) { runCatching { cache.pageUri(page - 1, false) }.getOrNull() }
        }
        uri
    }

    val shape = MaterialTheme.shapes.small

    ReaderThumbnail(
        model, if (selected == null) Modifier.clickable(onClick = onClick)
                else Modifier.toggleable(selected, role = Role.Checkbox) { onClick() }
                    .semantics { contentDescription = "第 ${page} 张" }
    ) {
        if (current && selected == null)
            Box(
                Modifier
                    .fillMaxSize()
                    .border(2.dp, MaterialTheme.colorScheme.primary, shape)
            )

        if (selected != null) {
            val shape = androidx.compose.foundation.shape.CircleShape
            Box(Modifier.align(Alignment.BottomEnd).padding(6.dp).size(22.dp)
                .background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.scrim.copy(alpha = .36f), shape)
                .border(1.5.dp, if (selected) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.White, shape),
                contentAlignment = Alignment.Center) {
                if (selected) Text("✓", color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelSmall)
            }
        } else Text(
            page.toString(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.inverseOnSurface,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(4.dp)
                .background(MaterialTheme.colorScheme.inverseSurface, shape)
                .padding(horizontal = 4.dp, vertical = 2.dp),
        )
    }
}
