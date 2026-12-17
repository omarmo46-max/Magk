package com.magk.app.sandbox.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentRequestsTest {
    @Test fun `values are validated per kind`() {
        assertNull(AgentRequests.validate(RequestKind.ENGINE, "gvisor"))
        assertNotNull(AgentRequests.validate(RequestKind.ENGINE, "kvm"))
        assertNull(AgentRequests.validate(RequestKind.LIMITS, "light"))
        assertNotNull(AgentRequests.validate(RequestKind.LIMITS, "custom"))   // custom needs numbers the user must enter
        assertNull(AgentRequests.validate(RequestKind.NETWORK, "passt"))
        assertNull(AgentRequests.validate(RequestKind.ROLLBACK, "s1", setOf("s1")))
        assertNotNull(AgentRequests.validate(RequestKind.ROLLBACK, "nope", setOf("s1")))
    }

    @Test fun `requests wait for the user, replace older ones of the same kind and persist`() {
        val kv = MemoryStore(); var t = 1000L
        val store = SandboxRequestStore(kv) { t++ }
        val a = store.add(RequestKind.LIMITS, "light", "phone is hot")
        assertEquals(RequestStatus.PENDING, store.get(a.id)!!.status)
        val b = store.add(RequestKind.LIMITS, "performance", "need speed\tfast\nnow")
        assertEquals(listOf(b.id), store.pending().map { it.id })       // a was superseded
        store.add(RequestKind.ENGINE, "gvisor", "isolation")
        assertEquals(2, SandboxRequestStore(kv).pending().size)           // survives a new instance
        assertEquals("need speed fast now", SandboxRequestStore(kv).get(b.id)!!.reason)
        assertEquals(RequestStatus.APPROVED, store.resolve(b.id, RequestStatus.APPROVED)!!.status)
        assertNull(store.resolve(b.id, RequestStatus.DENIED))              // already decided
        assertTrue(store.pending().none { it.id == b.id })
    }
}
