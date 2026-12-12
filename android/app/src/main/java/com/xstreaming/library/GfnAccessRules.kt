package com.xstreaming.library

import com.xstreaming.catalog.CatalogTitle
import com.xstreaming.catalog.GfnPlan
import com.xstreaming.catalog.GfnTier

/** What a GeForce NOW listing's membership requirement means for the lists and the detail. */
object GfnAccessRules {
    /** The title needs a paid GeForce NOW plan, on the GeForce NOW side only (the list's lock badge). */
    fun premiumOnly(title: CatalogTitle, scope: ProviderScope): Boolean =
        scope.gfn && title.gfn?.minTier?.premium == true

    /** The detail's warning: the plan is known and lower than what the title needs. */
    fun missingTier(title: CatalogTitle, plan: GfnPlan): GfnTier? {
        val tier = title.gfn?.minTier ?: return null
        return tier.takeIf { plan.known && it.premium && !plan.covers(it) }
    }
}
