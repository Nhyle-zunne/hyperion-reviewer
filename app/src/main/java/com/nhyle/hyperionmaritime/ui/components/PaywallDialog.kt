package com.nhyle.hyperionmaritime.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nhyle.hyperionmaritime.BuildConfig
import com.nhyle.hyperionmaritime.data.billing.BillingConstants
import com.nhyle.hyperionmaritime.data.billing.BillingCycle
import com.nhyle.hyperionmaritime.data.auth.SupabaseAccountManager
import com.nhyle.hyperionmaritime.data.util.LicenseManager
import kotlinx.coroutines.launch
import com.nhyle.hyperionmaritime.data.billing.PlayProductItem
import com.nhyle.hyperionmaritime.data.model.Track
import com.nhyle.hyperionmaritime.ui.motion.HyperionDialog
import com.nhyle.hyperionmaritime.ui.store.StorePopupCard
import com.nhyle.hyperionmaritime.ui.store.findActivity
import com.nhyle.hyperionmaritime.ui.store.rememberStoreColors
import com.nhyle.hyperionmaritime.viewmodel.ReviewerViewModel

/**
 * Maps each locked reviewer track to its own Google Play subscription product.
 * A locked feature opens its exact track pass rather than an unrelated or generic pass.
 */
internal fun paywallProductIdForTrack(track: Track): String = when (track) {
    Track.DECK_OIC_NW -> BillingConstants.PRODUCT_OIC_NW_PASS
    Track.GMDSS_GOC -> BillingConstants.PRODUCT_GMDSS_PASS
    Track.ENGINE_OIC_EW -> BillingConstants.PRODUCT_ENGINE_OIC_EW_PASS
    Track.DECK_MGT -> BillingConstants.PRODUCT_DECK_MGT_PASS
    Track.ENGINE_MGT -> BillingConstants.PRODUCT_ENGINE_MGT_PASS
}

/**
 * Locked-feature purchase UI. It intentionally reuses StoreScreen's StorePopupCard
 * so artwork, track statistics, benefits, plan selector, localized Play prices, and
 * the purchase action remain identical to the Bond Store.
 */
