package org.kson.schema
import org.kson.value.KsonBoolean
import org.kson.value.KsonNumber
import org.kson.value.KsonObject
import org.kson.value.KsonString
import org.kson.value.KsonValue
import org.kson.parser.LoggedMessage
import org.kson.parser.MessageSink
import org.kson.parser.NumberParser
import org.kson.parser.messages.MessageType
import org.kson.uri.UriReference
import org.kson.schema.keywords.*
import org.kson.schema.keywords.Enum
import org.kson.validation.SourceContext
import org.kson.validation.Validator

/** Fallback description used when a schema has no title, description, or recognizable structure to describe. */
private const val GENERIC_OBJECT_SCHEMA_DESCRIPTION = "JSON Object Schema"

/**
 * Base [JsonSchema] type that [KsonValue]s may be validated against.  There is one per value an
 * [IndexedSchemaDocuments] reads as a schema, however many keywords and `$ref`s lead to it.
 */
sealed interface JsonSchema: Validator {
  /** The value this schema was read from */
  val source: KsonValue

  /**
   * The base URI that URI references in this schema resolve against (Draft 7 Core 8.2): its `$id` resolved against
   * the base URI of its parent schema, or of its document for a root schema.  A schema without an `$id`, or with a
   * string `$ref`, has that base URI itself: Draft 7 ignores the keywords beside the `$ref`, `$id` among them.  So
   * does a schema read from a value that is not among the [index's][IndexedSchemaDocuments] schemas, such as one under
   * those keywords.
   */
  val baseUri: UriReference

  /**
   * What is wrong with this schema and with its subschemas, in the order they were read.  The target of a `$ref`
   * is not a subschema: its errors are its own.
   */
  val errors: List<LoggedMessage>

  /**
   * True when [source] is neither an object nor a boolean, or when its `$ref` names nothing.  Validating by it
   * reports nothing.
   */
  val isNoSchema: Boolean

  /**
   * The keywords of this schema, in the order its draft reads them.  Validation applies `type` first and then, if the
   * instance is of a type it allows, the others in this order.
   */
  val keywords: List<Keyword>

  /**
   * The keywords of the properties beside this schema's string `$ref`.  Draft 7 applies only the `$ref` of a schema
   * that has one, so these are not among [keywords] and validation never applies them.
   */
  val keywordsBesideRef: List<Keyword> get() = emptyList()

  /**
   * A guaranteed non-null description for this schema that may be used in user-facing messages.  Should be defaulted
   * to something reasonable (if not as helpful) when the schema provides neither a description nor a title
   */
  fun descriptionWithDefault(): String
  override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext)
}

/**
 * Validates [ksonValue], the value of the property [propertyName], by this schema.  A `type` error of this schema
 * names the property; its subschemas are validated without a property name.
 */
internal fun JsonSchema.validateProperty(
  ksonValue: KsonValue,
  messageSink: MessageSink,
  sourceContext: SourceContext,
  propertyName: String
) = when (this) {
  is JsonObjectSchema -> validate(ksonValue, messageSink, sourceContext, propertyName)
  else -> validate(ksonValue, messageSink, sourceContext)
}

internal fun JsonSchema.isValid(
  ksonValue: KsonValue,
  messageSink: MessageSink,
  sourceContext: SourceContext = SourceContext()
): Boolean {
  val numErrors = messageSink.loggedMessages().size
  validate(ksonValue, messageSink, sourceContext)
  return messageSink.loggedMessages().size == numErrors
}

/**
 * This schema, or null when it [is no schema][JsonSchema.isNoSchema]: validating by that reports nothing, which tells
 * neither that an instance is valid by it nor that it is not.  Only this schema counts, not the end of its `$ref`
 * chain: validating by a schema whose `$ref` leads to what is no schema reports what is wrong there.
 */
internal fun JsonSchema.takeUnlessNoSchema(): JsonSchema? = takeUnless { it.isNoSchema }

/**
 * The main [JsonSchema] object representation
 */
