package org.kson.tooling.instancecontext

import org.kson.schema.Applies
import org.kson.schema.SchemaChoice
import org.kson.schema.SchemaNode
import org.kson.schema.Subschema
import org.kson.tooling.navigation.Choice
import org.kson.tooling.navigation.NavigatedSchema
import org.kson.value.KsonBoolean
import org.kson.value.KsonList
import org.kson.value.KsonObject
import org.kson.value.KsonString
import org.kson.value.KsonValue

/**
 * An `if` in [owner], a schema of the value [objectTokens] names, with its `then` and `else`.  [candidates] are the
 * schemas navigation finds at that value, which include the outcomes navigation took at this `if`.
 */
internal class ConditionalRule(
    val owner: NavigatedSchema,
    val objectTokens: List<String>,
    candidates: List<NavigatedSchema>
) {
    private val subschemas = owner.schema.subschemas
    private val condition = subschemas.first { it.applies == Applies.Condition }

    /** The `if` as written */
    val guard: SchemaNode get() = condition.declared
    val then: Subschema? = subschemas.firstOrNull { it.applies == Applies.Then }
    val otherwise: Subschema? = subschemas.firstOrNull { it.applies == Applies.Else }

    /**
     * The choice navigation met at this `if`, which links it to its record, or null where navigation stopped before
     * its outcomes, at an unresolved `$ref`
     */
    val choice: Choice? = candidates.firstNotNullOfOrNull { candidate ->
        candidate.branchTrail.firstOrNull { isAt(it.choice) }?.choice
    }

    /** Whether navigation met this `if` as [choice] */
    fun isAt(choice: Choice): Boolean = choice.depth == objectTokens.size && choice.schemaChoice.anchor === guard.value

    /**
     * Whether the `if`, `then` or `else` names [key] in its properties, required keys or dependencies, directly or
     * through the subschemas that apply to the same value
     */
    fun mentions(key: String): Boolean = listOfNotNull(condition, then, otherwise).any { part ->
        var budget = MENTION_SEARCH_BUDGET
        fun search(schema: SchemaNode): Boolean {
            if (budget-- <= 0) return false
            return schema.names(key) || schema.subschemas.any { it.appliesInPlace() && search(it.resolved) }
        }
        search(part.resolved)
    }

    private fun SchemaNode.names(key: String): Boolean {
        val dependencies = (value.keyword("dependencies") as? KsonObject)?.propertyLookup.orEmpty()
        return subschemas.any { it.applies == Applies.Property(key) } || key in value.requiredKeys() ||
            key in dependencies || dependencies.values.any { key in it.strings() }
    }

    private fun Subschema.appliesInPlace(): Boolean = when (applies) {
        Applies.InPlace, is Applies.Alternative, Applies.Negated, Applies.Condition, Applies.Then, Applies.Else -> true
        else -> false
    }

    private companion object {
        const val MENTION_SEARCH_BUDGET = 64
    }
}

/** Whether [schema] has an `if` with a `then` or an `else`: one without either decides nothing */
internal fun hasConditional(schema: NavigatedSchema): Boolean {
    val applies = schema.schema.subschemas.map { it.applies }
    return Applies.Condition in applies && (Applies.Then in applies || Applies.Else in applies)
}

/** The conditional rules among [candidates], the schemas navigation finds at the value [objectTokens] names */
internal fun rulesAt(objectTokens: List<String>, candidates: List<NavigatedSchema>): List<ConditionalRule> =
    candidates.filter(::hasConditional).map { ConditionalRule(it, objectTokens, candidates) }

/**
 * The conditional rules that decide what applies at [site], closest first: those of its own schemas, those of its
 * object that test or constrain its key, and those whose `then` or `else` navigation passed through to reach it.
 */
internal fun conditionalsAt(site: InstanceSite): List<ConditionalRule> {
    val found = mutableListOf<ConditionalRule>()
    fun add(rule: ConditionalRule) {
        val known = found.any { it.guard.value === rule.guard.value && it.objectTokens.size == rule.objectTokens.size }
        if (!known) found += rule
    }
    rulesAt(site.tokens, site.candidates).forEach(::add)
    site.tokens.lastOrNull()?.let { key ->
        val objectTokens = site.tokens.dropLast(1)
        rulesAt(objectTokens, site.candidatesAt(objectTokens)).filter { it.mentions(key) }.forEach(::add)
    }
    val passedThrough = site.candidates.flatMap { it.branchTrail }.map { it.choice }
        .filter { it.schemaChoice is SchemaChoice.By }
        .fold(emptyList<Choice>()) { kept, choice -> if (kept.any { it.isSameAs(choice) }) kept else kept + choice }
    for (depth in passedThrough.map { it.depth }.distinct().sortedDescending()) {
        val objectTokens = site.tokens.take(depth)
        val owners = rulesAt(objectTokens, site.candidatesAt(objectTokens))
        passedThrough.filter { it.depth == depth }.forEach { choice -> owners.firstOrNull { it.isAt(choice) }?.let(::add) }
    }
    return found
}

/**
 * A condition a guard puts on the value [tokens] names: that it [matches] a schema, or what [phrase] says of it, or,
 * when both are null, only that it is present.  An absent value meets the condition too, unless [required].
 */
