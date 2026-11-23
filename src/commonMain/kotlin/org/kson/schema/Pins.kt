package org.kson.schema

import org.kson.parser.Location
import org.kson.value.KsonObject
import org.kson.value.KsonValue

/**
 * A *pin* is a property a `oneOf` / `anyOf` branch fixes by `const` or `enum` (see [JsonObjectSchema.pinnedProperties]).
 * [Pins] is what a document's pins say about those branches, given as indices into the list.
 */
internal sealed interface Pins {
    /**
     * No branch survives.  [rejected] holds each property all of several branches reject, with every value
     * pinned for it, ordered as the first branch pins them.  It may be empty.
     */
    class None(val rejected: Map<String, Set<KsonValue>>) : Pins

    /** The [branches] the pins pick.  [others] are the other branches that no pin contradicts. */
    class Pinned(val branches: List<Int>, val others: List<Int>) : Pins

    /** The pins pick no branch.  [branches] are those they don't rule out, and [ruledOut] are those they do. */
    class Candidates(val branches: List<Int>, val ruledOut: List<Int>) : Pins

    companion object {
        /**
         * What the pins in [value] decide among [branches].  Every pin counts.  A property whose value lies inside
         * one of [authoring], the locations of half-typed values, is read as absent.
         */
        fun ofAll(branches: List<JsonSchema?>, value: KsonValue, authoring: List<Location> = emptyList()): Pins =
            narrow(branches, value, onlyDiscriminators = false, authoring)

        /**
         * What the pins in [value] decide among [branches].  Only [discriminators] count.  A property whose value lies
         * inside one of [authoring], the locations of half-typed values, is read as absent.
         */
        fun ofDiscriminators(branches: List<JsonSchema?>, value: KsonValue, authoring: List<Location> = emptyList()) =
            narrow(branches, value, onlyDiscriminators = true, authoring)

        private fun narrow(
            branches: List<JsonSchema?>,
            value: KsonValue,
            onlyDiscriminators: Boolean,
            authoring: List<Location>
        ): Pins {
            val document = (value as? KsonObject)?.propertyLookup?.withoutValuesIn(authoring)
            if (document == null || branches.isEmpty()) {
                return Pins.Candidates(branches.indices.toList(), ruledOut = emptyList())
            }
            val allPinsByBranch = branches.map { (it as? JsonObjectSchema)?.pinnedProperties(document.keys).orEmpty() }
            val pinsByBranch = if (onlyDiscriminators) discriminators(branches, allPinsByBranch) else allPinsByBranch

            val contradicted = pinsByBranch.map { branchPins ->
                branchPins.filter { (property, values) -> document.getValue(property) !in values }.keys
            }
            val survivors = branches.indices.filter { contradicted[it].isEmpty() }
            if (survivors.isEmpty()) {
                // a lone branch keeps its own errors, which say more
                val rejected =
                    if (branches.size > 1) contradicted.reduce { shared, next -> shared intersect next } else emptySet()
                return Pins.None(
                    rejected.associateWith { property ->
                        pinsByBranch.flatMapTo(LinkedHashSet()) { it.getValue(property) }
                    }
                )
            }

            val chosen = survivors.filter { branch ->
                pinsByBranch[branch].keys.any { property -> survivors.count { property in pinsByBranch[it] } == 1 }
            }
            return if (chosen.isNotEmpty()) {
                Pins.Pinned(chosen, others = survivors - chosen.toSet())
            } else {
                Pins.Candidates(survivors, ruledOut = branches.indices - survivors.toSet())
            }
        }

        private fun Map<String, KsonValue>.withoutValuesIn(authoring: List<Location>): Map<String, KsonValue> =
            if (authoring.isEmpty()) this else filterValues { value -> authoring.none { value.location in it } }

        /** Keeps the pins that choose a branch: a property several branches pin, or one its branch requires. */
        private fun discriminators(
            branches: List<JsonSchema?>,
            pinsByBranch: List<Map<String, Set<KsonValue>>>
        ): List<Map<String, Set<KsonValue>>> =
            branches.zip(pinsByBranch) { branch, branchPins ->
                val required = (branch as? JsonObjectSchema)?.requiredProperties().orEmpty()
                branchPins.filterKeys { property -> property in required || pinsByBranch.count { property in it } >= 2 }
            }
    }
}
