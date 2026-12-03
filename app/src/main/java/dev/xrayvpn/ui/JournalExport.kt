package dev.xrayvpn.ui

import dev.xrayvpn.vpn.TunnelJournalEvent
import dev.xrayvpn.vpn.TunnelJournalState
import dev.xrayvpn.vpn.exportLine
import java.io.OutputStream

/**
 * The one-tap bug report is limited to the typed event allowlist. A legacy
 * PreviousProcess entry carries an archived free-form line, so its payload is
 * replaced with a fixed marker instead of being written to the report.
 */
internal fun redactedJournalEventLine(event: TunnelJournalEvent): String = when (event) {
    is TunnelJournalEvent.PreviousProcess -> "previous_process.record_redacted"
    else -> event.exportLine()
}

/**
 * Writes the always-redacted report: structured events only, no raw Xray logs,
 * addresses, domains, subscription bodies, arbitrary UI strings or configuration.
 */
internal fun writeRedactedJournalReport(output: OutputStream, journal: TunnelJournalState) {
    val text = buildString {
        appendLine("Hray tunnel journal (redacted)")
        appendLine("format=structured_events_v1")
        appendLine("time=monotonic_ms_from_process_start")
        appendLine("note=underlay entries describe Android-available networks, not the route used by the tunnel")
        appendLine(
            "privacy=typed events only; no raw Xray logs, addresses, hostnames, URLs, " +
                "subscription data or configuration",
        )
        appendLine("capturing=${journal.capturing}")
        appendLine("entries=${journal.entries.size}")
        if (journal.entries.isEmpty()) appendLine("# no structured events")
        for (entry in journal.entries) {
            append('+').append(entry.elapsedMillis).append(" ms\t")
            append(redactedJournalEventLine(entry.event))
            appendLine()
        }
        appendLine("end=structured_events")
    }
    output.write(text.toByteArray(Charsets.UTF_8))
    output.flush()
}
