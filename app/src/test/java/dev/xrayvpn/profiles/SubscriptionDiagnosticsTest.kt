package dev.xrayvpn.profiles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SubscriptionDiagnosticsTest {
    @Test
    fun emitsOnlyAllowlistedRequestNamesAndResponseIndicatorPresence() {
        val origin = SubscriptionFetcher.httpsTarget("https://example.test/sub?token=example-secret")
        val names = SubscriptionFetcher.deviceHeaders(
            origin, origin, "private-device-id", HwidMetadata("private-os", "private-model"),
        ).keys
        val attempt = SubscriptionDiagnostics.Attempt()
        attempt.requestStarted(hasDeviceHeaders = true)
        attempt.responseReceived(403, names + "private-custom-header", setOf(null, "X-HWID-Private-Server-Header"))
        assertEquals(
            "HTTP status: 403; cross-origin redirect: no; device headers sent: x-hwid, x-device-os, x-ver-os, " +
                "x-device-model; server HWID indicator: present; result: DeviceIdRequired",
            attempt.summary(FetchProblem.DeviceIdRequired),
        )
    }

    @Test
    fun reportsOnlyFinalHopHeadersAndKeepsCrossOriginFlag() {
        val attempt = SubscriptionDiagnostics.Attempt()
        attempt.requestStarted(hasDeviceHeaders = true)
        attempt.responseReceived(302, setOf("x-hwid"), setOf("x-hwid-active"))
        attempt.crossOriginRedirect()
        attempt.requestStarted(hasDeviceHeaders = false)
        attempt.responseReceived(200, emptySet(), setOf("x-not-hwid"))
        assertEquals(
            "HTTP status: 200; cross-origin redirect: yes; device headers sent: none; " +
                "server HWID indicator: absent; result: Success",
            attempt.summary(null),
        )
    }

    @Test
    fun doesNotClaimHeadersWereSentWithoutAResponse() {
        val attempt = SubscriptionDiagnostics.Attempt()
        attempt.requestStarted(hasDeviceHeaders = true)
        attempt.responseReceived(302, setOf("x-hwid"), setOf("x-hwid-active"))
        attempt.crossOriginRedirect()
        attempt.requestStarted(hasDeviceHeaders = true)
        attempt.responseReceived(-1, emptySet(), emptySet())
        assertEquals(
            "HTTP status: none; cross-origin redirect: yes; device headers sent: unknown; " +
                "server HWID indicator: unknown; result: Timeout",
            attempt.summary(FetchProblem.Timeout),
        )
    }

    @Test
    fun fetchEntryPointPublishesSanitizedFailureWithoutARequest() {
        assertThrows(FetchFailure::class.java) {
            SubscriptionFetcher.fetch(
                "http://192.0.2.1/sub?token=private-token", "private-device-id", HwidMetadata("15", "private-model"),
            )
        }
        assertEquals(
            "HTTP status: none; cross-origin redirect: no; device headers sent: none; " +
                "server HWID indicator: unknown; result: Url",
            SubscriptionDiagnostics.latest.value,
        )
    }

    @Test
    fun overlappingFetchesKeepIndependentDataAndPublishOnCompletion() {
        SubscriptionDiagnostics.capture { outgoing ->
            outgoing.requestStarted(hasDeviceHeaders = true)
            outgoing.responseReceived(200, setOf("x-hwid"), emptySet())
            SubscriptionDiagnostics.capture { other ->
                other.crossOriginRedirect()
                other.requestStarted(hasDeviceHeaders = false)
                other.responseReceived(204, emptySet(), setOf("x-hwid-active"))
            }
            assertEquals(
                "HTTP status: 204; cross-origin redirect: yes; device headers sent: none; " +
                    "server HWID indicator: present; result: Success",
                SubscriptionDiagnostics.latest.value,
            )
        }
        assertEquals(
            "HTTP status: 200; cross-origin redirect: no; device headers sent: x-hwid; " +
                "server HWID indicator: absent; result: Success",
            SubscriptionDiagnostics.latest.value,
        )
    }
}
