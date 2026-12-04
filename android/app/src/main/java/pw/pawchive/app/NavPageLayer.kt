package pw.pawchive.app

import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.ui.LocalNavAnimatedContentScope

@Composable
internal fun rememberPageLayerDecorator(stack: List<NavKey>, returning: Boolean, searchReturn: Boolean): NavEntryDecorator<NavKey> {
    val contentKeys = remember(stack) { stack.map { NavEntry(it) {}.contentKey } }
    val currentStack = rememberUpdatedState(contentKeys)
    val isReturning = rememberUpdatedState(returning)
    val search = rememberUpdatedState(searchReturn || stack.lastOrNull() is WorkSearchKey)
    return remember {
        NavEntryDecorator<NavKey> { entry ->
            val keys = currentStack.value
            val underlay = !search.value && entry.contentKey in keys && (entry.contentKey != keys.lastOrNull() || isReturning.value)
            val transition = LocalNavAnimatedContentScope.current.transition
            val dim = transition.animateFloat(transitionSpec = { PawMotion.pageDim() }, label = "Page underlay") {
                if (underlay && it != EnterExitState.Visible) .5f else 0f
            }
            // Every moving page is a full opaque surface. Dim belongs only to the page underneath;
            // content never uses a crossfade, and all changes in dim are read in the draw phase.
            Box(Modifier.fillMaxSize().clipToBounds().background(MaterialTheme.colorScheme.background).drawWithContent {
                drawContent()
                if (dim.value > 0f) drawRect(Color.Black.copy(alpha = dim.value))
            }) { entry.Content() }
        }
    }
}
