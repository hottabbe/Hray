package dev.xrayvpn.vpn

import android.os.Trace

internal inline fun <T> TraceLogger.measure(layer: TraceLayer, name: String, block: () -> T): T {
    val span = begin(layer, name) ?: return block()
    var outcome = "interrupted"
    // These synchronous spans stay on one thread. Queue spans are recorded separately.
    Trace.beginSection("Hray/${layer.name}/$name")
    try {
        return block().also { outcome = "ok" }
    } finally {
        try {
            Trace.endSection()
        } finally {
            end(span, outcome)
        }
    }
}
