package dev.xrayvpn.ui

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.xrayvpn.storage.readTransferText
import dev.xrayvpn.storage.shareExport
import dev.xrayvpn.vpn.AppListTransfer
import dev.xrayvpn.vpn.AppRoutingSettings
import dev.xrayvpn.vpn.ConnectionTuning
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class ListImportControl(
    val reading: Boolean,
    val message: String?,
    val failed: Boolean,
    val open: () -> Unit,
)

@Composable
internal fun <T : Any> rememberListImport(
    parse: (String) -> T,
    apply: (T) -> String,
): ListImportControl {
    val resolver = LocalContext.current.contentResolver
    val currentApply by rememberUpdatedState(apply)
    var pendingUri by rememberSaveable { mutableStateOf<String?>(null) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var failed by rememberSaveable { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            message = null
            pendingUri = uri.toString()
        }
    }
    LaunchedEffect(pendingUri) {
        val uri = pendingUri?.let(Uri::parse) ?: return@LaunchedEffect
        val imported = attemptFileOperation {
            parse(checkNotNull(resolver.openInputStream(uri)).use(::readTransferText))
        }
        failed = imported == null
        message = if (imported == null) "Не удалось прочитать файл. Проверь его формат."
        else currentApply(imported)
        pendingUri = null
    }
    return ListImportControl(pendingUri != null, message, failed) { picker.launch(arrayOf("*/*")) }
}

@Composable
internal fun ListTransferActions(importControl: ListImportControl, onExport: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SheetButton("Импорт", !importControl.reading, modifier = Modifier.weight(1f), onClick = importControl.open)
            SheetButton("Экспорт", !importControl.reading, modifier = Modifier.weight(1f), onClick = onExport)
        }
        val message = if (importControl.reading) "Импортируем…" else importControl.message
        message?.let {
            Text(
                it,
                Modifier.padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodySmall,
                color = if (importControl.failed && !importControl.reading) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

internal data class ExportDocument(val name: String, val mime: String, val encode: () -> String)

@Composable
internal fun AppListExportSheet(routing: AppRoutingSettings, tuning: ConnectionTuning, onDismiss: () -> Unit) {
    val hasSelected = routing.packages.isNotEmpty()
    val hasAny = AppListTransfer.packagesForExport(routing, tuning).isNotEmpty()
    var withSettings by rememberSaveable { mutableStateOf(!hasSelected && hasAny) }
    val document = when {
        withSettings && hasAny -> ExportDocument("Hray-apps.json", "application/json") {
            AppListTransfer.export(routing, tuning, withSettings = true)
        }
        !withSettings && hasSelected -> ExportDocument("Hray-packages.txt", "text/plain") {
            AppListTransfer.export(routing, tuning, withSettings = false)
        }
        else -> null
    }
    ListExportSheet("Экспорт приложений", document, onDismiss) {
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ExportOption(
                "Только список пакетов", "TXT · один выбранный пакет на строку",
                selected = !withSettings && hasSelected, enabled = hasSelected,
            ) { withSettings = false }
            ExportOption(
                "Пакет + настройки к нему", "JSON · выбранные пакеты и индивидуальные настройки",
                selected = withSettings && hasAny, enabled = hasAny,
            ) { withSettings = true }
        }
        if (!hasAny) TransferStatus("Выбери приложения или задай индивидуальные настройки.")
        else if (withSettings) TransferStatus("Серверы сохраняются как ссылки на уже добавленные узлы.")
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ListExportSheet(
    title: String,
    document: ExportDocument?,
    onDismiss: () -> Unit,
    options: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    var writing by remember { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var failed by rememberSaveable { mutableStateOf(false) }

    fun save(uri: Uri?) {
        if (uri == null || document == null) return
        writing = true
        scope.launch {
            val saved = attemptFileOperation {
                val data = document.encode()
                checkNotNull(resolver.openOutputStream(uri, "wt")).bufferedWriter(Charsets.UTF_8).use {
                    it.write(data)
                }
            }
            writing = false
            failed = saved == null
            message = if (failed) "Не удалось сохранить файл." else "Файл сохранён."
        }
    }
    val createText = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain"), onResult = ::save)
    val createJson = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json"), onResult = ::save)

    ModalBottomSheet(
        onDismissRequest = { if (!writing) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetGesturesEnabled = !writing,
        properties = ModalBottomSheetProperties(
            shouldDismissOnBackPress = !writing, shouldDismissOnClickOutside = !writing,
        ),
        dragHandle = null,
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        scrimColor = sheetScrim(),
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SheetHandle()
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            options()
            if (document != null) {
                SheetButton("Сохранить локально", !writing, accent = true) {
                    message = null
                    if (document.mime == "application/json") createJson.launch(document.name)
                    else createText.launch(document.name)
                }
                SheetButton("Поделиться", !writing) {
                    message = null
                    writing = true
                    scope.launch {
                        val chooser = attemptFileOperation {
                            shareExport(context, document.name, document.mime, document.encode())
                        }
                        writing = false
                        failed = chooser == null || try {
                            context.startActivity(chooser)
                            false
                        } catch (_: ActivityNotFoundException) {
                            true
                        }
                        if (failed) message = "Не удалось поделиться файлом."
                    }
                }
            }
            message?.let { TransferStatus(it, failed) }
        }
    }
}

@Composable
private fun ExportOption(title: String, detail: String, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape)
            .background(if (selected) colors.primaryContainer else colors.surfaceContainerHigh)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (enabled) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.6f),
            )
            TransferStatus(detail)
        }
        if (selected) Icon(Icons.Default.Check, contentDescription = null, tint = colors.primary)
    }
}

@Composable
internal fun TransferStatus(text: String, failed: Boolean = false) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private suspend fun <T> attemptFileOperation(operation: () -> T): T? = withContext(Dispatchers.IO) {
    try {
        operation()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