internal class JsonObjectSchema(
    override val source: KsonObject,
    override val baseUri: UriReference,
    override val errors: List<LoggedMessage>,

    override val keywords: List<Keyword>,
    keywordsBesideRef: Lazy<List<Keyword>>
) : JsonSchema {

  override val keywordsBesideRef: List<Keyword> by keywordsBesideRef

  /** The keyword of this schema that is a [K], or null when it has none */
  inline fun <reified K : Keyword> keyword(): K? = keywords.keyword<K>()

  val title: String? get() = keyword<Title>()?.value
  val description: String? get() = keyword<Description>()?.value

  /** The `$ref` of this schema, then its only keyword: Draft 7 applies only the `$ref` of a schema that has one */
  internal val ref: Ref? get() = keyword<Ref>()

  /**
   * The only keyword of this schema that constrains the instance, leaving `type` aside: its one assertion or
   * applicator.  An applicator that [constrains nothing][constrainsNothing] does not count.  Null when the schema
   * has no such keyword or several.
   */
  private val soleConstraint: Keyword? =
    keywords.singleOrNull { ((it is Assertion && it !is Type) || it is Applicator) && !it.constrainsNothing() }

  /** Whether this keyword constrains nothing because its one schema, or the condition of an `if`, is no schema */
  private fun Keyword.constrainsNothing(): Boolean = when (this) {
    is SingleSchemaApplicator -> schema.isNoSchema
    is If -> condition.isNoSchema
    else -> false
  }

  override val isNoSchema: Boolean get() = ref?.unresolvedRef != null

  override fun descriptionWithDefault(): String {
    return description ?: title ?: synthesizeDescription() ?: GENERIC_OBJECT_SCHEMA_DESCRIPTION
  }

  /** A description from the structure of a lone `$ref` or combinator, or `null` when too generic to name. */
  private fun synthesizeDescription(): String? {
    return when (val sole = soleConstraint) {
      is Ref -> sole.refShortName()
      is OneOf -> combinatorDescription("one of", sole.branches)
      is AnyOf -> combinatorDescription("any of", sole.branches)
      is AllOf -> combinatorDescription("all of", sole.members)
      else -> null
    }
  }

  /** `null` as soon as any branch is anonymous: a partial list would read as the only allowed shapes. */
  private fun combinatorDescription(prefix: String, declared: List<JsonSchema>): String? {
    val branches = declared.filterNot { it.isNoSchema }
    if (branches.isEmpty()) return null
    val names = branches.map { branchName(it) ?: return null }
    return "$prefix: ${names.joinToString(", ")}"
  }

  private fun branchName(branch: JsonSchema): String? {
    if (branch !is JsonObjectSchema) return null
    branch.title?.let { return it }
    return branch.ref?.refShortName()
  }

  /**
   * This schema plus the target of a lone `$ref` and each `allOf` member, transitively: all of them
   * constrain the same document.  Property schemas aren't followed, so a self-referential
   * `child: { $ref: node }` can't recurse, and a `$ref` to a target already followed on the way to it is skipped,
   * so neither can a `$ref` cycle.  A schema reached along several `allOf`/`$ref` paths is
   * visited once per path, which only gets expensive in schemas nobody writes.
   */
  private fun compositionSources(): List<JsonObjectSchema> {
    val sources = mutableListOf<JsonObjectSchema>()
    val pending = ArrayDeque(listOf(this to emptyList<JsonSchema>()))
    while (pending.isNotEmpty()) {
      val (schema, followedTargets) = pending.removeFirst()
      sources.add(schema)
      val target = schema.ref?.chainEnd()
      if (target is JsonObjectSchema && followedTargets.none { it === target }) {
        pending.add(target to followedTargets + target)
      }
      schema.keyword<AllOf>()?.members.orEmpty().filterIsInstance<JsonObjectSchema>().filterNot { it.isNoSchema }
        .mapTo(pending) { it to followedTargets }
    }
    return sources
  }

  /**
   * Those of the [present] properties that `const` or `enum` fixes to a value set, directly or through a lone
   * `$ref`, across every [compositionSources] schema.  A property several of them pin is pinned to the
   * intersection, which may be empty.
   */
  internal fun pinnedProperties(present: Set<String>): Map<String, Set<KsonValue>> {
    val pins = mutableMapOf<String, Set<KsonValue>>()
    compositionSources().forEach { source ->
      source.ownPinnedProperties(present).forEach { (property, values) ->
        pins[property] = pins[property]?.intersect(values) ?: values
      }
    }
    return pins
  }

  /** The properties required across every [compositionSources] schema. */
  internal fun requiredProperties(): Set<String> =
    compositionSources().flatMapTo(mutableSetOf()) { it.ownRequiredProperties() }

  /** The properties required or declared across every [compositionSources] schema. */
  internal fun knownProperties(): Set<String> =
    compositionSources().flatMapTo(mutableSetOf()) { source ->
      source.ownRequiredProperties() + source.ownPropertySchemas().keys.map { it.value }
    }

  private fun ownPinnedProperties(present: Set<String>): Map<String, Set<KsonValue>> =
    ownPropertySchemas().filterKeys { it.value in present }.mapNotNull { (name, propertySchema) ->
      (propertySchema as? JsonObjectSchema)?.pinnedValues()?.let { name.value to it }
    }.toMap()

  /**
   * The values the instance is restricted to when `const` or `enum` is this schema's [soleConstraint], or a `$ref`
   * to such a schema is.  Null when it is restricted to no such set.
   */
  internal fun pinnedValues(): Set<KsonValue>? = when (val sole = soleConstraint) {
    is Const -> setOf(sole.value)
    is Enum -> sole.values.toSet()
    is Ref -> (sole.chainEnd() as? JsonObjectSchema)?.pinnedValues()
    else -> null
  }

  private fun ownRequiredProperties(): Set<String> =
    keyword<Required>()?.required?.mapTo(mutableSetOf()) { it.value } ?: emptySet()

  private fun ownPropertySchemas(): Map<KsonString, JsonSchema> = keyword<Properties>()?.byName ?: emptyMap()

  override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) =
    validate(ksonValue, messageSink, sourceContext, propertyName = null)

  internal fun validate(
    ksonValue: KsonValue,
    messageSink: MessageSink,
    sourceContext: SourceContext,
    propertyName: String?
  ) {
    if (isNoSchema) return
    val type = keyword<Type>()
    if (type != null && !type.validate(ksonValue, messageSink, propertyName)) {
      // the wrong type: nothing else can meaningfully be checked
      return
    }

    keywords.forEach { keyword ->
      if (keyword !== type) keyword.validate(ksonValue, messageSink, sourceContext)
    }
  }
}

