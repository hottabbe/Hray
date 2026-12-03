package dev.xrayvpn.profiles

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object SubscriptionDiagnostics {
    private val lastCompleted = MutableStateFlow<String?>(null)

    /** Process-local summary of the last fetch to finish; no request or response values. */
    val latest: StateFlow<String?> = lastCompleted.asStateFlow()

    internal fun <T> capture(fetch: (Attempt) -> T): T {
        val attempt = Attempt()
        return try {
            fetch(attempt).also { lastCompleted.value = attempt.summary(null) }
        } catch (failure: FetchFailure) {
            lastCompleted.value = attempt.summary(failure.problem)
            throw failure
        }
    }

    // Each blocking fetch owns its accumulator, including all of its redirect hops.
    internal class Attempt {
        private var httpStatus: Int? = null
        private var crossedOrigin = false
        private var deviceHeaders: List<String>? = emptyList()
        private var hwidIndicator: Boolean? = null

        fun requestStarted(hasDeviceHeaders: Boolean) {
            httpStatus = null
            // A failed connection does not tell us whether the request went out.
            deviceHeaders = if (hasDeviceHeaders) null else emptyList()
            hwidIndicator = null
        }

        fun responseReceived(status: Int, requestNames: Set<String>, responseNames: Set<String?>) {
            if (status !in 100..599) return
            httpStatus = status
            deviceHeaders = allowedDeviceHeaders.filter { it in requestNames }
            hwidIndicator = responseNames.any {
                it != null && (it.equals("x-hwid", ignoreCase = true) || it.startsWith("x-hwid-", ignoreCase = true))
            }
        }

        fun crossOriginRedirect() {
            crossedOrigin = true
        }

        fun summary(problem: FetchProblem?): String {
            val sent = deviceHeaders?.joinToString(", ")?.ifEmpty { "none" } ?: "unknown"
            val indicator = when (hwidIndicator) {
                true -> "present"
                false -> "absent"
                null -> "unknown"
            }
            return "HTTP status: ${httpStatus ?: "none"}; cross-origin redirect: ${if (crossedOrigin) "yes" else "no"}; " +
                "device headers sent: $sent; server HWID indicator: $indicator; " +
                "result: ${problem?.name ?: "Success"}"
        }
    }

    private val allowedDeviceHeaders = listOf("x-hwid", "x-device-os", "x-ver-os", "x-device-model")
}
