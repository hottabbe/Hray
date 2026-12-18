package dev.xrayvpn.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.xrayvpn.HomeModel
import dev.xrayvpn.profiles.VlessProfile

@Composable
internal fun ServerSettingsScreen(model: HomeModel, profile: VlessProfile, onClose: () -> Unit) {
    val current = remember(profile.id) {
        model.trafficSettings.copy(advanced = model.advancedFor(profile.id))
    }
    TrafficSettingsScreen(
        current = current,
        save = { model.saveServerAdvanced(profile.id, it.advanced) },
        mode = TrafficSettingsMode.SERVER,
        header = {
            GlassSurface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(profile.name, style = MaterialTheme.typography.titleMedium)
                    Text(profile.summary(), style = MaterialTheme.typography.bodySmall)
                    Text("Эти настройки применяются только к этому серверу.", style = MaterialTheme.typography.bodySmall)
                    if (profile.chimeraSettings != null || profile.xhttpSettings?.relayBearerToken.isNullOrEmpty() == false) {
                        Text(
                            "Режим Chimera, версии TLS и обход 16 КБ задаются профилем подписки.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        },
    )
}
