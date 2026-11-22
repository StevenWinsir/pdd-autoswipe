package com.pddhelper.autoswipe.app

import com.pddhelper.autoswipe.app.ui.PermissionChecker
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionCheckerTest {
    private val full = "com.pddhelper.autoswipe/com.pddhelper.autoswipe.service.accessibility.SwipeAccessibilityService"
    private val short = "com.pddhelper.autoswipe/.service.accessibility.SwipeAccessibilityService"

    @Test fun nullOrBlankIsNotListed() {
        assertFalse(PermissionChecker.isServiceListed(null, full, short))
        assertFalse(PermissionChecker.isServiceListed("  ", full, short))
    }

    @Test fun listedAmongOthers() {
        assertTrue(PermissionChecker.isServiceListed("a.b/.C:$full:x.y/.Z", full, short))
        assertTrue(PermissionChecker.isServiceListed(short, full, short))
    }

    @Test fun otherServicesOnlyIsNotListed() {
        assertFalse(PermissionChecker.isServiceListed("a.b/.C:x.y/.Z", full, short))
    }
}
