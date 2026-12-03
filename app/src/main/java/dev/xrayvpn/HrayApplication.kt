package dev.xrayvpn

import android.app.Application
import dev.xrayvpn.vpn.TunnelJournal
import dev.xrayvpn.vpn.NativeXrayJournal
import dev.xrayvpn.vpn.TraceLogger
import dev.xrayvpn.update.UpdateManager
import dev.xrayvpn.vpn.monitorTraceSystem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class HrayApplication : Application() {
    private val traceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        TraceLogger.initialize(this)
        TunnelJournal.initialize(this)
        NativeXrayJournal.initialize(this)
        traceScope.monitorTraceSystem(this)
        UpdateManager.ensureScheduled(this)
    }
}
