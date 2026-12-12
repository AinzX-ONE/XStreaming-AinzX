package com.xstreaming.catalog

/** How a GeForce NOW title is started (`gfn.playType`): installed first, or ready on the rigs. */
enum class GfnPlayType {
    INSTALL_TO_PLAY,
    READY_TO_PLAY,
    ;

    companion object {
        /** Null for anything else, and for a catalog read before the field was kept. */
        fun of(raw: String?): GfnPlayType? = when (raw?.trim()?.uppercase()) {
            "INSTALL_TO_PLAY" -> INSTALL_TO_PLAY
            "READY_TO_PLAY" -> READY_TO_PLAY
            else -> null
        }
    }
}

/**
 * The lowest GeForce NOW membership that can play a title (`gfn.minimumMembershipTierLabel`:
 * "Performance", "Ultimate", or absent for a title the Free tier can play).
 */
enum class GfnTier(val rank: Int) {
    FREE(0),
    PERFORMANCE(1),
    ULTIMATE(2),
    ;

    /** Needs a paid membership. */
    val premium: Boolean get() = rank > 0

    companion object {
        /**
         * From the label NVIDIA sends once the field was asked for: nothing (or "Free") means no
         * paid plan is needed, "Ultimate" is the top plan, any other paid label counts as Performance.
         */
        fun ofLabel(label: String?): GfnTier {
            val text = label?.trim()?.lowercase().orEmpty()
            return when {
                text.isEmpty() || text == "free" -> FREE
                text.contains("ultimate") -> ULTIMATE
                else -> PERFORMANCE
            }
        }

        /** From the name this app stores in its catalog cache; null when absent (cache from before). */
        fun of(stored: String?): GfnTier? = values().firstOrNull { it.name == stored }
    }
}

/** The signed-in account's GeForce NOW plan; [UNKNOWN] until it is read, and then never blocks anything. */
enum class GfnPlan(val rank: Int) {
    FREE(0),
    PERFORMANCE(1),
    ULTIMATE(2),
    UNKNOWN(-1),
    ;

    val known: Boolean get() = this != UNKNOWN

    /** Can play a title that needs [tier]. An unknown plan is not held against the title. */
    fun covers(tier: GfnTier): Boolean = this == UNKNOWN || rank >= tier.rank

    companion object {
        /**
         * From the `membershipTier` the subscription API sends ("FREE", "PERFORMANCE", "ULTIMATE";
         * the older Priority / RTX 3080 names are mapped to the plan that replaced them). A missing
         * or unrecognised value is [UNKNOWN], never Free.
         */
        fun fromMembershipTier(raw: String?): GfnPlan {
            val text = raw?.trim()?.uppercase().orEmpty()
            return when {
                text.isEmpty() -> UNKNOWN
                text == "FREE" -> FREE
                text.contains("ULTIMATE") || text.contains("3080") -> ULTIMATE
                text.contains("PERFORMANCE") || text.contains("PRIORITY") -> PERFORMANCE
                else -> UNKNOWN
            }
        }
    }
}
