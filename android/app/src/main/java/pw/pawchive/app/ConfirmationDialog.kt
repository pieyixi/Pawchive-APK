package pw.pawchive.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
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
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    ConfirmationAction(
                        cancelLabel, actionStyle, colors.onSurface, onDismiss,
                        labelPadding = PaddingValues(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                    )
                    VerticalDivider(thickness = onePixel, color = dividerColor)
                    ConfirmationAction(
                        confirmLabel, actionStyle, if (confirmEnabled) Pink else colors.onSurface.copy(alpha = .38f), onConfirm,
                        enabled = confirmEnabled,
                        labelPadding = PaddingValues(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun RowScope.ConfirmationAction(
    label: String,
    style: TextStyle,
    color: Color,
    onClick: () -> Unit,
    labelPadding: PaddingValues,
    enabled: Boolean = true,
) {
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val pressedColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .12f)
    Box(
        Modifier.weight(1f).heightIn(min = 44.dp).fillMaxHeight()
            .drawBehind { if (enabled && pressed) drawRect(pressedColor) }
            .clickable(interactionSource = interactions, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(labelPadding),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = style, color = color)
    }
}
