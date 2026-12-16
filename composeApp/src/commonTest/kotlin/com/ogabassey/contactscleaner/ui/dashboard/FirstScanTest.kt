package com.ogabassey.contactscleaner.ui.dashboard

import com.ogabassey.contactscleaner.ui.components.ContactsAuthorizationStatus
import kotlin.test.Test
import kotlin.test.assertEquals

class FirstScanTest {
    @Test fun sampleAndPermissionPathsStaySeparate() {
        for (status in ContactsAuthorizationStatus.entries) {
            assertEquals(ScanAction.PREVIEW, scanAction(status, preview = true))
        }
    }

    @Test fun onlyGrantedAccessCanStartScan() {
        assertEquals(ScanAction.REQUEST, scanAction(ContactsAuthorizationStatus.NOT_DETERMINED))
        assertEquals(ScanAction.ALTERNATIVES, scanAction(ContactsAuthorizationStatus.DENIED))
        assertEquals(ScanAction.SCAN, scanAction(ContactsAuthorizationStatus.LIMITED))
        assertEquals(ScanAction.SCAN, scanAction(ContactsAuthorizationStatus.AUTHORIZED))
    }
}
