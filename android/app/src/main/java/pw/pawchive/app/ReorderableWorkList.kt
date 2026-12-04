package pw.pawchive.app

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex

@Composable
internal fun ReorderableWorkList(
    keys: List<String>,
    reordering: Boolean,
    modifier: Modifier,
    listTag: String,
    handleTag: String,
    emptyMessage: String? = null,
    afterWorks: LazyListScope.() -> Unit = {},
    onOrder: (List<String>) -> Unit,
    rowContent: @Composable (String, (@Composable () -> Unit)?) -> Unit,
) {
    val listState = rememberLazyListState()
    var order by remember { mutableStateOf<List<String>?>(null) }
    var dragged by remember { mutableStateOf<String?>(null) }
    var fingerY by remember { mutableFloatStateOf(0f) }
    val displayed = order ?: keys
    val displayedNow by rememberUpdatedState(displayed)
    val keysNow by rememberUpdatedState(keys)
    val orderCallback by rememberUpdatedState(onOrder)
    LaunchedEffect(keys) { if (dragged == null) order = null }

    fun moveAcross(direction: Float) {
        val key = dragged ?: return
        val working = order ?: return
        val from = working.indexOf(key)
        if (from < 0) return
        val candidates = listState.layoutInfo.visibleItemsInfo.mapNotNull { item ->
            val itemKey = item.key as? String ?: return@mapNotNull null
            val index = working.indexOf(itemKey)
            val center = item.offset + item.size / 2f
            index.takeIf { it >= 0 && (direction > 0 && it > from && fingerY > center || direction < 0 && it < from && fingerY < center) }
        }
        val target = (if (direction > 0) candidates.maxOrNull() else candidates.minOrNull()) ?: return
        if (minOf(from, target) <= listState.firstVisibleItemIndex) {
            // A stable key would otherwise pull the viewport along with the row being moved.
            listState.requestScrollToItem(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        }
        order = working.toMutableList().apply { add(target, removeAt(from)) }
    }

    val edge = with(LocalDensity.current) { 54.dp.toPx() }
    val maxStep = with(LocalDensity.current) { 11.dp.toPx() }
    LaunchedEffect(dragged) {
        while (dragged != null) {
            withFrameNanos { }
            val info = listState.layoutInfo
            val start = info.viewportStartOffset + edge
            val end = info.viewportEndOffset - edge
            val step = when {
                fingerY < start -> -((start - fingerY) / edge).coerceAtMost(1f) * maxStep
                fingerY > end -> ((fingerY - end) / edge).coerceAtMost(1f) * maxStep
                else -> 0f
            }
            val lastRow = info.visibleItemsInfo.firstOrNull { it.key == order?.lastOrNull() }
            val atEnd = step > 0f && lastRow != null && lastRow.offset + lastRow.size <= info.viewportEndOffset
            if (!atEnd && step != 0f && listState.scrollBy(step) != 0f) moveAcross(step)
        }
    }

    val handleWidth = 48.dp
    val handleWidthPx = with(LocalDensity.current) { handleWidth.toPx() }
    LazyColumn(modifier.fillMaxWidth().testTag(listTag).pointerInput(reordering, handleWidthPx) {
        if (!reordering) return@pointerInput
        // Keep the pointer on the list as rows exchange places under the finger.
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (down.position.x < size.width - handleWidthPx) return@awaitEachGesture
            val row = listState.layoutInfo.visibleItemsInfo.firstOrNull {
                down.position.y >= it.offset && down.position.y < it.offset + it.size
            } ?: return@awaitEachGesture
            val key = row.key as? String ?: return@awaitEachGesture
            if (key !in displayedNow) return@awaitEachGesture
            val center = row.offset + row.size / 2f
            val grabOffset = down.position.y - center
            var committed = false
            try {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                    if (change.isConsumed) break
                    if (!change.pressed) {
                        if (dragged != null) {
                            change.consume()
                            val latestKeys = keysNow
                            val moved = order.orEmpty().filter { it in latestKeys }
                            val movedSet = moved.toSet()
                            val merged = latestKeys.filterNot { it in movedSet } + moved
                            if (merged != latestKeys) orderCallback(merged)
                            order = merged
                            committed = true
                        }
                        break
                    }
                    val y = change.position.y
                    if (dragged == null) {
                        val distance = change.position - down.position
                        if (kotlin.math.abs(distance.y) <= viewConfiguration.touchSlop) continue
                        if (kotlin.math.abs(distance.x) > kotlin.math.abs(distance.y)) break
                        order = displayedNow
                        fingerY = center
                        dragged = key
                    }
                    change.consume()
                    val previousY = fingerY
                    fingerY = y - grabOffset
                    moveAcross(fingerY - previousY)
                }
            } finally {
                if (dragged != null) {
                    if (!committed) order = null
                    dragged = null
                }
            }
        }
    }, state = listState) {
        if (keys.isEmpty() && emptyMessage != null) item { StatusContent(false, emptyMessage) }
        items(displayed, key = { it }, contentType = { "work-row" }) { key ->
            val active = dragged == key
            val position = displayed.indexOf(key)
            fun moveOne(offset: Int): Boolean {
                val target = position + offset
                if (target !in displayed.indices) return false
                val changed = displayed.toMutableList().apply { add(target, removeAt(position)) }
                order = changed
                orderCallback(changed)
                return true
            }
            Column(
                Modifier.fillMaxWidth().then(if (active) Modifier.zIndex(1f).graphicsLayer {
                    val row = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
                    translationY = if (row == null) 0f else fingerY - row.offset - row.size / 2f
                } else Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null))
                    .background(MaterialTheme.colorScheme.surface),
            ) {
                val handle: (@Composable () -> Unit)? = if (reordering) {
                    {
                        Box(Modifier.size(handleWidth).semantics {
                            customActions = buildList {
                                if (position > 0) add(CustomAccessibilityAction("上移") { moveOne(-1) })
                                if (position < displayed.lastIndex) add(CustomAccessibilityAction("下移") { moveOne(1) })
                            }
                        }.testTag(handleTag), contentAlignment = Alignment.Center) {
                            Icon(Icons.Outlined.DragHandle, "拖动排序", Modifier.size(21.dp), tint = MaterialTheme.colorScheme.outline)
                        }
                    }
                } else null
                rowContent(key, handle)
            }
        }
        afterWorks()
    }
}
