package org.kson.tooling.instancecontext

import org.kson.schema.Applies
import org.kson.schema.Subschema
import org.kson.tooling.navigation.BranchStep
import org.kson.tooling.navigation.NavigatedSchema
import org.kson.tooling.navigation.allowedAlongTrails
import org.kson.tooling.navigation.isFalseSchema
import org.kson.tooling.navigation.isObjectSchema
import org.kson.value.KsonBoolean
import org.kson.value.KsonList
import org.kson.value.KsonObject
import org.kson.value.KsonString
import org.kson.value.KsonValue

/**
 * The `## Allowed here (JSON insert text)` section.  `Now:` lists what the schemas that apply now allow; then each set
 * of branches not settled now gets an `Under …:` group with what the schemas under those branches add.  Schemas in one
 * group apply together, so alternatives are never merged into one list.  Each line begins with JSON to insert.
 */
internal class AllowedSection(
    private val site: InstanceSite,
    private val text: ReportText,
    private val branches: Branches
) {
    fun lines(): List<String> {
        val groups = groupsByUnsettledSteps()
        val now = groups.firstOrNull { (path, _) -> path.isEmpty() }?.second.orEmpty()
        val under = groups.filter { (path, _) -> path.isNotEmpty() }
        val openRestriction = under.any { (path, schemas) -> path.all(site::isOpen) && schemas.any(::restrictsOtherKeys) }
        val lines = mutableListOf("## Allowed here (JSON insert text)", "Now:")
        lines += when {
            now.isNotEmpty() -> group(now, emptyList(), openRestriction)
            under.isNotEmpty() -> listOf("Nothing applies here regardless of the branches below.")
            else -> listOf("No schema reaches this location.")
        }
        for ((path, schemas) in under) {
            lines += "Under " + path.joinToString(" and ") { "${branches.name(it)} (${branches.state(it, path)})" } + ":"
            lines += group(schemas, path, openRestriction = false)
        }
        return lines
    }

    /** The candidates grouped by the steps of their trails not settled now (see [InstanceSite.unsettled]) */
    private fun groupsByUnsettledSteps(): List<Pair<List<BranchStep>, List<NavigatedSchema>>> {
        val groups = mutableListOf<Pair<List<BranchStep>, MutableList<NavigatedSchema>>>()
        for (schema in site.candidates) {
            val path = site.unsettled(schema)
            val group = groups.firstOrNull { samePath(it.first, path) }?.second
                ?: mutableListOf<NavigatedSchema>().also { groups += path to it }
            group += schema
        }
        return groups
    }

    private fun samePath(first: List<BranchStep>, second: List<BranchStep>): Boolean =
        first.size == second.size && first.zip(second).all { (a, b) -> a.choice.isSameAs(b.choice) && a.branch == b.branch }

    /**
     * The lines for [schemas], which apply together when the branches of [path] are taken, or now when there are
     * none.  Keys and items are what [schemas] declare; values are those that every schema applying along [path]
     * allows.  [openRestriction] says whether open branches may restrict the keys that [schemas] leave free.
     */
    private fun group(schemas: List<NavigatedSchema>, path: List<BranchStep>, openRestriction: Boolean): List<String> {
        schemas.firstOrNull { it.value.isFalseSchema }?.let { return listOf("Nothing: ${text.schemaPointer(it.declaration)} is false.") }
        val now = path.isEmpty()
        val existing = if (now) site.valueAt(site.tokens) else null
        val describesKeys = existing is KsonObject || schemas.any { it.value.isObjectLike() }
        val lines = if (describesKeys) keys(schemas, existing as? KsonObject, now, openRestriction) else mutableListOf()
        lines += values(path)
        lines += schemas.flatMap(::items)
        if (!describesKeys && lines.isEmpty()) lines += "Values: not listed by the schema; see the schemas below."
        return lines
    }

    /**
     * One line per key [schemas] declare or require, and, [now], per key [present] has; then the patterns keys may match
     * and what [schemas] say of other keys
     */
    private fun keys(
        schemas: List<NavigatedSchema>,
        present: KsonObject?,
        now: Boolean,
        openRestriction: Boolean
    ): MutableList<String> {
        val presentKeys = if (now) present?.propertyLookup?.keys.orEmpty() else emptySet()
        val names = (schemas.flatMap { it.propertySubschemas.byName.keys } + schemas.flatMap { it.value.requiredKeys() } +
            presentKeys).distinct()
        val lines = names.take(MAX_KEYS).map { name ->
            val presence = if (!now) null else if (name in presentKeys) "present" else "absent"
            keyLine(name, schemas, presence)
        }.toMutableList()
        if (names.size > MAX_KEYS) lines += "[${names.size - MAX_KEYS} more keys omitted]"
        for (pattern in schemas.flatMap { it.propertySubschemas.byPattern }) {
            val matching = JsonText.string((pattern.applies as Applies.PatternProperty).pattern)
            lines += "Keys matching $matching: ${text.declared(pattern)}: " + text.excerpt(pattern.resolved.value, 200)
        }
        lines += otherKeys(schemas, now, openRestriction)
        return lines
    }

    /** The line for key [name]: its [presence], whether it is required or not allowed, and its declarations */
    private fun keyLine(name: String, schemas: List<NavigatedSchema>, presence: String?): String {
        val required = schemas.any { name in it.value.requiredKeys() }
        val triggers = if (required) emptyList() else schemas.flatMap { triggersRequiring(it, name) }.distinct()
        val status = listOfNotNull(
            presence,
            "required".takeIf { required },
            triggers.takeIf { it.isNotEmpty() }
                ?.let { "required when " + it.joinToString(" or ", transform = JsonText::string) + " is present" },
            schemas.firstNotNullOfOrNull { forbids(it, name) }?.let { "not allowed ($it)" }
        ).ifEmpty { listOf("declared") }
        val declarations = schemas.mapNotNull { schema ->
            schema.propertySubschemas.byName[name]?.firstOrNull()?.takeUnless { it.resolved.value.isFalseSchema }
                ?.let { "${text.declared(it)}: " + text.excerpt(it.resolved.value, 200) }
        }.distinct()
        return "${JsonText.string(name)} — ${status.joinToString(", ")}" +
            if (declarations.isEmpty()) "" else "; " + declarations.joinToString("; ")
    }

    /** The keys whose presence makes [schema]'s array-form `dependencies` require [name] */
    private fun triggersRequiring(schema: NavigatedSchema, name: String): Set<String> =
        (schema.value.keyword("dependencies") as? KsonObject)?.propertyLookup.orEmpty()
            .filterValues { name in it.strings() }.keys

    /**
     * Why [schema] rejects the key [name]: the schema that validates that key is `false`, whether declared for it or
     * as `additionalProperties`
     */
    private fun forbids(schema: NavigatedSchema, name: String): String? {
        val forbidding = schema.propertySubschemas.forProperty(name).firstOrNull { it.resolved.value.isFalseSchema }
            ?: return null
        val where = text.schemaPointer(forbidding.resolved)
        return if (forbidding.applies == Applies.OtherProperties) "additionalProperties false at $where" else "false at $where"
    }

    /** What [schemas] say of keys nothing declares: that they are not allowed, their schema, or, [now], that they are free */
    private fun otherKeys(schemas: List<NavigatedSchema>, now: Boolean, openRestriction: Boolean): List<String> {
        val others = schemas.flatMap { it.propertySubschemas.forOthers }
        val closed = others.firstOrNull { it.resolved.value.isFalseSchema }
        val described = others.filter { it.declared.value !is KsonBoolean }
        return when {
            closed != null -> listOf(
                "Other keys: not allowed (additionalProperties false at ${text.schemaPointer(closed.resolved)})."
            )
            described.isNotEmpty() -> described.map { "Other keys: ${text.declared(it)}: " + text.excerpt(it.resolved.value, 200) }
            !now -> emptyList()
            openRestriction -> listOf("Other keys: allowed by these schemas; the open branches below may restrict them.")
            else -> listOf("Other keys: allowed.")
        }
    }

    /**
     * The values every schema applying along [path] allows together, each with a schema that lists it, or nothing
     * when no schema restricts the value
     */
    private fun values(path: List<BranchStep>): List<String> {
        val along = site.candidates.filter { isAlong(it, path) }
            .map { schema -> schema.copy(branchTrail = schema.branchTrail.map { it.decidedAlong(path) }) }
        val allowed = along.allowedAlongTrails(::offeredValues) ?: return emptyList()
        val listed = along.flatMap { schema -> offeredValues(schema.value).orEmpty().filter { it in allowed }.map { it to schema } }
            .distinctBy { (value, _) -> value }
        if (listed.isEmpty()) return listOf("Values: none satisfies all of these schemas together.")
        return listed.map { (value, source) -> "$value — ${text.schemaPointer(source.schema)}" }
    }

    /**
     * Whether [candidate] applies whenever the branches of [path] are taken: the steps of its trail not settled now
     * begin [path], and it takes no other branch of a choice on [path]
     */
    private fun isAlong(candidate: NavigatedSchema, path: List<BranchStep>): Boolean {
        val unsettled = site.unsettled(candidate)
        return unsettled.size <= path.size && samePath(unsettled, path.take(unsettled.size)) &&
            candidate.branchTrail.none { step -> path.any { it.choice.isSameAs(step.choice) && it.branch != step.branch } }
    }

    /** This step with its choice decided as it is now, or with only its own branch open where [path] takes it */
    private fun BranchStep.decidedAlong(path: List<BranchStep>): BranchStep {
        val open = if (path.any { it.choice.isSameAs(choice) }) listOf(branch) else choice.applying
        return copy(choice = choice.copy(openBranches = open))
    }

    /** `Item` lines for [schema]'s tuple of item schemas and for the items after it, or an `Items` line for every item */
    private fun items(schema: NavigatedSchema): List<String> {
        val subschemas = schema.schema.subschemas
        val tuple = subschemas.mapNotNull { item -> (item.applies as? Applies.Item)?.let { "Item ${it.index}" to item } }
        val following = subschemas.mapNotNull { items ->
            (items.applies as? Applies.ItemsFrom)?.let { (if (it.start == 0) "Items" else "Items after ${it.start - 1}") to items }
        }
        val omitted = if (tuple.size > MAX_TUPLE_ITEMS) listOf("[${tuple.size - MAX_TUPLE_ITEMS} more tuple items omitted]") else emptyList()
        return tuple.take(MAX_TUPLE_ITEMS).map(::itemLine) + omitted + following.map(::itemLine)
    }

    private fun itemLine(item: Pair<String, Subschema>): String {
        val (label, subschema) = item
        return "$label: ${text.declared(subschema)}: " + text.excerpt(subschema.resolved.value, 200)
    }

    private fun restrictsOtherKeys(schema: NavigatedSchema): Boolean =
        schema.propertySubschemas.forOthers.any { (it.declared.value as? KsonBoolean)?.value != true }

    /** Whether this schema says something about an object's keys: an object type, keys, or rules for other keys */
    private fun KsonValue.isObjectLike(): Boolean = (this as? KsonObject)?.let { schema ->
        schema.isObjectSchema() || requiredKeys().isNotEmpty() || OBJECT_KEYWORDS.any { it in schema.propertyLookup }
    } == true

    private companion object {
        const val MAX_KEYS = 64
        const val MAX_TUPLE_ITEMS = 8
        val OBJECT_KEYWORDS = setOf("patternProperties", "additionalProperties", "dependencies")

        /**
         * The values [schema] lists for its value, as JSON: those completion offers, but keeping `1` and `"1"` apart.
         * Null when it lists none, and so doesn't restrict the value.
         */
        fun offeredValues(schema: KsonValue): Set<String>? {
            val value = schema as? KsonObject ?: return null
            if (value.isObjectSchema()) return null
            value.propertyLookup["const"]?.let { return setOf(JsonText.literal(it)) }
            (value.propertyLookup["enum"] as? KsonList)?.let { list -> return list.elements.map(JsonText::literal).toSet().ifEmpty { null } }
            val types = when (val type = value.propertyLookup["type"]) {
                is KsonString -> listOf(type.value)
                is KsonList -> type.elements.mapNotNull { (it as? KsonString)?.value }
                else -> emptyList()
            }
            return buildSet {
                if ("boolean" in types) addAll(listOf("true", "false"))
                if ("null" in types) add("null")
            }.ifEmpty { null }
        }
    }
}
