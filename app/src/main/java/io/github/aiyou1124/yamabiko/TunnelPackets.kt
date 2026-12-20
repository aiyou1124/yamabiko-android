package io.github.aiyou1124.yamabiko

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import mobile.Mobile
import mobile.PacketFlow
import java.io.FileDescriptor
import java.util.concurrent.atomic.AtomicLong

/** A single owner reads and closes the TUN. Go invokes writePacket on its own threads. */
internal class TunnelPackets : PacketFlow {
    private var output: FileDescriptor? = null
    private val received = AtomicLong()
    @Volatile private var writeFailed = false

    @Synchronized
    override fun writePacket(packet: ByteArray?) {
        val fd = output ?: return
        if (packet == null || packet.isEmpty()) return
        // The Go buffer is valid only for this call. TUN writes are atomic,
        // and a full nonblocking queue can drop a packet just as the core does.
        try {
            val count = Os.write(fd, packet, 0, packet.size)
            if (count == packet.size) received.addAndGet(count.toLong()) else writeFailed = true
        } catch (e: ErrnoException) {
            if (e.errno != OsConstants.EAGAIN && e.errno != OsConstants.ENOBUFS && e.errno != OsConstants.EINTR) {
                writeFailed = true
            }
        } catch (_: Exception) {
            // Never let an exception cross the JNI callback boundary.
            writeFailed = true
        }
    }

    fun forward(tun: ParcelFileDescriptor, request: VpnRequest) {
        val descriptor = tun.fileDescriptor
        val poll = arrayOf(StructPollfd().apply {
            fd = descriptor
            events = OsConstants.POLLIN.toShort()
        })
        val buffer = ByteArray(65535)
        var sent = 0L
        var nextUpdate = 0L
        synchronized(this) { output = descriptor }
        try {
            while (!request.stopped.isCompleted) {
                check(!writeFailed)
                val now = SystemClock.elapsedRealtime()
                if (now >= nextUpdate) {
                    check(Mobile.tunnelRunning())
                    VpnSession.connected(request, received.get(), sent)
                    nextUpdate = now + 1000
                }
                // Bound the wait even on an idle tunnel. No thread is left
                // blocked in a read after a stop, revocation or core exit.
                try {
                    if (Os.poll(poll, 500) == 0) continue
                    check(poll[0].revents.toInt() and OsConstants.POLLIN != 0)
                    val count = Os.read(descriptor, buffer, 0, buffer.size)
                    check(count > 0)
                    Mobile.inputPacket(buffer.copyOf(count))
                    sent += count
                } catch (e: ErrnoException) {
                    if (e.errno != OsConstants.EINTR && e.errno != OsConstants.EAGAIN) throw e
                }
            }
        } finally {
            // Detach only after any in-flight write completes, before closing the fd.
            synchronized(this) { output = null }
        }
    }
}
