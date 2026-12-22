package dev.xrayvpn.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.xrayvpn.HomeModel

@Composable
internal fun ServerSettingsScreen(model: HomeModel, groupId: String?, profileId: String?, onClose: () -> Unit) {
    val group = model.groups.firstOrNull { it.source.id == groupId }
    val profile = profileId?.let { id -> group?.profiles?.firstOrNull { it.id == id } }
    if (group == null || (profileId != null && profile == null)) {
        if (!model.busy) LaunchedEffect(groupId, profileId) { onClose() }
        return
    }
    val id = group.source.id
    val title = group.displayTitle(model.groups.indexOf(group) + 1)
    val breaker = profileId != null && model.autoBreakerFor(profileId)
    val target = remember(group, profileId, model.userRules, breaker) {
        ConnectionSettingsTarget(group.profiles, profile, model.userRules, breaker)
    }
    key(id, profileId) {
        val settings = remember(group, model.trafficSettings) {
            model.connectionSettings(id, profile)
        }
        TrafficSettingsScreen(
            current = settings.current,
            save = { model.saveConnectionSettings(id, profileId, settings.parent, it) },
            target = target,
            defaults = settings.parent,
            header = {
                GlassSurface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(profile?.displayName ?: title, style = MaterialTheme.typography.titleMedium)
                        if (profile != null) Text(profile.summary(), style = MaterialTheme.typography.bodySmall)
                        Text(
                            if (profile == null) "Общие настройки для всех серверов этой подписки. Индивидуальные настройки серверов имеют приоритет."
                            else "Только для этого сервера. Сброс вернёт настройки подписки «$title».",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
        )
    }
}
