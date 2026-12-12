package com.xstreaming.catalog

/**
 * Diagnostic only: which GeForce NOW GraphQL fields tell "Install to Play" from "Ready to Play",
 * and which titles need a paid membership. The extended browse selection below is sent first;
 * if NVIDIA rejects it the original selection is used, so this can never break the catalog.
 * The log lines it produces (tag [TAG]) show the values the account really sees.
 */
internal object GfnCatalogFieldDiag {
    const val TAG = "gfn-catalog-fields"

    /** What the browse query asks for per app (game level), on top of the original selection. */
    const val GAME_FIELDS_EXTENDED =
        "gfn { playType playabilityState minimumMembershipTierLabel catalogSkuStrings { SKU_BASED_TAG SKU_BASED_PLAYABILITY_TEXT } }"
    const val GAME_FIELDS_ORIGINAL = "gfn { playType playabilityState }"

    /** Per variant, on top of the original `gfn { library { status subscription } }`. */
    const val VARIANT_FIELDS_EXTENDED = "gfn { status library { status installed playStatus subscription } }"
    const val VARIANT_FIELDS_ORIGINAL = "gfn { library { status subscription } }"

    private const val ABSENT = "(absent)"
    private const val MAX_VALUE_CHARS = 60
    private const val MAX_DISTINCT = 40
    private const val EXAMPLES = 3
    private const val MAX_LINE_CHARS = 1400

    /**
     * Whether a page answer from the EXTENDED query is unusable, so the original query should be
     * asked instead: a transport failure (null), or GraphQL errors without any app data
     * (a validation error answers 400, or 200 with `errors` and no `data.apps`).
     */
    @Suppress("UNCHECKED_CAST")
    fun needsFallback(payload: Map<String, Any?>?): Boolean {
        if (payload == null) return true
        val apps = (payload["data"] as? Map<String, Any?>)?.get("apps")
        if (apps is Map<*, *>) return false
        return payload["errors"] != null || apps == null
    }

    /** In-memory, per process: once the extended selection was refused it is not tried again. */
    class Gate {
        @Volatile var extendedRefused = false
    }

