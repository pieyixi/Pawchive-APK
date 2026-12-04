package pw.pawchive.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withTimeoutOrNull

internal const val AuthorNameCopied = "作者名已复制到剪贴板"
internal const val DownloadAlreadyQueued = "所选文件已下载或正在下载"
internal const val ArchiveAlreadyExtracted = "这个压缩包已解压"
internal const val ArchiveExtractionComplete = "已解压到作品目录"

private fun briefHoldMillis(message: String): Long? = when {
    message == AuthorNameCopied -> 725L
    message == DownloadAlreadyQueued || message == ArchiveAlreadyExtracted || message == ArchiveExtractionComplete -> 925L
    message.startsWith("已加入 ") && message.endsWith(" 个下载任务") -> 925L
    message.startsWith("已补回 ") && message.endsWith(" 个文件") -> 925L
    else -> null
}

@Composable
internal fun PawNoticeHost(messages: Flow<String>, modifier: Modifier = Modifier) {
    val host = remember { SnackbarHostState() }
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(messages, accessibility) {
        messages.collectLatest { message ->
            host.currentSnackbarData?.dismiss()
            val baseDuration = if (message == "已取消屏蔽") 1600L else 4000L
            val duration = briefHoldMillis(message)
                ?: accessibility?.calculateRecommendedTimeoutMillis(baseDuration, containsIcons = false, containsText = true, containsControls = false)
                ?: baseDuration
            try {
                withTimeoutOrNull(duration) { host.showSnackbar(message, duration = SnackbarDuration.Indefinite) }
            } finally {
                host.currentSnackbarData?.dismiss()
            }
        }
    }
    SnackbarHost(host, modifier) { data ->
        Surface(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 68.dp), shape = RoundedCornerShape(6.dp),
            color = Color.Black.copy(alpha = .64f), contentColor = Color.White) {
            Box(Modifier.heightIn(min = 38.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center) {
                Text(data.visuals.message, fontSize = 14.sp, lineHeight = 20.sp)
            }
        }
    }
}
