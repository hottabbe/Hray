package dev.xrayvpn.profiles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubscriptionRoutesTest {
    private val tags = setOf("proxy", "block")

    private fun parse(json: String): List<SubscriptionRoute>? =
        routing(json)?.rules

    private fun routing(json: String): SubscriptionRouting? =
        SubscriptionRoutes.parse(StrictSubscriptionJson.read(json) as StrictSubscriptionJson.Object, tags)

    private fun rule(fields: String): String = """{"rules":[{"outboundTag":"proxy",$fields}]}"""

    @Test
    fun missingRoutingAndEmptyScaffoldingHaveNoRoutes() {
        assertEquals(emptyList<SubscriptionRoute>(), SubscriptionRoutes.parse(null, tags)?.rules)
        for (json in listOf("{}", """{"domainStrategy":"","rules":[]}""", """{"domainStrategy":"AsIs","balancers":[]}""")) {
            assertEquals(json, emptyList<SubscriptionRoute>(), parse(json))
        }
    }

    @Test
    fun preservesCoreDomainStrategyAndPortableDomainAndProtocolMatchers() {
        val result = requireNotNull(routing("""
            {"domainStrategy":"IPIfNonMatch","domainMatcher":"hybrid","rules":[
              {"outboundTag":"block","protocol":["bittorrent"]},
              {"outboundTag":"proxy","domain":["tracker","keyword:static","regexp:\\.test${'$'}"]}
            ]}
        """.trimIndent()))
        assertEquals(RoutingDomainStrategy.IpIfNonMatch, result.domainStrategy)
        assertEquals(listOf("bittorrent"), result.rules.first().protocols)
        assertEquals(listOf("tracker", "keyword:static", "regexp:\\.test$"), result.rules.last().domains)
        assertEquals(RoutingDomainStrategy.IpOnDemand, routing("""{"domainStrategy":"IPOnDemand"}""")?.domainStrategy)
    }

    @Test
    fun preservesRuleOrderAndExtractsOnlyTypedMatchers() {
        val json = """
            {"domainStrategy":"AsIs","rules":[
                {"type":"field","outboundTag":"block","domain":["domain:Example.test","full:exact.test"],
                 "ip":["192.0.2.1","198.51.100.0/24","2001:db8::/32","::1","64:ff9b::192.0.2.1","::ffff:192.0.2.0/24"],
                 "port":"53,443,1024-65535","network":"TCP,udp"},
                {"outboundTag":"proxy","port":443},
                {"outboundTag":"proxy","network":["udp"]}
            ]}
        """.trimIndent()
        assertEquals(
            listOf(
                SubscriptionRoute(
                    "block",
                    listOf("domain:Example.test", "full:exact.test"),
                    listOf(
                        "192.0.2.1", "198.51.100.0/24", "2001:db8::/32", "::1",
                        "64:ff9b::192.0.2.1", "::ffff:192.0.2.0/24",
                    ),
                    "53,443,1024-65535",
                    "tcp,udp",
                ),
                SubscriptionRoute("proxy", emptyList(), emptyList(), "443", ""),
                SubscriptionRoute("proxy", emptyList(), emptyList(), "", "udp"),
            ),
            parse(json),
        )
    }

    @Test
    fun rejectsUnsupportedRoutingAndInvalidTargetsWithoutKeepingEarlierRules() {
        for (json in listOf(
            """{"domainStrategy":"unknown"}""",
            """{"domainStrategy":null}""",
            """{"balancers":[{"tag":"random"}]}""",
            """{"balancers":null}""",
            """{"script":""}""",
            """{"rules":null}""",
            """{"rules":[null]}""",
            """{"rules":[{"outboundTag":"proxy","port":53},{"outboundTag":"direct","port":53}]}""",
            """{"rules":[{"port":53}]}""",
            """{"rules":[{"outboundTag":"","port":53}]}""",
            rule(""""balancerTag":"alternate","port":53"""),
            rule(""""type":null,"port":53"""),
            rule(""""type":"other","port":53"""),
            rule(""""domain":[],"ip":[]"""),
            rule(""""source":["192.0.2.0/24"],"port":53"""),
            rule(""""protocol":["unknown"],"port":53"""),
            """{"domainMatcher":"unknown"}""",
            rule(""""webhook":{"url":"https://example.test"},"port":53"""),
        )) {
            assertNull(json, parse(json))
        }
    }

    @Test
    fun rejectsUnsafeOrMalformedMatchersEvenWithAValidMatcher() {
        for (fields in listOf(
            """"domain":null""",
            """"domain":"domain:example.test"""",
            """"domain":[1]""",
            """"domain":["https://example.test"]""",
            """"domain":["regexp:.*"]""",
            """"domain":["geosite:example"]""",
            """"domain":["ext:domains.dat:example"]""",
            """"domain":["domain:*.example.test"]""",
            """"domain":["full:example..test"]""",
            """"domain":["full:https://example.test"]""",
            """"ip":["geoip:private"]""",
            """"ip":["!192.0.2.1"]""",
            """"ip":["example.test"]""",
            """"ip":["192.0.2.1/33"]""",
            """"ip":["192.00.2.1"]""",
            """"ip":["192.0.2.256"]""",
            """"ip":["[::1]"]""",
            """"ip":["fe80::1%eth0"]""",
            """"ip":["2001:::1"]""",
            """"ip":["1::2::3"]""",
            """"ip":["1:2:3:4:5:6:7"]""",
            """"ip":["1:2:3:4:5:6:7::8"]""",
            """"ip":["::1/129"]""",
            """"ip":["::1/"]""",
            """"ip":["::ffff:c000:0201/128"]""",
            """"port":"env:PORT"""",
            """"port":"4000-3000"""",
            """"port":"80,"""",
            """"port":"0443"""",
            """"port":0""",
            """"port":65536""",
            """"port":53.0""",
            """"port":5e3""",
            """"network":"unix"""",
            """"network":"tcp,"""",
            """"network":["tcp",null]""",
        )) {
            val validMatcher = if (fields.startsWith("\"domain\"")) {
                """"ip":["192.0.2.1"]"""
            } else {
                """"domain":["full:example.test"]"""
            }
            assertNull(fields, parse(rule("$validMatcher,$fields")))
        }
    }

    @Test
    fun rejectsOversizeRuleAndMatcherLists() {
        fun repeated(value: String, count: Int) = List(count) { value }.joinToString(",")
        val routes = repeated("""{"outboundTag":"proxy","port":53}""", 129)
        assertNull(parse("""{"rules":[$routes]}"""))
        val domains = repeated(""""full:example.test"""", 1025)
        assertNull(parse(rule(""""domain":[$domains]""")))
        val ports = repeated("53", 33)
        assertNull(parse(rule(""""port":"$ports"""")))
        assertNull(parse(rule(""""domain":["full:${"a".repeat(64)}.test"]""")))
    }
}
