package com.ogabassey.contactscleaner.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScanVersionTest {
    @Test fun onlyUnchangedSingleRawContactsReceiveMutationTokens() {
        val before = mapOf(1L to "10:1", 2L to "20:1", 3L to "30:2", 4L to "40:3")
        val after = mapOf(1L to "10:1", 2L to "20:2", 3L to "31:2", 5L to "50:1")
        val versions = ScanVersion(before, after)
        assertEquals("10:1", versions[1L])
        assertNull(versions[2L]) // edited
        assertNull(versions[3L]) // replaced
        assertNull(versions[4L]) // disappeared or aggregated
        assertNull(versions[5L]) // appeared during the read
    }
}
