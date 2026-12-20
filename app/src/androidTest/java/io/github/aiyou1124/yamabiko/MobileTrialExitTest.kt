package io.github.aiyou1124.yamabiko

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mobile.Mobile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * Opt in with -Pandroid.testInstrumentationRunnerArguments.trialExit=true.
 * On the emulator host run Yamabiko's test server from its checkout:
 * go run ./mobile/trial/tool/trialexit -listen 127.0.0.1:15300 -password only-for-this-run
 *
 * This exercises the production packet pump and the actual JNI/Go tunnel.
 * A datagram socket pair stands in for the TUN, leaving device routes alone.
 */
@RunWith(AndroidJUnit4::class)
class MobileTrialExitTest {
    @Test fun udpPacketRoundTrip() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("trialExit") == "true")
        assertFalse(Mobile.tunnelRunning())
        val request = checkNotNull(VpnSession.reserve("""
            password = "only-for-this-run"
            exits = ["host=10.0.2.2:15300"]
            tun-addr = "10.9.0.2/24"
            window = "none"
            calibrate = false
            [route]
            domestic = "none"
            [names]
            enabled = false
        """.trimIndent()))
        try {
            val flow = TunnelPackets()
            val settings = TunnelSettings.parse(Mobile.startTunnel(request.takeConfig(), "", flow))
            assertEquals("10.9.0.2", settings.address)
            assertTrue("10.0.2.2/32" in settings.outside)
            val app = FileDescriptor()
            val device = FileDescriptor()
            Os.socketpair(
                OsConstants.AF_UNIX, OsConstants.SOCK_DGRAM or OsConstants.SOCK_NONBLOCK, 0,
                app, device,
            )
            try {
                ParcelFileDescriptor.dup(device).use { tun ->
                    val pump = FutureTask<Unit> { flow.forward(tun, request) }
                    Thread(pump, "test-tun").start()
                    try {
                        echo(app)
                    } finally {
                        VpnSession.stop(request)
                        pump.get(5, TimeUnit.SECONDS)
                    }
                }
            } finally {
                Os.close(device)
                Os.close(app)
            }
        } finally {
            Mobile.stopTunnel()
            VpnSession.finish(request, null)
        }
        assertFalse(Mobile.tunnelRunning())
        assertEquals(Phase.IDLE, VpnSession.state.value.phase)
    }

    private fun echo(app: FileDescriptor) {
        val outbound = udpPacket(reply = false)
        assertEquals(outbound.size, Os.write(app, outbound, 0, outbound.size))
        val poll = StructPollfd().apply {
            fd = app
            events = OsConstants.POLLIN.toShort()
        }
        assertEquals("No reply from trialexit", 1, Os.poll(arrayOf(poll), 10_000))
        val inbound = ByteArray(65535)
        val count = Os.read(app, inbound, 0, inbound.size)
        assertArrayEquals(udpPacket(reply = true), inbound.copyOf(count))
        runBlocking {
            withTimeout(5_000) {
                VpnSession.state.first { it.received >= count && it.sent >= outbound.size }
            }
        }
    }

    // trialexit mirrors IPv4 UDP packets, swapping the endpoints and ports.
    private fun udpPacket(reply: Boolean): ByteArray {
        val own = 0x0a090002 // 10.9.0.2
        val remote = 0xcb007132.toInt() // 203.0.113.50 (documentation network)
        val payload = "yamabiko echo".encodeToByteArray()
        val packet = ByteBuffer.allocate(28 + payload.size)
        packet.putShort(0x4500).putShort(packet.capacity().toShort())
        packet.putInt(0).putShort(0x4011).putShort(0)
        packet.putInt(if (reply) remote else own).putInt(if (reply) own else remote)
        var sum = (0 until 20 step 2).sumOf { packet.getShort(it).toInt() and 65535 }
        while (sum > 65535) sum = (sum and 65535) + (sum ushr 16)
        packet.putShort(10, sum.inv().toShort())
        packet.putShort(if (reply) 7 else 28000).putShort(if (reply) 28000 else 7)
        packet.putShort((8 + payload.size).toShort()).putShort(0).put(payload)
        return packet.array()
    }
}
