package dev.xrayvpn.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import dev.xrayvpn.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Lets in-sheet controls use Material's bottom-edge exit before removing or replacing the sheet. */
@OptIn(ExperimentalMaterial3Api::class)
internal class SheetExit(private val state: SheetState, private val scope: CoroutineScope) {
    var pending by mutableStateOf(false)
        private set

    fun then(onHidden: () -> Unit) {
        if (pending) return
        pending = true
        scope.launch {
            try {
                state.hide()
                if (!state.isVisible) onHidden()
            } finally {
                pending = false
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberSheetExit(state: SheetState): SheetExit {
    val scope = rememberCoroutineScope()
    return remember(state, scope) { SheetExit(state, scope) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ActionSheet(
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.(SheetExit) -> Unit,
) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val exit = rememberSheetExit(state)
    ModalBottomSheet(
        onDismissRequest = { if (!exit.pending) onDismiss() },
        sheetState = state,
        sheetGesturesEnabled = !exit.pending,
        properties = ModalBottomSheetProperties(
            shouldDismissOnBackPress = !exit.pending, shouldDismissOnClickOutside = !exit.pending,
        ),
        dragHandle = null,
        containerColor = MaterialTheme.colorScheme.surface,
        scrimColor = sheetScrim(),
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
    ) { content(exit) }
}

/** Keeps Material's focus, semantics, IME handling, and secure-window policy. */
@Composable
internal fun HrayAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    containerColor: Color = AlertDialogDefaults.containerColor,
    properties: DialogProperties = DialogProperties(),
) {
    val enabled = LocalMotionPolicy.current.animatorsEnabled
    val enter = remember { Animatable(if (enabled) 0f else 1f) }
    LaunchedEffect(enabled) {
        if (enabled) enter.animateTo(1f, HrayMotion.enter()) else enter.snapTo(1f)
    }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            val window = (LocalView.current.parent as? DialogWindowProvider)?.window
            DisposableEffect(window, enabled) {
                window?.setWindowAnimations(if (enabled) R.style.HrayDialogMotion else R.style.HrayDialogStatic)
                onDispose { }
            }
            confirmButton()
        },
        modifier = modifier.graphicsLayer {
            val progress = enter.value
            alpha = progress
            scaleX = 0.96f + 0.04f * progress
            scaleY = scaleX
            translationY = 10.dp.toPx() * (1f - progress)
        },
        dismissButton = dismissButton,
        title = title,
        text = text,
        containerColor = containerColor,
        properties = properties,
    )
}
