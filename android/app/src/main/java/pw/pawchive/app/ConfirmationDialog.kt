package pw.pawchive.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider

@Composable
internal fun PawConfirmationDialog(
    title: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    cancelLabel: String = "取消",
    confirmEnabled: Boolean = true,
    supportingContent: (@Composable () -> Unit)? = null,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.setDimAmount(.5f) }
        val colors = MaterialTheme.colorScheme
        val onePixel = with(LocalDensity.current) { 1f.toDp() }
        val dividerColor = colors.onSurface.copy(alpha = .09f)
        val actionStyle = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontSize = 16.sp,
            lineHeight = 22.sp,
            textAlign = TextAlign.Center,
        )
        Surface(
            modifier = Modifier.padding(horizontal = 20.dp).widthIn(max = 280.dp).fillMaxWidth(),
            color = colors.surfaceVariant,
            contentColor = colors.onSurface,
            shape = RoundedCornerShape(8.dp),
        ) {
            Column {
                Column(
                    modifier = Modifier.weight(1f, fill = false).fillMaxWidth()
                        .verticalScroll(rememberScrollState()).heightIn(min = 76.dp)
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(title, style = actionStyle)
                    if (supportingContent != null) {
                        Spacer(Modifier.height(6.dp))
                        ProvideTextStyle(actionStyle.copy(fontSize = 14.sp, lineHeight = 20.sp)) {
                            supportingContent()
                        }
                    }
                }
                HorizontalDivider(thickness = onePixel, color = dividerColor)
                Row(Modifier.padding(horizontal = 12.dp).height(IntrinsicSize.Min)) {
                    Box(
                        Modifier.weight(1f).heightIn(min = 44.dp).fillMaxHeight()
                            .clickable(role = Role.Button, onClick = onDismiss)
                            .padding(horizontal = 4.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(cancelLabel, style = actionStyle)
                    }
                    VerticalDivider(thickness = onePixel, color = dividerColor)
                    Box(
                        Modifier.weight(1f).heightIn(min = 44.dp).fillMaxHeight()
                            .clickable(enabled = confirmEnabled, role = Role.Button, onClick = onConfirm)
                            .padding(horizontal = 4.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            confirmLabel,
                            style = actionStyle,
                            color = if (confirmEnabled) Pink else colors.onSurface.copy(alpha = .38f),
                        )
                    }
                }
            }
        }
    }
}
