package io.github.aiyou1124.yamabiko

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TunnelSettingsTest {
    private val fields = """
        "address":"10.9.0.2","prefix":24,"mtu":1380,
        "dns":["198.51.100.53"],"outside":["198.51.100.1/32"]
    """.trimIndent()

    @Test fun defaultIpv6RefusalAndExplicitBypass() {
        val block = TunnelSettings.parse("""{$fields,"ipv6":true}""")
        assertEquals("10.9.0.2", block.address)
        assertEquals(24, block.prefix)
        assertEquals(1380, block.mtu)
        assertEquals(listOf("198.51.100.53"), block.dns)
        assertEquals(listOf("198.51.100.1/32"), block.outside)
        assertEquals("fd79:616d:6162::2", block.address6)
        assertNull(TunnelSettings.parse("""{$fields,"ipv6":false}""").address6)
    }

    @Test fun ipv6TunnelAndEmptyDns() {
        val settings = TunnelSettings.parse(
            """{"address":"10.9.0.2","prefix":24,"mtu":1380,"dns":[],"outside":[],
                "ipv6":true,"address6":"fd09::2","prefix6":80}""",
        )
        assertTrue(settings.dns.isEmpty())
        assertEquals("fd09::2", settings.address6)
        assertEquals(80, settings.prefix6)
    }

    @Test fun missingIpv6FieldCannotEnableBypass() {
        assertTrue(runCatching { TunnelSettings.parse("""{$fields}""") }.isFailure)
    }

    @Test fun oldAndroidIncludesOnlyComplementOfOverlappingExclusions() {
        val outside = listOf(
            "0.0.0.0/32", "10.1.0.0/16", "10.0.0.0/8", "192.0.2.10/32",
            "192.0.2.11/32", "255.255.255.255/32",
        )
        val routes = ipv4Routes(outside, false)
        assertTrue(routes.exclude.isEmpty())
        val excluded = (outside + "127.0.0.0/8").map(Route::parse)
        for (subnet in routes.include) {
            assertEquals(subnet, Route.parse("${subnet.address}/${subnet.prefix}"))
            assertTrue(excluded.none { it.start < subnet.end && subnet.start < it.end })
        }
        assertTrue(routes.include.zipWithNext().all { (a, b) -> a.end <= b.start })
        assertEquals((1L shl 32) - (2L shl 24) - 4L, routes.include.sumOf { it.end - it.start })
    }

    @Test fun recentAndroidUsesNativeExclusions() {
        val outside = listOf("192.0.2.20/32", "10.2.3.4/8", "10.0.0.0/8", "127.0.0.1/32")
        val routes = ipv4Routes(outside, true)
        assertEquals(listOf(Route(0, 0)), routes.include)
        assertEquals(listOf(Route.parse("192.0.2.20/32"), Route.parse("10.0.0.0/8")), routes.exclude)
    }

    @Test fun localTestExitDoesNotInstallALoopbackRoute() {
        for (supportsExclude in listOf(false, true)) {
            assertEquals(Routes(listOf(Route(0, 0))), ipv4Routes(listOf("127.0.0.1/32"), supportsExclude))
        }
    }

    @Test fun largeCountryListsStayInCoreWhileExitIsExcluded() {
        val host = "198.51.100.10/32"
        val outside = List(600) { "10.${it / 256}.${it % 256}.0/24" } + host
        assertEquals(listOf(Route.parse(host)), ipv4Routes(outside, true).exclude)
        val old = ipv4Routes(outside, false)
        assertTrue(old.include.size in 1..256)
        assertFalse(old.include.any { Route.parse(host).start in it.start until it.end })
    }
}
