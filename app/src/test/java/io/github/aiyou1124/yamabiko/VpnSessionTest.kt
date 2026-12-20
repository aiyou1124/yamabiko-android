package io.github.aiyou1124.yamabiko

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnSessionTest {
    @After fun cleanup() {
        VpnSession.current?.let { VpnSession.finish(it, null) }
    }

    @Test fun cancelDuringStartupPreventsLateConnectionAndWaitsForCleanup() {
        val request = checkNotNull(VpnSession.reserve("test"))
        assertEquals(Phase.CONNECTING, VpnSession.state.value.phase)
        assertEquals("test", request.takeConfig())
        assertTrue(runCatching { request.takeConfig() }.isFailure)
        VpnSession.stop(request)
        assertTrue(request.stopped.isCompleted)
        VpnSession.connected(request, 42, 7)
        assertEquals(Phase.STOPPING, VpnSession.state.value.phase)
        assertNull(VpnSession.reserve("second"))
        VpnSession.finish(request, "cancelled")
        assertEquals(VpnState(), VpnSession.state.value)
    }

    @Test fun staleCallbacksCannotOverwriteNewTunnel() {
        val first = checkNotNull(VpnSession.reserve("first"))
        VpnSession.finish(first, "error")
        assertEquals(Phase.ERROR, VpnSession.state.value.phase)
        val second = checkNotNull(VpnSession.reserve("second"))
        VpnSession.connected(second, 64, 32)
        VpnSession.stop(first)
        VpnSession.finish(first, "late")
        assertEquals(VpnState(Phase.CONNECTED, received = 64, sent = 32), VpnSession.state.value)
        assertFalse(second.stopped.isCompleted)
    }

    @Test fun editingProfileClearsOnlyAnOldError() {
        val first = checkNotNull(VpnSession.reserve("first"))
        VpnSession.finish(first, "error")
        VpnSession.clearError()
        assertEquals(VpnState(), VpnSession.state.value)
        VpnSession.reserve("second")
        VpnSession.clearError()
        assertEquals(Phase.CONNECTING, VpnSession.state.value.phase)
    }

    @Test fun errorSummariesDoNotEchoCredentials() {
        val secret = "example-secret"
        for (error in listOf("password = $secret", "node tsubasa://$secret@server", "timeout: $secret")) {
            assertFalse(secret in safeStartError(error))
        }
    }
}
