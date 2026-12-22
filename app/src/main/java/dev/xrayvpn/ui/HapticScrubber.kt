package dev.xrayvpn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import kotlin.math.roundToInt

@Composable
internal fun HapticScrubber(
    label: String,
    value: Int,
    values: List<Int>,
    defaultValue: Int,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    formatValue: (Int) -> String = { it.toString() },
    enabled: Boolean = true,
    manualRange: IntRange? = null,
) {
    var extras by remember(values) { mutableStateOf(emptyList<Int>()) }
    var manualValue by remember { mutableStateOf<Int?>(null) }
    val ticks = remember(values, extras, value, defaultValue) {
        (values + extras + value + defaultValue).distinct().sorted()
    }
    val current = ticks.indexOf(value)
    var position by remember(ticks, current) { mutableFloatStateOf(current.toFloat()) }
    var dragging by remember { mutableStateOf(false) }
    var manualOpen by remember { mutableStateOf(false) }
    var manualText by remember(manualOpen) { mutableStateOf(value.toString()) }
    val last = ticks.lastIndex
    val index by remember(ticks, current) {
        derivedStateOf { if (dragging) position.roundToInt() else current }
    }
    val view = LocalView.current
    val colors = MaterialTheme.colorScheme
    val commit: (Int) -> Unit = { target ->
        if (target != value) {
            // A manually entered value stays on the ruler until another value is chosen.
            if (target != manualValue) {
                extras = emptyList()
                manualValue = null
            }
            onValueChange(target)
        }
    }
    val commitLatest by rememberUpdatedState(commit)
    val selectedTick by rememberUpdatedState(ticks[index])
    val trackColor = colors.surfaceContainer
    Column(
        modifier.fillMaxWidth().background(trackColor, RoundedCornerShape(16.dp))
            .padding(vertical = 10.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 10.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                Modifier.weight(1f).clearAndSetSemantics { },
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
            )
            Text(
                formatValue(ticks[index]),
                Modifier
                    .padding(start = 8.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = enabled, role = Role.Button) {
                        manualText = ticks[index].toString()
                        manualOpen = true
                    }
                    .semantics { contentDescription = "$label: ввести точное значение" }
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                color = colors.primary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
            )
        }
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            val pxPerTick = with(LocalDensity.current) { 48.dp.toPx() }
            val drag = rememberDraggableState { delta ->
                val old = position.roundToInt()
                position = (position - delta / pxPerTick).coerceIn(0f, last.toFloat())
                if (old != position.roundToInt()) view.selectionTick(frequent = true)
            }
            Box(
                Modifier.fillMaxWidth().height(32.dp).clipToBounds()
                    .semantics {
                        contentDescription = label
                        stateDescription = formatValue(ticks[index])
                        progressBarRangeInfo = ProgressBarRangeInfo(index.toFloat(), 0f..last.toFloat(), (last - 1).coerceAtLeast(0))
                        if (!enabled) disabled()
                        else {
                            setProgress { requested ->
                                commit(ticks[requested.roundToInt().coerceIn(0, last)])
                                true
                            }
                            customActions = listOf(CustomAccessibilityAction("Сбросить значение") {
                                commit(defaultValue)
                                true
                            })
                        }
                    }
                    .onKeyEvent { event ->
                        if (!enabled || event.type != KeyEventType.KeyDown) return@onKeyEvent false
                        val next = when (event.key) {
                            Key.DirectionLeft -> ticks[(current - 1).coerceAtLeast(0)]
                            Key.DirectionRight -> ticks[(current + 1).coerceAtMost(last)]
                            else -> return@onKeyEvent false
                        }
                        commit(next)
                        true
                    }
                    .focusable(enabled)
                    .draggable(
                        state = drag, orientation = Orientation.Horizontal, enabled = enabled,
                        onDragStarted = { position = current.toFloat(); dragging = true },
                        onDragStopped = {
                            dragging = false
                            commitLatest(ticks[position.roundToInt()])
                        },
                    )
                    .pointerInput(ticks, enabled, pxPerTick) {
                        if (enabled) detectTapGestures(
                            onTap = { point ->
                                val offset = ((point.x - size.width / 2f) / pxPerTick).roundToInt()
                                val target = ticks[(ticks.indexOf(selectedTick) + offset).coerceIn(0, last)]
                                if (target != selectedTick) view.selectionTick()
                                commitLatest(target)
                            },
                            onDoubleTap = {
                                view.selectionTick()
                                commitLatest(defaultValue)
                            },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                for (tick in ticks.indices) {
                    val selected = tick == index
                    Column(
                        Modifier.align(Alignment.BottomCenter).offset {
                            val displayPosition = if (dragging) position else current.toFloat()
                            val x = ((tick - displayPosition) * pxPerTick).roundToInt()
                            IntOffset(x, 0)
                        }.width(48.dp)
                            .clearAndSetSemantics { },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Box(Modifier.size(2.dp, if (selected) 16.dp else 11.dp).background(
                            if (selected && enabled) colors.primary else colors.outline.copy(alpha = 0.45f),
                            RoundedCornerShape(2.dp),
                        ))
                        Text(formatValue(ticks[tick]), color = colors.onSurfaceVariant, fontSize = 10.sp, lineHeight = 12.sp,
                            fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                }
                Box(Modifier.align(Alignment.CenterStart).size(38.dp, 32.dp)
                    .background(Brush.horizontalGradient(listOf(trackColor, Color.Transparent))))
                Box(Modifier.align(Alignment.CenterEnd).size(38.dp, 32.dp)
                    .background(Brush.horizontalGradient(listOf(Color.Transparent, trackColor))))
                Box(Modifier.align(Alignment.TopCenter).size(2.5.dp, 16.dp)
                    .background(if (enabled) colors.primary else colors.outline, RoundedCornerShape(2.dp)))
            }
        }
    }
    if (manualOpen) {
        val parsed = manualText.toIntOrNull()
        val validValue = parsed?.takeIf { manualRange == null || it in manualRange }
        HrayAlertDialog(
            onDismissRequest = { manualOpen = false },
            title = { Text("Точное значение", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        label,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = manualText,
                        onValueChange = { text ->
                            if (text.length <= 9 && text.matches(Regex("-?\\d*"))) manualText = text
                        },
                        singleLine = true,
                        isError = manualText.isNotEmpty() && validValue == null,
                        shape = RoundedCornerShape(12.dp),
                    )
                    if (validValue == null) {
                        Text(
                            if (manualRange == null) "Введите целое число"
                            else "Введите целое число от ${manualRange.first} до ${manualRange.last}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = validValue != null,
                    onClick = {
                        val number = validValue ?: return@TextButton
                        if (number !in ticks) extras = (extras + number).distinct()
                        manualValue = number
                        view.selectionTick()
                        onValueChange(number)
                        manualOpen = false
                    },
                ) { Text("Добавить") }
            },
            dismissButton = {
                TextButton(onClick = { manualOpen = false }) { Text("Отмена") }
            },
            containerColor = colors.surfaceContainerLow,
        )
    }
}
