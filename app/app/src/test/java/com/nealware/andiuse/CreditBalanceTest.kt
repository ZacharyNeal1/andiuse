package com.nealware.andiuse

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CreditBalanceTest {
    @Test fun zeroAndPausedBalancesRemainAuthoritative() {
        val json = JSONObject().put("remainingUsd", 0.0).put("allowanceUsd", 5).put("reservedUsd", 1.25)
            .put("ready", false)
        assertEquals(CreditBalance(0.0, 5.0, 1.25, "now"), CreditBalance.parse(json, "now"))
    }
    @Test fun missingInvalidOrNegativeAmountsDoNotBecomeZero() {
        assertNull(CreditBalance.parse(JSONObject(), "now"))
        val json = JSONObject().put("remainingUsd", -1).put("allowanceUsd", 5).put("reservedUsd", 0)
        assertNull(CreditBalance.parse(json, "now"))
        json.put("remainingUsd", "not a number")
        assertNull(CreditBalance.parse(json, "now"))
    }
}