    /**
     * One page: the extended query first (unless refused before), then the original one. [extended]
     * and [original] return the parsed JSON body, or null on any failure, and may throw: a throw of
     * the extended query counts as a refusal. The original query's result (or throw) is final.
     */
    suspend fun fetchWithFallback(
        gate: Gate,
        extended: suspend () -> Map<String, Any?>?,
        original: suspend () -> Map<String, Any?>,
    ): Map<String, Any?> {
        if (!gate.extendedRefused) {
            val payload = try {
                extended()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (!needsFallback(payload)) return payload!!
            val plain = original()
            // The original worked where the extended one did not: the extra fields are the problem.
            gate.extendedRefused = true
            return plain
        }
        return original()
    }

    /** Collects the values of the diagnostic fields over the whole crawl. */
    class Stats {
        private val fields = linkedMapOf(
            "playType" to Counter(),
            "playabilityState" to Counter(),
            "minimumMembershipTierLabel" to Counter(),
            "SKU_BASED_TAG" to Counter(),
            "SKU_BASED_PLAYABILITY_TEXT" to Counter(),
            "variant.gfn.status" to Counter(),
            "library.playStatus" to Counter(),
            "library.installed" to Counter(),
            "library.status" to Counter(),
        )
        private val tierByTag = Counter()
        private var apps = 0
        private var variants = 0
        private var extendedSeen = 0

        @Suppress("UNCHECKED_CAST")
        fun add(app: Map<String, Any?>) {
            apps++
            val title = (app["title"] as? String)?.trim().orEmpty()
            val gfn = app["gfn"] as? Map<String, Any?>
            val sku = gfn?.get("catalogSkuStrings") as? Map<String, Any?>
            val appVariants = (app["variants"] as? List<*>)?.filterIsInstance<Map<String, Any?>>().orEmpty()
            val store = appVariants.firstNotNullOfOrNull { it["appStore"] as? String }.orEmpty()
            val label = if (store.isEmpty()) title else "$title ($store)"

            val playType = text(gfn?.get("playType"))
            val playability = text(gfn?.get("playabilityState"))
            val tier = text(gfn?.get("minimumMembershipTierLabel"))
            val tag = text(sku?.get("SKU_BASED_TAG"))
            val tagText = text(sku?.get("SKU_BASED_PLAYABILITY_TEXT"))
            if (gfn?.containsKey("minimumMembershipTierLabel") == true || sku != null) extendedSeen++
            fields.getValue("playType").add(playType, label)
            fields.getValue("playabilityState").add(playability, label)
            fields.getValue("minimumMembershipTierLabel").add(tier, label)
            fields.getValue("SKU_BASED_TAG").add(tag, label)
            fields.getValue("SKU_BASED_PLAYABILITY_TEXT").add(tagText, label)
            tierByTag.add("$tier | $tag", label)

            for (variant in appVariants) {
                variants++
                val vGfn = variant["gfn"] as? Map<String, Any?>
                val library = vGfn?.get("library") as? Map<String, Any?>
                fields.getValue("variant.gfn.status").add(text(vGfn?.get("status")), label)
                fields.getValue("library.status").add(text(library?.get("status")), label)
                fields.getValue("library.playStatus").add(text(library?.get("playStatus")), label)
                fields.getValue("library.installed").add(text(library?.get("installed")), label)
            }
        }

        /** The log lines ([TAG] is the log tag): counts per value, a cross-tab, and example titles. */
        fun lines(): List<String> {
            val out = mutableListOf<String>()
            out += "apps=$apps variants=$variants extendedFieldsSeenOnApps=$extendedSeen"
            for ((name, counter) in fields) out += chunk("$name: ", counter.countsText())
            out += chunk("tier | skuTag: ", tierByTag.countsText())
            for (name in listOf("playType", "minimumMembershipTierLabel", "SKU_BASED_TAG")) {
                out += chunk("examples $name: ", fields.getValue(name).examplesText())
            }
            return out
        }

        private fun chunk(prefix: String, body: String): List<String> {
            if (prefix.length + body.length <= MAX_LINE_CHARS) return listOf(prefix + body)
            val parts = mutableListOf<String>()
            var rest = body
            var first = true
            while (rest.isNotEmpty()) {
                val room = MAX_LINE_CHARS - prefix.length
                var cut = minOf(room, rest.length)
                if (cut < rest.length) {
                    val at = rest.lastIndexOf("; ", cut)
                    if (at > 0) cut = at + 1
                }
                parts += (if (first) prefix else "$prefix(cont) ") + rest.substring(0, cut).trim()
                rest = rest.substring(cut).trimStart()
                first = false
            }
            return parts
        }

        private fun text(value: Any?): String = when (value) {
            null -> ABSENT
            is String -> value.ifEmpty { "(empty)" }.take(MAX_VALUE_CHARS)
            is Boolean, is Number -> value.toString()
            else -> value.toString().take(MAX_VALUE_CHARS)
        }
    }

    private class Counter {
        private val counts = LinkedHashMap<String, Int>()
        private val examples = LinkedHashMap<String, MutableList<String>>()

        fun add(value: String, example: String) {
            counts[value] = (counts[value] ?: 0) + 1
            val list = examples.getOrPut(value) { mutableListOf() }
            if (list.size < EXAMPLES && example.isNotEmpty()) list += example
        }

        fun countsText(): String {
            val sorted = counts.entries.sortedByDescending { it.value }
            val shown = sorted.take(MAX_DISTINCT).joinToString("; ") { "${it.key}=${it.value}" }
            val more = sorted.size - MAX_DISTINCT
            return if (more > 0) "$shown; (+$more more)" else shown
        }

        fun examplesText(): String =
            counts.entries.sortedByDescending { it.value }.take(MAX_DISTINCT)
                .joinToString("; ") { "${it.key}: ${examples[it.key].orEmpty().joinToString(", ")}" }
    }
}
