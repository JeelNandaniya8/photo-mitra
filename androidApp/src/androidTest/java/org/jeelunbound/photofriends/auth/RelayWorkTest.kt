package org.jeelunbound.photofriends.auth

import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class RelayWorkTest {
    @Test fun incompleteReceiptCannotBecomeAnUploadOrResetRetryCount() {
        val work = RelayWork("owner", 1L, "friend", "a".repeat(64), UUID.randomUUID().toString(), true)
        fun valid() = work.extras(UUID.randomUUID().toString(), 90000L, 1)
        assertEquals(work, RelayWork.read(valid()))
        assertEquals(work.copy(inbound = false), RelayWork.read(valid().apply { putBoolean("inbound", false) }))
        for (key in valid().keySet()) assertNull(RelayWork.read(valid().apply { remove(key) }))
        assertNull(RelayWork.read(valid().apply { putString("inbound", "false") }))
        assertNull(RelayWork.read(valid().apply { putString("attempt", "0") }))
        assertNull(RelayWork.read(valid().apply { putString("session", "invalid") }))
    }
}
