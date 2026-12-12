package com.xstreaming.library

import com.xstreaming.app.AppContainer
import com.xstreaming.catalog.GfnPlan
import com.xstreaming.core.diag.Diagnostics
import com.xstreaming.settings.GfnCloudMatchApi
import com.xstreaming.settings.GfnTokenRefresh
import com.xstreaming.settings.gfnGraphqlLocale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The signed-in account's GeForce NOW plan, for the lock banner and the "playable with my plan"
 * filter. Read from the same subscription API the Settings playtime row uses, once per sign-in
 * (and again, no sooner than [RETRY_MS] later, after a failed or unreadable answer). Until it is
 * known the plan is [GfnPlan.UNKNOWN], which never hides or blocks anything.
 */
internal class GfnPlanLoader(
    private val container: AppContainer,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutablePlan = MutableStateFlow(GfnPlan.UNKNOWN)
    val plan: StateFlow<GfnPlan> = mutablePlan.asStateFlow()

    @Volatile private var loading = false
    @Volatile private var retryAt = 0L

    /** Call when the GeForce NOW sign-in state is known; signed out forgets the plan. */
    fun load(signedIn: Boolean) {
        if (!signedIn) {
            mutablePlan.value = GfnPlan.UNKNOWN
            retryAt = 0L
            return
        }
        if (mutablePlan.value.known || loading || now() < retryAt) return
        loading = true
        scope.launch {
            try {
                val context = container.appContext
                val jwt = GfnTokenRefresh.getValidGfnJwt(context)
                val userId = if (jwt != null) GfnTokenRefresh.getValidGfnUserId(context) else null
                if (jwt == null || userId == null) {
                    retryAt = now() + RETRY_MS
                    return@launch
                }
                val vpcId = runCatching { GfnCloudMatchApi.fetchGfnServerInfo(context, jwt).vpcId }.getOrNull()
                val subscription = GfnCloudMatchApi.fetchGfnSubscription(
                    context,
                    jwt,
                    userId,
                    gfnGraphqlLocale(container.settings.settings.value.locale),
                    vpcId,
                )
                val plan = GfnPlan.fromMembershipTier(subscription?.membershipTierRaw)
                runCatching { Diagnostics.log("gfn-plan", "plan=$plan raw=${subscription?.membershipTierRaw}") }
                mutablePlan.value = plan
                if (!plan.known) retryAt = now() + RETRY_MS
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                retryAt = now() + RETRY_MS
            } finally {
                loading = false
            }
        }
    }

    private companion object {
        const val RETRY_MS = 5L * 60 * 1000
    }
}