internal class Term(
    val tokens: List<String>,
    val required: Boolean,
    val phrase: String? = null,
    val matches: KsonValue? = null
)

/** Guards broken into [Term]s on the values they test, for guards that use no more than `properties` and `required` */
internal class GuardTerms(private val site: InstanceSite, private val text: ReportText) {
    /** The conditions [guard] puts on the values below [prefix], or null when it uses more than that */
    fun of(guard: KsonValue, prefix: List<String>): List<Term>? = termsOf(guard, prefix, depth = 0)

    /** [term] as a phrase, with the value it tests now */
    fun describe(term: Term): String {
        val value = site.valueAt(term.tokens)
        val testsPresence = term.phrase == null && term.matches == null
        val now = when {
            value == null -> "now absent"
            testsPresence -> "now present"
            else -> "now " + text.excerpt(value, 60)
        }
        val condition = term.phrase ?: term.matches?.let { "matches " + text.excerpt(it, 200) } ?: "is present"
        val orAbsent = when {
            term.required || testsPresence -> ""
            term.matches != null -> " or is absent"
            else -> " or absent"
        }
        return "${text.instance(term.tokens)} $condition$orAbsent ($now)"
    }

    /**
     * The instance pointers of the values [terms] test that are absent now and so decide their guard by validation:
     * when it [holds], those an absent value meets; when it fails, those it requires
     */
    fun absentDeciding(terms: List<Term>?, holds: Boolean): List<String> =
        terms.orEmpty().filter { it.required != holds && site.valueAt(it.tokens) == null }
            .map { text.instance(it.tokens) }.distinct()

    /** A clause saying that the values at [absent], instance pointers, are absent */
    fun absentClause(absent: List<String>): String = when (absent.size) {
        1 -> "${absent[0]} is absent"
        2 -> "${absent.joinToString(" and ")} are absent"
        else -> "${absent[0]} and ${absent.size - 1} more tested keys are absent"
    }

    private fun termsOf(guard: KsonValue, prefix: List<String>, depth: Int): List<Term>? {
        if (guard is KsonBoolean) return if (guard.value) emptyList() else null
        val schema = (guard as? KsonObject)?.takeIf { it.propertyLookup.keys.all { key -> key in GUARD_KEYWORDS } }
            ?: return null
        val required = when (val declared = schema.propertyLookup["required"]) {
            null -> emptyList()
            is KsonList -> declared.elements.map { (it as? KsonString)?.value ?: return null }
            else -> return null
        }
        val properties = when (val declared = schema.propertyLookup["properties"]) {
            null -> emptyMap()
            is KsonObject -> declared.propertyLookup
            else -> return null
        }
        return properties.flatMap { (key, condition) -> termsFor(prefix + key, condition, key in required, depth) } +
            required.filter { it !in properties }.map { Term(prefix + it, required = true) }
    }

    private fun termsFor(tokens: List<String>, condition: KsonValue, required: Boolean, depth: Int): List<Term> {
        val phrase = valuePhrase(condition)
        val nested = if (phrase == null && depth < MAX_NESTING) termsOf(condition, tokens, depth + 1) else null
        return when {
            nested != null -> nested + listOfNotNull(Term(tokens, required = true).takeIf { required })
            phrase == null -> listOf(Term(tokens, required, matches = condition))
            phrase.isNotEmpty() -> listOf(Term(tokens, required, phrase))
            required -> listOf(Term(tokens, required = true))
            else -> emptyList()
        }
    }

    /** What [condition] asks of a value, empty when it asks nothing, or null when it is not a `const`, `enum` or `type` */
    private fun valuePhrase(condition: KsonValue): String? {
        if (condition is KsonBoolean && condition.value) return ""
        val schema = condition as? KsonObject ?: return null
        if ((schema.propertyLookup.keys - ANNOTATIONS).any { it !in VALUE_KEYWORDS }) return null
        schema.propertyLookup["const"]?.let { return "is " + JsonText.literal(it) }
        (schema.propertyLookup["enum"] as? KsonList)?.let { return "is one of " + it.elements.joinToString(", ", transform = JsonText::literal) }
        return when (val type = schema.propertyLookup["type"]) {
            is KsonString -> "is of type " + type.value
            is KsonList -> "is of type " + type.elements.joinToString(" or ") { (it as? KsonString)?.value ?: JsonText.literal(it) }
            null -> ""
            else -> null
        }
    }

    private companion object {
        const val MAX_NESTING = 3
        val ANNOTATIONS = setOf("title", "description", "\$comment", "examples", "default")
        val VALUE_KEYWORDS = setOf("const", "enum", "type")
        val GUARD_KEYWORDS = ANNOTATIONS + setOf("properties", "required")
    }
}

internal fun KsonValue.keyword(name: String): KsonValue? = (this as? KsonObject)?.propertyLookup?.get(name)

internal fun KsonValue.requiredKeys(): List<String> = keyword("required")?.strings().orEmpty()

/** The `$ref` of this schema, if it has one that is a string */
internal fun KsonValue.ref(): String? = (keyword("\$ref") as? KsonString)?.value

/** The strings in this value, if it is a list */
internal fun KsonValue.strings(): List<String> = (this as? KsonList)?.elements.orEmpty().mapNotNull { (it as? KsonString)?.value }
