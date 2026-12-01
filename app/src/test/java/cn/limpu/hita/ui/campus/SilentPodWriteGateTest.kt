package cn.limpu.hita.ui.campus

import cn.limpu.hita.data.source.web.campus.SilentPodFailureKind
import cn.limpu.hita.data.source.web.campus.isExplicitWriteRejection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SilentPodWriteGateTest {
    private val write = SilentPodWrite.AddContact("同学", "123456")

    @Test
    fun `ambiguous write stays blocked until a failed check releases the lock`() {
        val gate = SilentPodWriteGate()

        assertTrue(gate.begin(write))
        gate.unknown(write)
        assertFalse(gate.begin(write))
        assertSame(write, gate.beginCheck())
        assertNull(gate.beginCheck())

        gate.endCheck()

        val state = gate.state as SilentPodWriteGate.State.Unconfirmed
        assertFalse(state.checking)
        assertSame(write, gate.beginCheck())
        gate.confirm(write)
        assertTrue(gate.state is SilentPodWriteGate.State.Confirmed)
    }

    @Test
    fun `explicit rejection returns the gate to idle`() {
        val gate = SilentPodWriteGate()

        assertTrue(gate.begin(write))
        gate.reject()

        assertEquals(SilentPodWriteGate.State.Idle, gate.state)
        assertTrue(gate.begin(write))
    }

    @Test
    fun `only explicit business or authentication failures permit retry`() {
        assertTrue(SilentPodFailureKind.API.isExplicitWriteRejection())
        assertTrue(SilentPodFailureKind.AUTHENTICATION.isExplicitWriteRejection())
        assertFalse(SilentPodFailureKind.SERVER.isExplicitWriteRejection())
        assertFalse(SilentPodFailureKind.GATEWAY.isExplicitWriteRejection())
        assertFalse(SilentPodFailureKind.TIMEOUT.isExplicitWriteRejection())
        assertFalse(SilentPodFailureKind.NETWORK.isExplicitWriteRejection())
        assertFalse(SilentPodFailureKind.PARSE.isExplicitWriteRejection())
    }
}
