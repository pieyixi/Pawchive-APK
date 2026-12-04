package pw.pawchive.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun ListSearchField(query: String, onQuery: (String) -> Unit, label: String, tag: String, focusOnOpen: MutableState<Boolean>) {
    SearchInput(query, onQuery, label, Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag(tag), focusOnOpen)
}

@Composable
internal fun SearchInput(
    query: String,
    onQuery: (String) -> Unit,
    label: String,
    modifier: Modifier,
    focusOnOpen: MutableState<Boolean>? = null,
    active: Boolean = true,
    onActivate: () -> Unit = {},
    onSubmit: (() -> Unit)? = null,
) {
    val style = searchTextStyle()
    val focus = remember { FocusRequester() }
    var editing by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf(TextFieldValue(query, TextRange(query.length))) }
    fun beginEditing() {
        input = TextFieldValue(query, TextRange(query.length))
        onActivate()
        editing = true
    }
    LaunchedEffect(active, focusOnOpen?.value) {
        if (active && focusOnOpen?.value == true) {
            focusOnOpen.value = false
            beginEditing()
        }
    }
    LaunchedEffect(active, editing) {
        if (active && editing) focus.requestFocus()
    }
    BasicTextField(
        value = if (input.text == query) input else TextFieldValue(query, TextRange(query.length)),
        onValueChange = {
            input = it
            if (it.text != query) onQuery(it.text)
        },
        modifier = modifier.focusProperties { canFocus = active && editing }.focusRequester(focus)
            .onFocusChanged { if (!it.isFocused) editing = false },
        singleLine = true, textStyle = style, cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        readOnly = !editing || !active,
        keyboardOptions = KeyboardOptions(imeAction = if (onSubmit != null) ImeAction.Search else ImeAction.Done),
        keyboardActions = if (onSubmit == null) KeyboardActions.Default else KeyboardActions(onSearch = { onSubmit() }),
        decorationBox = { content ->
            HomeSearchOutline(query, label, style, { onQuery("") },
                onActivate = if (active && !editing) ::beginEditing else null, content = content)
        },
    )
}

@Composable
internal fun BulkManageButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(Icons.Outlined.Checklist, "批量管理") }
}

@Composable
internal fun BulkCheckMark(checked: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    val edge = when {
        !enabled -> colors.onSurface.copy(alpha = .24f)
        checked -> colors.primary
        else -> colors.outline
    }
    Canvas(modifier.size(20.dp)) {
        val corner = 2.dp.toPx()
        val border = 1.5.dp.roundToPx().toFloat()
        drawRoundRect(edge, cornerRadius = CornerRadius(corner))
        if (checked) {
            val check = Path().apply {
                moveTo(size.width * .25f, size.height * .51f)
                lineTo(size.width * .43f, size.height * .69f)
                lineTo(size.width * .75f, size.height * .34f)
            }
            drawPath(check, colors.onPrimary, style = Stroke(border, cap = StrokeCap.Round, join = StrokeJoin.Round))
        } else {
            drawRoundRect(colors.surface, topLeft = Offset(border, border),
                size = Size(size.width - border * 2f, size.height - border * 2f),
                cornerRadius = CornerRadius((corner - border).coerceAtLeast(0f)))
        }
    }
}

@Composable
internal fun BulkSelectionBar(
    all: Boolean,
    hasItems: Boolean,
    onSelectAll: (Boolean) -> Unit,
    actions: @Composable RowScope.() -> Unit,
) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.widthIn(min = 48.dp).heightIn(min = 52.dp).clipToBounds()
                .toggleable(all, enabled = hasItems, role = Role.Checkbox, onValueChange = onSelectAll)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BulkCheckMark(all, enabled = hasItems)
            Spacer(Modifier.width(6.dp))
            Text("全选", fontSize = 14.sp)
        }
        Spacer(Modifier.weight(1f))
        actions()
    }
}
