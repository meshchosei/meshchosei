package com.meshcore.repeater.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.meshcore.repeater.MainActivity
import com.meshcore.repeater.R
import com.meshcore.repeater.i18n.tr
import com.meshcore.repeater.mcp.McpBridge
import com.meshcore.repeater.mcp.McpBridgeRules
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.net.NetworkInterface

/**
 * Foreground-Service der MCP-KI-Brücke (Android v2.0): Hält den HTTP-MCP-Server im Hintergrund am Leben (sonst beendet
 * Android den Prozess, sobald die App nicht mehr sichtbar ist) und zeigt eine dauerhafte Benachrichtigung mit URL.
 * Wartet eine Bestätigung für ein schreibendes Werkzeug, weist die Benachrichtigung darauf hin und öffnet die App.
 *
 * Typ `connectedDevice`: Der Dienst vermittelt den Zugriff auf das gekoppelte LoRa-Gerät (BLE/USB).
 */
class McpBridgeService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { shutdown(); return START_NOT_STICKY }
        ensureChannel()
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(null),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0)
        val core = McpBridge.core
        val port = intent?.getIntExtra(EXTRA_PORT, McpBridgeRules.DEFAULT_PORT) ?: McpBridgeRules.DEFAULT_PORT
        if (!core.status.value.running && !core.start(port)) { shutdown(); return START_NOT_STICKY }
        scope.coroutineContext[kotlinx.coroutines.Job]?.children?.forEach { it.cancel() }
        scope.launch {
            combine(core.status, core.broker.pending) { st, p -> st.running to p.firstOrNull()?.request?.summary }
                .distinctUntilChanged()
                .collect { (running, pendingSummary) ->
                    if (!running) { shutdown(); return@collect }
                    getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification(pendingSummary))
                }
        }
        // Prozess-Neustart durch Android nicht wiederholen: ohne laufende App gäbe es kein Gerät
        return START_NOT_STICKY
    }

    private fun shutdown() {
        McpBridge.core.stop()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { scope.cancel(); McpBridge.core.stop(); super.onDestroy() }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, tr("MCP-KI-Brücke"), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        if (nm.getNotificationChannel(CHANNEL_CONFIRM_ID) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL_CONFIRM_ID, tr("MCP-Bestätigungen"), NotificationManager.IMPORTANCE_HIGH))
    }

    private fun buildNotification(pendingSummary: String?): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, McpBridgeService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val st = McpBridge.core.status.value
        val url = McpBridgeRules.url(lanAddress(), st.port)
        val b = NotificationCompat.Builder(this, if (pendingSummary != null) CHANNEL_CONFIRM_ID else CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .setOnlyAlertOnce(pendingSummary == null)
            .setContentIntent(open)
            .addAction(0, tr("Beenden"), stop)
        if (pendingSummary != null) {
            b.setContentTitle(tr("MCP: Bestätigung nötig")).setContentText(pendingSummary)
                .setStyle(NotificationCompat.BigTextStyle().bigText(pendingSummary))
                .setPriority(NotificationCompat.PRIORITY_HIGH).setCategory(NotificationCompat.CATEGORY_CALL)
        } else {
            b.setContentTitle(tr("MCP-KI-Brücke aktiv")).setContentText(url).setPriority(NotificationCompat.PRIORITY_LOW)
        }
        return b.build()
    }

    companion object {
        const val ACTION_START = "com.meshcore.repeater.MCP_START"
        const val ACTION_STOP = "com.meshcore.repeater.MCP_STOP"
        const val EXTRA_PORT = "port"
        private const val CHANNEL_ID = "mcp_bridge"
        private const val CHANNEL_CONFIRM_ID = "mcp_confirm"
        private const val NOTIFICATION_ID = 4791

        fun start(context: Context, port: Int = McpBridgeRules.DEFAULT_PORT) {
            ContextCompat.startForegroundService(context, Intent(context, McpBridgeService::class.java).setAction(ACTION_START).putExtra(EXTRA_PORT, port))
        }

        /**
         * Server sofort schließen; der laufende Dienst bemerkt das (status.running = false) und beendet sich samt
         * Benachrichtigung selbst. Der Stopp-Intent ist nur die Absicherung (aus dem Hintergrund evtl. nicht zustellbar).
         */
        fun stop(context: Context) {
            McpBridge.core.stop()
            try { context.startService(Intent(context, McpBridgeService::class.java).setAction(ACTION_STOP)) } catch (_: Exception) {}
        }

        /** Lokale WLAN-Adresse des Smartphones (null = kein WLAN/Hotspot). */
        fun lanAddress(): String? = try {
            McpBridgeRules.pickLanAddress(NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { it.isUp }.flatMap { ni -> ni.inetAddresses.toList().map { ni.name to it } })
        } catch (_: Exception) { null }
    }
}
