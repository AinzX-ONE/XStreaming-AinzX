package com.xstreaming.library

import com.xstreaming.catalog.CatalogTitle
import com.xstreaming.catalog.GfnPlan
import com.xstreaming.catalog.GfnTier

/** What a GeForce NOW listing's membership requirement means for the lists and the detail. */
object GfnAccessRules {
    /** The title needs a paid GeForce NOW plan, on the GeForce NOW side only (the list's lock badge). */
    fun premiumOnly(title: CatalogTitle, scope: ProviderScope): Boolean =
        scope.gfn && title.gfn?.minTier?.premium == true

    /**
     * The "playable with my plan" filter hides a title only when GeForce NOW is the way to play it
     * in the current scope and the account's [plan] is known and lower than the title's tier. A
     * title Xbox Cloud lists too stays (that service is in scope and can play it); an unknown plan
     * or an unknown tier never hides anything.
     */
    fun lockedByPlan(title: CatalogTitle, plan: GfnPlan, scope: ProviderScope): Boolean {
        if (!plan.known || !scope.gfn) return false
        val tier = title.gfn?.minTier ?: return false
        if (plan.covers(tier)) return false
        return !(scope.xcloud && title.xcloud != null)
    }

    /** The detail's warning: the plan is known and lower than what the title needs. */
    fun missingTier(title: CatalogTitle, plan: GfnPlan): GfnTier? {
        val tier = title.gfn?.minTier ?: return null
        return tier.takeIf { plan.known && it.premium && !plan.covers(it) }
    }
}
