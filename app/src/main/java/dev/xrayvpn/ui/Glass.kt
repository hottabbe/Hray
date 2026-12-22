package dev.xrayvpn.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun HrayRoot(
    modifier: Modifier = Modifier,
    routeOrigins: RouteOrigins? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    CompositionLocalProvider(
        LocalContentColor provides colors.onSurface,
        LocalTextStyle provides MaterialTheme.typography.bodyLarge,
        LocalMotionPolicy provides rememberMotionPolicy(),
        LocalRouteOrigins provides routeOrigins,
    ) {
        Box(modifier.fillMaxSize().background(colors.background), content = content)
    }
}

@Composable
internal fun Modifier.glass(
    shape: Shape = RoundedCornerShape(22.dp),
    tint: Color = Color.Unspecified,
    strong: Boolean = false,
): Modifier {
    val colors = MaterialTheme.colorScheme
    val fill = when {
        tint != Color.Unspecified -> tint.copy(alpha = 0.14f).compositeOver(colors.surface)
        strong -> colors.surfaceContainerHigh
        else -> colors.surface
    }
    return clip(shape).background(fill)
}

@Composable
internal fun GlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(22.dp),
    tint: Color = Color.Unspecified,
    strong: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier.glass(shape, tint, strong), content = content)
}

@Composable
internal fun GlassIconButton(
    onClick: () -> Unit,
    icon: ImageVector,
    description: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .size(38.dp)
            .pressScale(interaction, 0.9f)
            .glass(CircleShape, strong = false)
            .clickable(interaction, ripple(bounded = false), enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = description, Modifier.size(21.dp))
    }
}

@Composable
internal fun GlassToggle(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val offset by animateDpAsState(if (checked) 23.dp else 3.dp, spring(dampingRatio = 0.72f, stiffness = 520f), label = "toggle")
    val colors = MaterialTheme.colorScheme
    val track by animateColorAsState(
        if (checked) colors.primary else colors.surfaceContainerHighest,
        tween(HrayMotion.Feedback), label = "toggle color",
    )
    val view = LocalView.current
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .width(46.dp)
            .height(26.dp)
            .pressScale(interaction)
            .clip(CircleShape)
            .toggleable(
                value = checked,
                interactionSource = interaction,
                indication = ripple(),
                enabled = enabled,
                role = Role.Switch,
            ) {
                view.toggleTick(it)
                onCheckedChange(it)
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(width = 46.dp, height = 26.dp)
                .background(if (enabled) track else track.copy(alpha = 0.5f).compositeOver(colors.surface), CircleShape),
        ) {
            Box(
                Modifier.offset(x = offset, y = 3.dp).size(20.dp)
                    .shadow(2.dp, CircleShape)
                    .background(Color.White, CircleShape),
            )
        }
    }
}

@Composable
internal fun GlassSection(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    defaultExpanded: Boolean = false,
    content: @Composable () -> Unit,
) {
    var expanded by rememberSaveable(title) { mutableStateOf(defaultExpanded) }
    androidx.compose.material3.Surface(
        Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(22.dp),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(),
                    ) { expanded = !expanded }
                    .padding(horizontal = 18.dp, vertical = 15.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (icon != null) Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    if (subtitle != null) Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = if (expanded) "Свернуть" else "Развернуть",
                    modifier = Modifier.size(22.dp),
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(HrayMotion.enter()) + fadeIn(tween(HrayMotion.Feedback)),
                exit = shrinkVertically(HrayMotion.exit()) + fadeOut(tween(HrayMotion.Feedback)),
            ) {
                Column(Modifier.fillMaxWidth()) {
                    content()
                }
            }
        }
    }
}

@Composable
internal fun SettingsRow(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    trailing: @Composable (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(),
            ) { onClick() } else Modifier)
            .padding(horizontal = 18.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(20.dp), tint = LocalContentColor.current.copy(alpha = 0.72f))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (trailing != null) {
            trailing()
        } else if (onClick != null) {
            Icon(
                Icons.Default.KeyboardArrowRight,
                null,
                Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun GlassBottomBar(
    selectedConnection: Boolean,
    onConnection: () -> Unit,
    onSettings: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .navigationBarsPadding().height(66.dp)
            .padding(horizontal = 20.dp)
            .padding(bottom = 6.dp)
            .selectableGroup(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Tab(Modifier.weight(1f), selectedConnection, "Подключение", "⚡", onConnection)
        Tab(Modifier.weight(1f), !selectedConnection, "Настройки", "⚙️", onSettings)
    }
}

@Composable
private fun Tab(
    modifier: Modifier,
    selected: Boolean,
    label: String,
    icon: String,
    onClick: () -> Unit,
) {
    val color by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        tween(HrayMotion.Feedback), label = "tab color",
    )
    val indicator by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        tween(HrayMotion.Feedback), label = "tab indicator",
    )
    val interaction = remember { MutableInteractionSource() }
    val view = LocalView.current
    Column(
        modifier.heightIn(min = 48.dp).clip(CircleShape).selectable(
            selected, interaction, ripple(), role = Role.Tab,
            onClick = {
                if (!selected) view.selectionTick()
                onClick()
            },
        ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        Box(
            Modifier.size(64.dp, 28.dp).pressScale(interaction, 0.91f).background(indicator, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(icon, fontSize = 14.sp, modifier = Modifier.clearAndSetSemantics { })
        }
        Text(label, color = color, fontSize = 11.sp, lineHeight = 14.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
    }
}

@Composable
internal fun GlassHeaderTitle(title: String, subtitle: String? = null) {
    Column(Modifier.fillMaxWidth()) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
