package dev.xrayvpn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.xrayvpn.HomeModel
import dev.xrayvpn.update.ByeDpiInstaller
import dev.xrayvpn.update.InstallResult
import dev.xrayvpn.vpn.ByeDpiApp
import dev.xrayvpn.vpn.ByeDpiEndpoint
import dev.xrayvpn.vpn.ByeDpiSettings
import dev.xrayvpn.vpn.TunnelStatus
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Local SOCKS5 hop in front of the tunnel. The proxy itself is a separate app:
 * Hray only routes its outer sockets through it and never starts it silently.
 */
@Composable
internal fun ByeDpiSettingsCard(model: HomeModel, tunnelStatus: TunnelStatus, onReconnect: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    var settings by remember { mutableStateOf(model.byeDpiSettings) }
    var installed by remember { mutableStateOf(ByeDpiApp.installed(context)) }
    var proxyChecking by remember { mutableStateOf(false) }
    var proxyReady by remember { mutableStateOf<Boolean?>(null) }
    var showAddress by rememberSaveable { mutableStateOf(false) }
    var showGuide by rememberSaveable { mutableStateOf(false) }
    var showInstall by rememberSaveable { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Int?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var pendingApk by remember { mutableStateOf<File?>(null) }
    var awaitingInstall by rememberSaveable { mutableStateOf(false) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    val endpoint = remember(settings.host, settings.port) {
        runCatching { ByeDpiEndpoint(settings.host, settings.port) }.getOrNull()
    }

    fun persist(next: ByeDpiSettings) {
        settings = next
        model.saveByeDpi(next)
    }

    fun tunnelActive() = tunnelStatus == TunnelStatus.Active || tunnelStatus == TunnelStatus.Blocked

    suspend fun refreshProxy() {
        val probe = runCatching { ByeDpiEndpoint(settings.host, settings.port) }.getOrNull()
        proxyReady = probe != null && probe.isReady()
    }

    fun startInstall() {
        if (downloadJob != null) return
        error = null
        downloadJob = scope.launch {
            progress = 0
            try {
                val release = ByeDpiInstaller.latestRelease()
                val file = ByeDpiInstaller.download(context, release) { progress = it }
                progress = null
                when (ByeDpiInstaller.install(context, file)) {
                    InstallResult.PERMISSION_REQUIRED -> pendingApk = file
                    InstallResult.STARTED -> awaitingInstall = true
                    else -> error = "Не удалось открыть установщик."
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                error = failure.message ?: "Не удалось скачать ByeByeDPI."
            } finally {
                progress = null
                downloadJob = null
            }
        }
    }

    LaunchedEffect(endpoint, installed) {
        if (installed && endpoint != null) {
            proxyChecking = true
            proxyReady = endpoint.isReady()
            proxyChecking = false
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                installed = ByeDpiApp.installed(context)
                val file = pendingApk
                if (file != null && context.packageManager.canRequestPackageInstalls()) {
                    pendingApk = null
                    ByeDpiInstaller.install(context, file)
                }
                if (awaitingInstall && installed) {
                    awaitingInstall = false
                    showGuide = true
                }
                val probe = runCatching { ByeDpiEndpoint(settings.host, settings.port) }.getOrNull()
                if (probe != null) scope.launch { proxyReady = probe.isReady() }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val statusColor = when {
        !installed -> MaterialTheme.colorScheme.error
        settings.enabled && proxyReady == true -> MaterialTheme.colorScheme.primary
        settings.enabled && !proxyChecking -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val status = when {
        !installed -> "ByeByeDPI не установлен"
        proxyChecking -> "Проверяем локальный прокси…"
        settings.enabled && proxyReady == true -> "Прокси активен · ${endpoint?.display}"
        settings.enabled -> "Прокси не отвечает · включите его в ByeByeDPI"
        else -> "Выключено · ${endpoint?.display.orEmpty()}"
    }

    SettingsCard("Обход DPI (ByeByeDPI)") {
        SettingsRowText(
            "Локальный SOCKS5-прокси",
            "Через ByeByeDPI пойдёт весь трафик Hray: туннель, пинги узлов и обновление подписок.",
        )
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            androidx.compose.foundation.layout.Box(
                Modifier.size(8.dp).clip(CircleShape).background(statusColor),
            )
            Text(
                status,
                style = MaterialTheme.typography.bodySmall,
                color = statusColor,
            )
        }
        SettingsToggle(
            "Использовать ByeByeDPI",
            if (settings.enabled) "Выключение перезапустит текущий туннель"
            else "Включайте после запуска прокси в ByeByeDPI",
            settings.enabled,
        ) { enable ->
            error = null
            if (!enable) {
                persist(settings.copy(enabled = false))
                if (tunnelActive()) onReconnect()
                return@SettingsToggle
            }
            scope.launch {
                if (!ByeDpiApp.installed(context)) {
                    showInstall = true
                    return@launch
                }
                proxyChecking = true
                val ready = runCatching { ByeDpiEndpoint(settings.host, settings.port).isReady() }
                    .getOrDefault(false)
                proxyChecking = false
                proxyReady = ready
                if (ready) {
                    persist(settings.copy(enabled = true))
                    if (tunnelActive()) onReconnect()
                } else {
                    ByeDpiApp.showUnavailable(context)
                }
            }
        }
        SettingsLink(
            "Адрес прокси",
            endpoint?.display ?: "Некорректный адрес",
            onClick = { showAddress = true },
        )
        SettingsLink(
            if (installed) "Открыть ByeByeDPI" else "Установить ByeByeDPI",
            if (installed) "Настройте режим «Прокси» и подключение"
            else "Официальный APK с GitHub · без автоматического включения",
            onClick = { if (installed) ByeDpiApp.open(context) else showInstall = true },
        )
        SettingsLink(
            "Как включить прокси",
            "Режим «Прокси» → подбор стратегий → «Подключить»",
            onClick = { showGuide = true },
        )
        val currentProgress = progress
        if (currentProgress != null) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    if (currentProgress == 0) "Загрузка ByeByeDPI…" else "Загрузка ByeByeDPI… $currentProgress%",
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(onClick = { downloadJob?.cancel() }) { Text("Отмена") }
            }
        }
        error?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        Text(
            "Hray не запускает ByeByeDPI сам. Если прокси не отвечает, соединение не начнётся: " +
                "включите его в ByeByeDPI и повторите. Изменение адреса или режима перезапускает туннель.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    if (showInstall) {
        AlertDialog(
            onDismissRequest = { showInstall = false },
            title = { Text("Установить ByeByeDPI?") },
            text = {
                Text(
                    "Hray скачает APK для этого устройства из официального репозитория romanvht/ByeByeDPI " +
                        "и откроет системный установщик. Приложение не запустится без вашего участия.",
                )
            },
            dismissButton = { TextButton(onClick = { showInstall = false }) { Text("Отмена") } },
            confirmButton = {
                TextButton(onClick = {
                    showInstall = false
                    startInstall()
                }) { Text("Скачать") }
            },
        )
    }

    if (showGuide) {
        AlertDialog(
            onDismissRequest = { showGuide = false },
            title = { Text("Прокси в ByeByeDPI") },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("1. Откройте ByeByeDPI → «Настройки» и включите режим «Прокси».")
                    Text("2. Запустите «Подбор стратегий» и выберите рабочую; обычно подходит стратегия по умолчанию.")
                    Text("3. Нажмите «Подключить» и дождитесь уведомления о работе прокси.")
                    Text(
                        "После этого вернитесь в Hray: адрес по умолчанию 127.0.0.1:1080. " +
                            "Hray проверяет SOCKS5 перед каждым подключением и не запускает прокси за вас.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showGuide = false }) { Text("Закрыть") }
            },
            confirmButton = {
                TextButton(onClick = {
                    showGuide = false
                    if (installed) ByeDpiApp.open(context) else showInstall = true
                }) { Text(if (installed) "Открыть ByeByeDPI" else "Установить") }
            },
        )
    }

    if (showAddress) {
        ByeDpiAddressDialog(
            initial = settings,
            onDismiss = { showAddress = false },
            onSave = { host, port ->
                showAddress = false
                persist(settings.copy(host = host, port = port))
                if (settings.enabled && tunnelActive()) onReconnect()
            },
        )
    }
}

@Composable
private fun ByeDpiAddressDialog(
    initial: ByeDpiSettings,
    onDismiss: () -> Unit,
    onSave: (String, Int) -> Unit,
) {
    var host by remember { mutableStateOf(initial.host) }
    var port by remember { mutableStateOf(initial.port.toString()) }
    val candidate = runCatching { ByeDpiEndpoint(host.trim(), port.toIntOrNull() ?: 0) }.getOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("SOCKS5-прокси") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text("Адрес") },
                    singleLine = true,
                    supportingText = { Text("127.0.0.1 или localhost") },
                )
                OutlinedTextField(
                    value = port,
                    onValueChange = { port = it.filter(Char::isDigit).take(5) },
                    label = { Text("Порт") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
        confirmButton = {
            TextButton(
                enabled = candidate != null,
                onClick = { candidate?.let { onSave(it.host, it.port) } },
            ) { Text("Сохранить") }
        },
    )
}