/**
 * The most basic valid JsonSchema: `true` accepts all Json, `false` accepts none.
 */
internal class JsonBooleanSchema(
  override val source: KsonBoolean,
  override val baseUri: UriReference
) : JsonSchema {
  val valid: Boolean get() = source.value
  override val errors: List<LoggedMessage> get() = emptyList()
  override val isNoSchema: Boolean get() = false
  override val keywords: List<Keyword> get() = emptyList()

  override fun descriptionWithDefault() = if (valid) "This schema accepts all JSON as valid" else "This schema rejects all JSON as invalid"
  override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
    if (valid) {
      return
    } else {
      messageSink.error(ksonValue.location, MessageType.SCHEMA_FALSE_SCHEMA_ERROR.create())
    }
  }
}

/** A value where a schema is expected that is neither an object nor a boolean */
internal class MalformedSchema(
  override val source: KsonValue,
  override val baseUri: UriReference
) : JsonSchema {
  override val errors: List<LoggedMessage> =
    listOf(LoggedMessage(source.location, MessageType.SCHEMA_OBJECT_OR_BOOLEAN.create()))
  override val isNoSchema: Boolean get() = true
  override val keywords: List<Keyword> get() = emptyList()

  override fun descriptionWithDefault() = GENERIC_OBJECT_SCHEMA_DESCRIPTION
  override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) = Unit
}

/** The integer [ksonNumber] denotes, or `null`: JSON Schema counts a decimal like `1.0` as an integer. */
internal fun asSchemaInteger(ksonNumber: KsonNumber): Long? {
  return when (ksonNumber.value) {
    is NumberParser.ParsedNumber.Integer -> ksonNumber.value.value
    is NumberParser.ParsedNumber.Decimal -> {
      if (ksonNumber.value.asString.matches(allZerosDecimalRegex)) {
        ksonNumber.value.value.toLong()
      } else {
        null
      }
    }
  }
}

private val allZerosDecimalRegex = Regex(".*\\.0*")
