package com.pddhelper.autoswipe.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StartGateTest {
    @Test fun freshInstallCannotStart() {
        assertNotNull(StartGate.blockReason(AppSettings()))
        assertFalse(StartGate.isAccepted(0))
    }

    @Test fun acceptedCurrentVersionCanStart() {
        assertNull(StartGate.blockReason(AppSettings(acceptedDisclaimerVersion = Disclaimer.VERSION)))
        assertTrue(StartGate.isAccepted(Disclaimer.VERSION + 1))
    }

    @Test fun olderAcceptedVersionMustReconfirm() {
        if (Disclaimer.VERSION > 1) assertNotNull(StartGate.blockReason(AppSettings(acceptedDisclaimerVersion = Disclaimer.VERSION - 1)))
    }

    @Test fun riskTextCoversTheRequiredPoints() {
        assertTrue("奖励" in Disclaimer.RISK_TEXT && "账号" in Disclaimer.RISK_TEXT && "协议" in Disclaimer.RISK_TEXT)
        assertEquals(true, Disclaimer.USAGE_STEPS.isNotEmpty())
    }
}
