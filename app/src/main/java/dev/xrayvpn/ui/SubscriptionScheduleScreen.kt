package dev.xrayvpn.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.xrayvpn.storage.SubscriptionSchedule
import dev.xrayvpn.storage.SubscriptionScheduleSettings

@Composable
internal fun SubscriptionScheduleScreen(current: SubscriptionScheduleSettings, save: (SubscriptionScheduleSettings) -> Unit) {
    val enabled = current.enabled
    var minutes by rememberSaveable { mutableStateOf(current.intervalMinutes.toString()) }
    val interval = minutes.toIntOrNull()?.takeIf {
        it in SubscriptionSchedule.MIN_INTERVAL_MINUTES..SubscriptionSchedule.MAX_INTERVAL_MINUTES
    }
    Column(
        Modifier.widthIn(max = 680.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Обновлять подписки автоматически", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            GlassToggle(enabled, { next ->
                if (interval == null) minutes = current.intervalMinutes.toString()
                save(current.copy(enabled = next, intervalMinutes = interval ?: current.intervalMinutes))
            })
        }
        OutlinedTextField(
            minutes, { value ->
                minutes = value.filter { it in '0'..'9' }.take(5)
                val next = minutes.toIntOrNull()
                if (next != null && next != current.intervalMinutes &&
                    next in SubscriptionSchedule.MIN_INTERVAL_MINUTES..SubscriptionSchedule.MAX_INTERVAL_MINUTES
                ) save(current.copy(intervalMinutes = next))
            },
            modifier = Modifier.fillMaxWidth(), enabled = enabled, singleLine = true,
            label = { Text("Интервал, минуты") },
            supportingText = { Text("От 15 минут до 7 дней. 1440 минут — 24 часа.") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            isError = enabled && interval == null,
        )
        Text("Android запускает задачу при наличии сети. Экономия батареи может отложить запрос. Локальные конфигурации не обновляются.")
    }
}
