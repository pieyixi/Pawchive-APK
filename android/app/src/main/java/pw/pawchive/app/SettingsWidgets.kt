package pw.pawchive.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*

private val SettingsAccent = Color(0xFFFF679A)
@Composable private fun settingsHint() = if (MaterialTheme.colorScheme.surface.luminance() < .5f)
    MaterialTheme.colorScheme.onSurfaceVariant else Color(0xFF999999)

/** 864px reference at 2.2px/dp: 35px group gaps, 100px plain rows, 140px subtitle rows. */
@Composable
internal fun SettingsPage(title: String, back: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val background = if (MaterialTheme.colorScheme.surface.luminance() < .5f) MaterialTheme.colorScheme.surfaceVariant else Color(0xFFF1F2F4)
    Column(Modifier.fillMaxSize().background(background)) {
        Box(Modifier.fillMaxWidth().height(56.dp).background(MaterialTheme.colorScheme.surface)) {
            IconButton(onClick = back, modifier = Modifier.align(Alignment.CenterStart)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(title, Modifier.align(Alignment.Center).testTag("page_title"), fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal)
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), content = content)
    }
}

@Composable
internal fun SettingsDivider() {
    HorizontalDivider(Modifier.padding(start = 12.dp), thickness = with(LocalDensity.current) { 1f.toDp() }, color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
internal fun SettingsNavigationRow(title: String, subtitle: String? = null, enabled: Boolean = true, click: () -> Unit) {
    SettingsRow(title, subtitle, Modifier.clickable(enabled = enabled, onClick = click)) {
        Box(Modifier.width(40.dp), contentAlignment = Alignment.CenterEnd) {
            Icon(Icons.Outlined.ChevronRight, null, Modifier.size(20.dp), tint = settingsHint())
        }
    }
}

@Composable
internal fun SettingsRow(title: String, subtitle: String?, interaction: Modifier, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).clipToBounds().then(interaction)
        .heightIn(min = if (subtitle == null) 46.dp else 64.dp).padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal)
            if (subtitle != null) Text(subtitle, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal, color = settingsHint())
        }
        trailing()
    }
}

@Composable
internal fun SettingsSwitch(label: String, checked: Boolean, tag: String, subtitle: String? = null,
    enabled: Boolean = true, change: (Boolean) -> Unit) {
    val position by animateFloatAsState(if (checked) 1f else 0f, tween(160), label = "Settings thumb")
    val track by animateColorAsState(if (checked) SettingsAccent else Color(0xFFBDBDBD), tween(160), label = "Settings track")
    SettingsRow(label, subtitle, Modifier.testTag(tag).semantics { contentDescription = label }
        .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = change)) {
        Box(Modifier.width(40.dp).height(20.dp), contentAlignment = Alignment.CenterEnd) {
            Canvas(Modifier.size(32.dp, 20.dp).testTag("${tag}_visual")) {
                drawRoundRect(track.copy(alpha = if (enabled) 1f else .4f), cornerRadius = CornerRadius(10.dp.toPx()))
                drawCircle(Color.White, 7.dp.toPx(), Offset((10 + 12 * position).dp.toPx(), 10.dp.toPx()))
            }
        }
    }
}

@Composable
internal fun SettingsChoiceRow(title: String, subtitle: String, selected: Boolean, enabled: Boolean, click: () -> Unit) {
    val hint = settingsHint()
    val dot by animateFloatAsState(if (selected) 1f else 0f, tween(140), label = "Settings choice")
    SettingsRow(title, subtitle, Modifier.selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = click)) {
        Box(Modifier.width(40.dp).height(24.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(20.dp)) {
                val tint = (if (selected) SettingsAccent else hint).copy(alpha = if (enabled) 1f else .4f)
                drawCircle(tint, 9.dp.toPx(), style = Stroke(1.8.dp.toPx()))
                if (dot > 0f) drawCircle(SettingsAccent.copy(alpha = dot), 5.5.dp.toPx() * dot)
            }
        }
    }
}
