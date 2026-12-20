package io.github.aiyou1124.yamabiko

import org.json.JSONObject

/** The adapter contract returned by Yamabiko's mobile.StartTunnel. */
internal data class TunnelSettings(
    val address: String,
    val prefix: Int,
    val mtu: Int,
    val dns: List<String>,
    val outside: List<String>,
    val address6: String?,
    val prefix6: Int,
) {
    companion object {
        fun parse(json: String): TunnelSettings {
            val obj = JSONObject(json)
            fun strings(name: String): List<String> {
                val array = obj.getJSONArray(name)
                return List(array.length()) { array.getString(it).trim() }
            }
            val ipv6 = obj.getBoolean("ipv6")
            return TunnelSettings(
                address = obj.getString("address"),
                prefix = obj.getInt("prefix").also { require(it in 0..32) },
                mtu = obj.getInt("mtu").also { require(it in 1..65535) },
                dns = strings("dns"),
                outside = strings("outside"),
                // In block mode the core answers IPv6 with an immediate refusal.
                // Only an explicit direct policy (ipv6=false) permits bypass.
                address6 = if (ipv6) obj.optString("address6", "fd79:616d:6162::2") else null,
                prefix6 = obj.optInt("prefix6", 64).also { require(it in 0..128) },
            )
        }
    }
}

/** Inclusive start of a numeric IPv4 prefix, represented as an unsigned 32-bit value. */
internal data class Route(val start: Long, val prefix: Int) {
    val end: Long get() = start + (1L shl (32 - prefix))
    val address: String get() = (3 downTo 0).joinToString(".") { ((start shr (it * 8)) and 255).toString() }

    companion object {
        fun parse(cidr: String): Route {
            val parts = cidr.substringBefore('/').split('.')
            require(parts.size == 4)
            val ip = parts.fold(0L) { n, s -> (n shl 8) + s.toInt().also { require(it in 0..255) } }
            val prefix = cidr.substringAfter('/').toInt()
            require(prefix in 0..32)
            return Route(ip and (-1L shl (32 - prefix)), prefix)
        }
    }
}

internal data class Routes(val include: List<Route>, val exclude: List<Route> = emptyList())

// Android sends the route table in a single Binder transaction. Country tables
// have thousands of entries. Yamabiko's directRouter handles direct networks
// that reach the TUN, so in that case keep only host routes (including exits).
private const val ROUTE_LIMIT = 256
private val defaultRoute = Route(0L, 0)

internal fun ipv4Routes(outside: List<String>, supportsExclude: Boolean): Routes {
    val all = Routes(listOf(defaultRoute))
    if (outside.isEmpty()) return all
    val hosts = outside.filter { it.endsWith("/32") }
    val selected = if (outside.size > ROUTE_LIMIT) hosts else outside
    if (selected.isEmpty() || selected.size > ROUTE_LIMIT) return all
    // Loopback already stays local. Android rejects it even as an exclusion.
    val networks = selected.map(Route::parse).distinct().filter { it.start shr 24 != 127L }
    if (networks.isEmpty() || networks.any { it.prefix == 0 }) return all
    if (supportsExclude) return Routes(all.include, networks)

    // Before API 33 Builder only has addRoute. Cover the gaps between the
    // excluded prefixes, omitting loopback (Android rejects loopback routes).
    val included = mutableListOf<Route>()
    var start = 0L
    for (network in (networks + Route.parse("127.0.0.0/8")).sortedBy { it.start } + Route(1L shl 32, 32)) {
        while (start < network.start) {
            if (included.size == ROUTE_LIMIT) {
                return if (selected.size == hosts.size) all else ipv4Routes(hosts, false)
            }
            val bits = minOf(start.countTrailingZeroBits(), 63 - (network.start - start).countLeadingZeroBits())
            included += Route(start, 32 - bits)
            start += 1L shl bits
        }
        start = maxOf(start, network.end)
    }
    return if (included.isEmpty()) all else Routes(included)
}
