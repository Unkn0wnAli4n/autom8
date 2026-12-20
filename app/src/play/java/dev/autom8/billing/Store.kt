package dev.autom8.billing

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import dev.autom8.autom8

/**
 * Google Play Billing for the one-time add-on unlock ([Plan.PRODUCT]). Whether it's owned is kept in settings so the
 * check works offline; [refresh] brings it up to date from Play (at start, on the Add-ons tab, and after a purchase).
 */
object Store {
    private const val OWNED = "plan.owned"
    private const val PRICE = "plan.price"
    @Volatile private var client: BillingClient? = null
    @Volatile private var details: ProductDetails? = null
    @Volatile private var pending: ((String?) -> Unit)? = null
    /** Whether Play answered a purchases query since the app started (so "not owned" is Play's word, not a guess). */
    @Volatile var reached = false; private set

    fun owned(c: Context) = c.autom8.db.get("settings", OWNED) == true
    fun price(c: Context): String? = details?.oneTimePurchaseOfferDetails?.formattedPrice ?: c.autom8.db.get("settings", PRICE) as? String

    private fun record(c: Context, purchases: List<Purchase>) {
        val mine = purchases.filter { Plan.PRODUCT in it.products && it.purchaseState == Purchase.PurchaseState.PURCHASED }
        mine.filter { !it.isAcknowledged }.forEach { p ->
            client?.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(p.purchaseToken).build()) {}
        }
        c.autom8.db.set("settings", OWNED, mine.isNotEmpty()); reached = true
    }

    private fun connected(c: Context, then: (BillingClient?) -> Unit) {
        val app = c.applicationContext
        client?.takeIf { it.isReady }?.let { then(it); return }
        val made = BillingClient.newBuilder(app)
            .setListener { result, purchases ->
                val done = pending; pending = null
                when (result.responseCode) {
                    BillingClient.BillingResponseCode.OK -> { record(app, purchases.orEmpty()); done?.invoke(null) }
                    BillingClient.BillingResponseCode.USER_CANCELED -> done?.invoke("")
                    BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> { refresh(app); done?.invoke(null) }
                    else -> done?.invoke(result.debugMessage.ifBlank { "The purchase didn't go through." })
                }
            }
            .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
            .build()
        client = made
        // Play may never answer (no Play account, Play Store disabled): after 10 s it counts as not reachable.
        val answered = java.util.concurrent.atomic.AtomicBoolean(false)
        fun answer(bc: BillingClient?) { if (answered.compareAndSet(false, true)) { if (bc == null) { client = null; runCatching { made.endConnection() } }; then(bc) } }
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ answer(null) }, 10_000)
        made.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) { answer(made.takeIf { result.responseCode == BillingClient.BillingResponseCode.OK }) }
            override fun onBillingServiceDisconnected() { client = null; answer(null) }
        })
    }

    /** Asks Play what is owned and what it costs. [done] gets whether the unlock is owned. */
    fun refresh(c: Context, done: (Boolean) -> Unit = {}) {
        val app = c.applicationContext
        connected(app) { bc ->
            if (bc == null) { done(owned(app)); return@connected }
            bc.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build()) { result, purchases ->
                if (result.responseCode == BillingClient.BillingResponseCode.OK) record(app, purchases)
                val product = QueryProductDetailsParams.Product.newBuilder().setProductId(Plan.PRODUCT).setProductType(BillingClient.ProductType.INAPP).build()
                bc.queryProductDetailsAsync(QueryProductDetailsParams.newBuilder().setProductList(listOf(product)).build()) { _, found ->
                    details = found.productDetailsList.firstOrNull()
                    details?.oneTimePurchaseOfferDetails?.formattedPrice?.let { app.autom8.db.set("settings", PRICE, it) }
                    done(owned(app))
                }
            }
        }
    }

    /** Opens Play's purchase sheet. [done]: null when bought, "" when the person cancelled, else what went wrong. */
    fun buy(activity: Activity, done: (String?) -> Unit) {
        refresh(activity) { owned ->
            if (owned) { activity.runOnUiThread { done(null) }; return@refresh }
            val d = details; val bc = client
            if (d == null || bc == null) { activity.runOnUiThread { done("Google Play isn't available right now. Try again in a moment.") }; return@refresh }
            pending = { r -> activity.runOnUiThread { done(r) } }
            activity.runOnUiThread {
                val params = BillingFlowParams.newBuilder().setProductDetailsParamsList(listOf(BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(d).build())).build()
                val r = bc.launchBillingFlow(activity, params)
                if (r.responseCode != BillingClient.BillingResponseCode.OK) { pending = null; done(r.debugMessage.ifBlank { "Google Play couldn't open the purchase." }) }
            }
        }
    }
}
