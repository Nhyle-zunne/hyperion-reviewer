package com.nhyle.hyperionmaritime.data.billing

import kotlinx.coroutines.delay

/**
 * Network account reconciliation is event driven. Android still asks Google
 * Play for up-to-date ownership, but a simple app resume or BillingClient
 * reconnection must not trigger Hyperion Supabase entitlement queries.
 */
internal fun shouldSyncLinkedAccountAfterPlayRefresh(
    checkoutPending: Boolean,
    previousTokens: Set<String>,
    currentTokens: Set<String>
): Boolean = checkoutPending || previousTokens != currentTokens

/** The purchase callback can arrive after a background Play refresh cleared pending UI state. */
internal fun restoreTargetProductId(pendingProductId: String?, launchedProductId: String?): String? =
    pendingProductId ?: launchedProductId

/** A successful Play query is required before a cached token can count as restored ownership. */
internal suspend fun retryOwnedPlaySubscription(
    productId: String,
    maxAttempts: Int,
    query: suspend () -> Boolean,
    ownedProducts: () -> Set<String>
): Boolean {
    repeat(maxAttempts) { attempt ->
        if (query() && productId in ownedProducts()) return true
        if (attempt < maxAttempts - 1) delay(750L * (attempt + 1))
    }
    return false
}
