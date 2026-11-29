package com.nhyle.hyperionmaritime.data.billing

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LicenseSyncTriggersTest {
    @Test fun routinePlayRefreshWithUnchangedOwnershipMustNotCallAccountServer() {
        val owned = setOf("active-weekly-token", "active-monthly-token")
        assertFalse(shouldSyncLinkedAccountAfterPlayRefresh(false, owned, owned))
        assertFalse(shouldSyncLinkedAccountAfterPlayRefresh(false, emptySet(), emptySet()))
    }

    @Test fun checkoutOrOwnershipChangeMustStillSyncLinkedAccount() {
        val before = setOf("existing-token")
        val after = before + "new-purchase-token"
        assertTrue(shouldSyncLinkedAccountAfterPlayRefresh(true, before, before))
        assertTrue(shouldSyncLinkedAccountAfterPlayRefresh(false, before, after))
        assertTrue(shouldSyncLinkedAccountAfterPlayRefresh(false, after, before))
    }

    @Test fun alreadyOwnedSubscriptionCanAppearOnASecondPlayQuery() = runTest {
        var queries = 0
        val restored = retryOwnedPlaySubscription(
            productId = BillingConstants.PRODUCT_DECK_MGT_PASS,
            maxAttempts = 3,
            queryOwnedProducts = {
                queries++
                if (queries >= 2) setOf(BillingConstants.PRODUCT_DECK_MGT_PASS) else emptySet()
            }
        )

        assertTrue(restored)
        assertEquals(2, queries)
    }

    @Test fun failedPlayQueriesMustNotRestoreFromAStaleCachedToken() = runTest {
        var queries = 0
        val restored = retryOwnedPlaySubscription(
            productId = BillingConstants.PRODUCT_DECK_MGT_PASS,
            maxAttempts = 3,
            queryOwnedProducts = { queries++; null }
        )

        assertFalse(restored)
        assertEquals(3, queries)
    }

    @Test fun anOwnedDifferentTrackCannotRestoreDeckManagement() = runTest {
        val restored = retryOwnedPlaySubscription(
            productId = BillingConstants.PRODUCT_DECK_MGT_PASS,
            maxAttempts = 1,
            queryOwnedProducts = { setOf(BillingConstants.PRODUCT_OIC_NW_PASS) }
        )

        assertFalse(restored)
    }

    @Test fun anEmptySuccessfulPlaySnapshotCannotRestoreDeckManagement() = runTest {
        assertFalse(retryOwnedPlaySubscription(
            productId = BillingConstants.PRODUCT_DECK_MGT_PASS,
            maxAttempts = 1,
            queryOwnedProducts = { emptySet() }
        ))
    }

    @Test fun alreadyOwnedRestoreRetainsCheckoutTargetAfterBackgroundRefresh() {
        assertEquals(
            BillingConstants.PRODUCT_DECK_MGT_PASS,
            restoreTargetProductId(null, BillingConstants.PRODUCT_DECK_MGT_PASS)
        )
        assertEquals(
            BillingConstants.PRODUCT_DECK_MGT_PASS,
            restoreTargetProductId(
                BillingConstants.PRODUCT_GMDSS_PASS,
                BillingConstants.PRODUCT_DECK_MGT_PASS
            )
        )
    }
}