@Composable
fun PaywallDialog(
    viewModel: ReviewerViewModel,
    targetTrack: Track? = null,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val billingManager = viewModel.billingManager
    val selectedTrack by viewModel.selectedTrack.collectAsStateWithLifecycle()
    val playEntitlements by billingManager.entitlements.collectAsStateWithLifecycle()
    val accountState by SupabaseAccountManager.state.collectAsStateWithLifecycle()
    val isDarkMode by viewModel.isDarkMode.collectAsStateWithLifecycle()

    // triggerPaywall(track) records the exact track. The selected track is only a
    // fallback for older callers that did not provide a target.
    val effectiveTrack = targetTrack ?: selectedTrack
    val productId = paywallProductIdForTrack(effectiveTrack)
    val storeColors = rememberStoreColors(isDark = isDarkMode)
    val isEntitled = remember(playEntitlements, accountState, effectiveTrack) {
        viewModel.isTrackUnlocked(effectiveTrack)
    }
    val activeBadgeText = "ACTIVE & UNLOCKED"

    var selectedCycle by rememberSaveable(effectiveTrack.name) {
        mutableStateOf(BillingCycle.YEARLY)
    }
    var sandboxConfirmProduct by remember { mutableStateOf<PlayProductItem?>(null) }
    var sandboxConfirmCycle by remember { mutableStateOf(BillingCycle.YEARLY) }
    val scope = rememberCoroutineScope()
    val lifetimeProductId = BillingConstants.lifetimeProductForSubscription(productId)
    var lifetimeSelected by rememberSaveable(effectiveTrack.name) { mutableStateOf(false) }
    var lifetimeCheckoutReady by remember { mutableStateOf(false) }
    var lifetimePurchaseInProgress by remember { mutableStateOf(false) }
    var lifetimeError by remember { mutableStateOf<String?>(null) }
    var restoringOwnership by remember(effectiveTrack) { mutableStateOf(false) }
    var restorationFeedback by remember(effectiveTrack) { mutableStateOf<String?>(null) }

    // Preload when the paywall opens; do not delay selection with a network request.
    androidx.compose.runtime.LaunchedEffect(effectiveTrack) {
        lifetimeCheckoutReady = SupabaseAccountManager.isLifetimeCheckoutAvailable(context)
    }

    // A returning subscriber may reach the paywall before Play Billing restores
    // ownership. Reuse the verified restore/link path without starting checkout.
    androidx.compose.runtime.LaunchedEffect(effectiveTrack) {
        if (!viewModel.isTrackUnlocked(effectiveTrack)) {
            restoringOwnership = true
            try {
                billingManager.restoreOwnedPlaySubscription(productId)
            } finally {
                restoringOwnership = false
            }
        }
    }

    val launchLifetimePurchase: (String) -> Unit = { product ->
        val activity = context.findActivity()
        if (activity == null) {
            lifetimeError = "Google Play checkout requires an Android activity."
        } else {
            val result = billingManager.launchLifetimeBillingFlow(activity, product)
            if (result.responseCode != com.android.billingclient.api.BillingClient.BillingResponseCode.OK) {
                lifetimeError = result.debugMessage.ifBlank { "Could not open Google Play Lifetime checkout." }
            }
        }
    }

    HyperionDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false
        )
    ) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .widthIn(max = 460.dp)
                .testTag("paywall_dialog_surface")
        ) {
            StorePopupCard(
                productId = productId,
                viewModel = viewModel,
                billingManager = billingManager,
                colors = storeColors,
                isEntitled = isEntitled,
                activeBadgeText = activeBadgeText,
                selectedCardCycle = selectedCycle,
                onSelectCycle = { lifetimeSelected = false; selectedCycle = it },
                lifetimeSelected = lifetimeSelected,
                lifetimePrice = lifetimeProductId?.let(billingManager::getLifetimePrice) ?: "Price unavailable",
                lifetimeOwned = LicenseManager.getAccountEntitlementExpiry(
                    context, effectiveTrack
                ) >= 253_000_000_000_000L,
                lifetimePurchaseInProgress = lifetimePurchaseInProgress,
                restoringOwnership = restoringOwnership,
                restorationMessage = restorationFeedback ?: playEntitlements.errorMessage,
                onRestorePurchases = {
                    scope.launch {
                        restoringOwnership = true
                        restorationFeedback = null
                        try {
                            val restored = billingManager.restoreOwnedPlaySubscription(
                                productId, retry = true
                            )
                            restorationFeedback = if (restored) {
                                "Google Play subscription found. If access is still locked, " +
                                    "sign in to the Hyperion account used when purchasing."
                            } else {
                                "No active pass could be restored. Check the purchasing " +
                                    "Google Play account and your internet connection."
                            }
                        } finally {
                            restoringOwnership = false
                        }
                    }
                },
                onSelectLifetime = { lifetimeSelected = true },
                onPurchaseLifetime = {
                    val product = lifetimeProductId
                    if (product == null) {
                        lifetimeError = "This Google Play Lifetime product is unavailable."
                    } else if (lifetimeCheckoutReady) {
                        launchLifetimePurchase(product)
                    } else {
                        lifetimePurchaseInProgress = true
                        scope.launch {
                            try {
                                val ready = SupabaseAccountManager.isLifetimeCheckoutAvailable(context)
                                lifetimeCheckoutReady = ready
                                if (ready) {
                                    if (lifetimeSelected) launchLifetimePurchase(product)
                                } else {
                                    lifetimeError = "Lifetime checkout could not be verified. Check your connection and retry."
                                }
                            } finally {
                                lifetimePurchaseInProgress = false
                            }
                        }
                    }
                },
                onPurchaseCycle = { cycle ->
                    selectedCycle = cycle
                    val activity = context.findActivity()
                    val details = billingManager.getProductDetails(productId)
                    if (activity != null && (details != null || !BuildConfig.DEBUG)) {
                        billingManager.launchBillingFlow(activity, productId, cycle)
                    } else if (activity != null) {
                        sandboxConfirmProduct = billingManager.getProductItem(productId, cycle)
                        sandboxConfirmCycle = cycle
                    }
                },
                onClose = onDismiss
            )
        }
    }

    lifetimeError?.let { error ->
        AlertDialog(
            onDismissRequest = { lifetimeError = null },
            title = { Text("LIFETIME CHECKOUT UNAVAILABLE") },
            text = { Text(error) },
            confirmButton = {
                Button(onClick = { lifetimeError = null }) { Text("OK") }
            }
        )
    }

    // Keep the debug-only billing simulator for emulator/preview testing.
    // Production builds always use the real Google Play Billing flow above.
    if (BuildConfig.DEBUG) {
        sandboxConfirmProduct?.let { product ->
            HyperionDialog(
                onDismissRequest = { sandboxConfirmProduct = null },
                properties = DialogProperties(
                    dismissOnBackPress = true,
                    dismissOnClickOutside = true
                )
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                        .testTag("paywall_sandbox_dialog"),
                    shape = RoundedCornerShape(10.dp),
                    color = storeColors.cardBackground,
                    border = BorderStroke(1.5.dp, storeColors.accentGreen)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "SANDBOX PURCHASE SIMULATOR",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            ),
                            color = storeColors.accentGreen
                        )
                        Text(
                            text = "Simulate Google Play subscription purchase:\n\n" +
                                "• Product: ${product.title}\n" +
                                "• Cycle: ${sandboxConfirmCycle.label}\n" +
                                "• Price: ${product.formattedPrice}",
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            color = storeColors.textPrimary
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { sandboxConfirmProduct = null },
                                modifier = Modifier.weight(1f).height(40.dp)
                            ) {
                                Text("Cancel", fontSize = 12.sp)
                            }
                            Button(
                                onClick = {
                                    val productToSimulate = product.productId
                                    val cycleToSimulate = sandboxConfirmCycle
                                    sandboxConfirmProduct = null
                                    billingManager.simulatePurchaseForTesting(
                                        productToSimulate,
                                        cycleToSimulate
                                    )
                                    viewModel.refreshUnlockStates()
                                    onDismiss()
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = storeColors.accentGreen,
                                    contentColor = if (storeColors.isDark) Color.Black else Color.White
                                ),
                                modifier = Modifier.weight(1f).height(40.dp)
                            ) {
                                Text(
                                    "Simulate",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
