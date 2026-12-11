package dev.xrayvpn.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import dev.xrayvpn.MainActivity
import dev.xrayvpn.R
import dev.xrayvpn.storage.NotificationSettings
import dev.xrayvpn.storage.NotificationSettingsStore

internal fun vpnNotificationDetails(
    settings: NotificationSettings,
    serverName: String?,
    mode: AppRoutingMode,
    telemetry: TunnelTelemetry,
): String? = buildList {
    if (settings.showServerName) add(notificationServerName(serverName))
    if (settings.showRoutingMode) {
        add(if (mode == AppRoutingMode.ALL) "весь трафик" else "выбранные приложения")
    }
    if (settings.ping) add("${telemetry.pingMillis ?: "—"} мс")
    if (settings.speed) telemetry.speed?.let { add(it) }
}.joinToString(" · ").takeIf { it.isNotEmpty() }

private fun notificationServerName(serverName: String?): String =
    serverName?.takeIf { it.isNotBlank() } ?: "Сервер не выбран"

internal object StatusNotification {
    const val CHANNEL = "hray_status"
    const val ID = 2
    const val EXTRA_CONNECT = "dev.xrayvpn.CONNECT"

    fun post(context: Context, connected: Boolean, serverName: String?) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Hray · статус", NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(
            context, 10, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = Notification.Builder(context, CHANNEL)
            .setContentTitle(if (connected) "Hray · подключено" else "Hray · не подключено")
            .setSmallIcon(R.drawable.ic_hray_vpn_status)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
        if (NotificationSettingsStore(context).read().showServerName) {
            builder.setContentText(notificationServerName(serverName))
        }
        if (connected) {
            val stop = PendingIntent.getService(
                context, 11,
                Intent(context, TunnelService::class.java).setAction(TunnelService.ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(Notification.Action.Builder(null, "Отключить", stop).build())
        } else {
            val connect = PendingIntent.getActivity(
                context, 12,
                Intent(context, MainActivity::class.java).putExtra(EXTRA_CONNECT, true),
                PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(Notification.Action.Builder(null, "Подключить", connect).build())
        }
        manager.notify(ID, builder.build())
    }

    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(ID)
    }
}
