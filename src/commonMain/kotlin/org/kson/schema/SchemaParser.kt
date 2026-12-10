package org.kson.schema

import org.kson.parser.*
import org.kson.parser.messages.MessageType.*
import org.kson.schema.validators.*
import org.kson.uri.UriReference
import org.kson.value.*

/**
 * Reads JSON Schemas into our JsonSchema model.
 */
internal object SchemaParser {
    /**
     * The schema at the root of [indexedDocuments], or null when it [is no schema][JsonSchema.isNoSchema].
     * Reports its [errors][JsonSchema.errors] to [messageSink].
     */
    fun parseSchemaRoot(indexedDocuments: IndexedSchemaDocuments, messageSink: MessageSink): JsonSchema? {
        val root = indexedDocuments.rootSchema
        root.errors.forEach { messageSink.error(it.location, it.message) }
        return root.takeUnless { it.isNoSchema }
    }

    /**
     * Reads the value at [place] as a schema.  Reading never fails: whatever is wrong becomes one of the schema's
     * [errors][JsonSchema.errors].  Each call reads a new schema; [IndexedSchemaDocuments.schemaAt] keeps one per
     * place.
     */
    fun read(place: SchemaPlace, indexedDocuments: IndexedSchemaDocuments): JsonSchema {
        val value = checkNotNull(indexedDocuments.valueAt(place))
        val baseUri = indexedDocuments.baseUriOf(place)
        return when (value) {
            is KsonBoolean -> JsonBooleanSchema(value.value)
            is KsonObject -> ObjectSchemaReader(place, value, baseUri, indexedDocuments).read()
            else -> MalformedSchema(value)
        }
    }

    /** Reports why [unresolvedRef] couldn't be followed */
    internal fun reportUnresolvedRef(unresolvedRef: UnresolvedRef, messageSink: MessageSink) {
        val ref = unresolvedRef.ref
        val message = when (unresolvedRef) {
            is UnresolvedRef.MissingTarget -> when (val failure = unresolvedRef.failure) {
                is RefResolution.NotFound -> SCHEMA_REF_RESOLUTION_FAILED.create(ref.value)
                is RefResolution.MalformedPointer -> failure.message
            }
            is UnresolvedRef.Cycle -> SCHEMA_REF_CYCLE.create(ref.value)
        }
        messageSink.error(ref.location, message)
    }
}

/**
 * Reads the object [schemaObject] at [place], read under [baseUri].  What it finds wrong, and what its subschemas'
 * readers found, go to [messageSink] in the order they are read.
 */
private class ObjectSchemaReader(
    private val place: SchemaPlace,
    schemaObject: KsonObject,
    private val baseUri: UriReference,
    private val indexedDocuments: IndexedSchemaDocuments
) {
    private val schemaProperties = schemaObject.propertyLookup
    private val messageSink = MessageSink()

    fun read(): JsonSchema {
        when (val ref = schemaProperties[$$"$ref"]) {
            is KsonString -> return readRef(ref)
            null -> Unit
            else -> messageSink.error(ref.location, SCHEMA_STRING_REQUIRED.create($$"$ref"))
        }

        return readKeywords()
    }

    private fun readKeywords(): JsonObjectSchema {
        reportNonStringId()

        val metadata = parseMetadata()
        val typeValidator = parseTypeValidator()

        // Order here drives the order errors land in messageSink; preserve it.
        val validators = buildList {
            addIfNotNull(parseNumericValidator("minimum", ::MinimumValidator))
            addIfNotNull(parseNumericValidator("maximum", ::MaximumValidator))
            addIfNotNull(parseNumericValidator("multipleOf", ::MultipleOfValidator))
            addIfNotNull(parseNumericValidator("exclusiveMinimum", ::ExclusiveMinimumValidator))
            addIfNotNull(parseNumericValidator("exclusiveMaximum", ::ExclusiveMaximumValidator))

            addIfNotNull(parseIntegerValidator("minLength", ::MinLengthValidator))
            addIfNotNull(parseIntegerValidator("maxLength", ::MaxLengthValidator))

            addIfNotNull(parsePatternValidator())

            addIfNotNull(parseEnumValidator())

            addIfNotNull(parseItemsValidator())

            addIfNotNull(parseSubSchemaValidator("contains", ::ContainsValidator))

            addIfNotNull(parseIntegerValidator("minItems", ::MinItemsValidator))
            addIfNotNull(parseIntegerValidator("maxItems", ::MaxItemsValidator))

            addIfNotNull(parseUniqueItemsValidator())

            addIfNotNull(parsePropertyValidators(metadata.title))

            addIfNotNull(parseRequiredValidator())

            addIfNotNull(parseIntegerValidator("minProperties", ::MinPropertiesValidator))
            addIfNotNull(parseIntegerValidator("maxProperties", ::MaxPropertiesValidator))

            addIfNotNull(schemaProperties["const"]?.let(::ConstValidator))

            addIfNotNull(parseSchemaListValidator("allOf", ::AllOfValidator))
            addIfNotNull(parseSchemaListValidator("anyOf", ::AnyOfValidator))
            addIfNotNull(parseSchemaListValidator("oneOf", ::OneOfValidator))

            addIfNotNull(parseSubSchemaValidator("not", ::NotValidator))

            addIfNotNull(parseIfThenElseValidator())

            addIfNotNull(parseDependenciesValidator())

            addIfNotNull(parseSubSchemaValidator("propertyNames", ::PropertyNamesValidator))
        }

        return JsonObjectSchema(
            messageSink.loggedMessages(),
            metadata.title, metadata.description, metadata.comment,
            metadata.default, metadata.definitions,
            typeValidator, validators
        )
    }

    /**
     * The schema at [tokens] below this one.  Its errors become this schema's, in the order this schema reads its
     * subschemas.
     */
    private fun subschema(vararg tokens: String): JsonSchema {
        val schema = indexedDocuments.schemaAt(place.below(tokens.toList()))
        schema.errors.forEach { messageSink.error(it.location, it.message) }
        return schema
    }

    /**
     * A schema with a string `$ref`, which is its only keyword: Draft 7 ignores the keywords beside it, so they
     * are not read.
     */
    private fun readRef(ref: KsonString): JsonSchema {
        val refValidator = RefValidator(ref, baseUri, indexedDocuments)
        refValidator.unresolvedRef?.let { SchemaParser.reportUnresolvedRef(it, messageSink) }
        return JsonObjectSchema(
            messageSink.loggedMessages(),
            null, null, null, null, null, null, listOf(refValidator)
        )
    }

    /**
     * Parses a keyword whose value must be a JSON number into a validator built by [factory].
     * Reports [SCHEMA_NUMBER_REQUIRED] when the keyword is present but not a [KsonNumber].
     */
    private inline fun parseNumericValidator(
        key: String,
        factory: (Double) -> JsonSchemaValidator,
    ): JsonSchemaValidator? {
        val value = schemaProperties[key] ?: return null
        if (value !is KsonNumber) {
            messageSink.error(value.location, SCHEMA_NUMBER_REQUIRED.create(key))
            return null
        }
        return factory(value.value.asDouble)
    }

    /**
     * Parses a keyword whose value must be a schema integer (see [asSchemaInteger]) into a validator
     * built by [factory]. Reports [SCHEMA_INTEGER_REQUIRED] when the keyword is present but not a
     * [KsonNumber]; silently skips when the number exists but is not representable as an integer
     * (matching the original inline behavior).
     */
    private inline fun parseIntegerValidator(
        key: String,
        factory: (Long) -> JsonSchemaValidator,
    ): JsonSchemaValidator? {
        val value = schemaProperties[key] ?: return null
        if (value !is KsonNumber) {
            messageSink.error(value.location, SCHEMA_INTEGER_REQUIRED.create(key))
            return null
        }
        return asSchemaInteger(value)?.let(factory)
    }

    /**
     * Parses a keyword whose value is a single sub-schema (e.g. `contains`, `not`,
     * `propertyNames`) into a validator built by [factory].
     */
    private inline fun parseSubSchemaValidator(
        key: String,
        factory: (JsonSchema) -> JsonSchemaValidator,
    ): JsonSchemaValidator? {
        if (key !in schemaProperties) return null
        return factory(subschema(key))
    }

    /**
     * Parses a keyword whose value must be a list of sub-schemas (e.g. `allOf`, `anyOf`, `oneOf`)
     * into a validator built by [factory], which gets the schema of every element. Reports
     * [SCHEMA_ARRAY_REQUIRED] when the keyword is present but not a [KsonList].
     */
    private fun parseSchemaListValidator(
        key: String,
        factory: (List<JsonSchema>) -> JsonSchemaValidator,
    ): JsonSchemaValidator? {
        val value = schemaProperties[key] ?: return null
        if (value !is KsonList) {
            messageSink.error(value.location, SCHEMA_ARRAY_REQUIRED.create(key))
            return null
        }
        return factory(value.elements.indices.map { subschema(key, it.toString()) })
    }

    /**
     * The user-facing and nav metadata keywords parsed once at the top of a schema object.
     * Grouped to keep [read] focused on validator assembly.
     */
    private data class SchemaMetadata(
        val title: String?,
        val description: String?,
        val comment: String?,
        val default: KsonValue?,
        val definitions: Map<KsonString, JsonSchema>?,
    )

    /**
     * Parses `title`, `description`, `$comment`, `default`, and `definitions`. `title` accepts
     * only [KsonString]; `description` and `$comment` additionally accept [EmbedBlock].
     * `definitions` reads each sub-schema.
     */
    private fun parseMetadata(): SchemaMetadata {
        val title = schemaProperties["title"]?.let { titleValue ->
            if (titleValue is KsonString) {
                titleValue.value
            } else {
                messageSink.error(titleValue.location, SCHEMA_STRING_REQUIRED.create("title"))
                null
            }
        }
        val description = parseStringOrEmbedBlock("description")
        val comment = parseStringOrEmbedBlock($$"$comment")
        val default = schemaProperties["default"]
        val definitions = schemaProperties["definitions"]?.let { definitionsValue ->
            if (definitionsValue is KsonObject) {
                definitionsValue.propertyMap.entries.associate { (name, value) ->
                    value.propName to subschema("definitions", name)
                }
            } else {
                messageSink.error(definitionsValue.location, SCHEMA_OBJECT_REQUIRED.create("definitions"))
                null
            }
        }
        return SchemaMetadata(title, description, comment, default, definitions)
    }

    /**
     * Parses a keyword whose value may be either a [KsonString] or an [EmbedBlock], returning the
     * raw string content. Reports [SCHEMA_STRING_OR_EMBED_BLOCK_REQUIRED] for any other type.
     */
    private fun parseStringOrEmbedBlock(key: String): String? {
        val value = schemaProperties[key] ?: return null
        return when (value) {
            is KsonString -> value.value
            is EmbedBlock -> value.embedContent.value
            else -> {
                messageSink.error(value.location, SCHEMA_STRING_OR_EMBED_BLOCK_REQUIRED.create(key))
                null
            }
        }
    }

    /**
     * Parses the `type` keyword. Supports a single type string or an array of type strings; any
     * non-string array entry is reported as [SCHEMA_TYPE_ARRAY_ENTRY_ERROR], any non-string/array
     * value as [SCHEMA_TYPE_TYPE_ERROR].
     */
    private fun parseTypeValidator(): TypeValidator? {
        val typeValue = schemaProperties["type"] ?: return null
        return when (typeValue) {
            is KsonString -> TypeValidator(typeValue.value)
            is KsonList -> {
                val typeArrayEntries = ArrayList<String>()
                for (element in typeValue.elements) {
                    if (element is KsonString) {
                        typeArrayEntries.add(element.value)
                    } else {
                        messageSink.error(element.location, SCHEMA_TYPE_ARRAY_ENTRY_ERROR.create())
                    }
                }
                TypeValidator(typeArrayEntries)
            }
            else -> {
                messageSink.error(typeValue.location, SCHEMA_TYPE_TYPE_ERROR.create())
                null
            }
        }
    }

    /**
     * Parses the `properties` / `patternProperties` / `additionalProperties` cluster. These three
     * keywords coordinate to produce at most one [PropertiesValidator]. Returns `null` when none of
     * the three keywords are present. When `additionalProperties` is a boolean, the schema's [title],
     * declared property names, and `patternProperties` patterns are forwarded to
     * [AdditionalPropertiesBooleanValidator] so its error can describe what is allowed.
     */
    private fun parsePropertyValidators(title: String?): JsonSchemaValidator? {
        val propertySchemas = schemaProperties["properties"]?.let { properties ->
            if (properties is KsonObject) {
                properties.propertyMap.entries.associate { (name, value) ->
                    value.propName to subschema("properties", name)
                }
            } else {
                messageSink.error(properties.location, SCHEMA_OBJECT_REQUIRED.create("properties"))
                null
            }
        }

        val compiledPatterns = schemaProperties["patternProperties"]?.let { patternProperties ->
            if (patternProperties is KsonObject) {
                val validEntries = mutableListOf<CompiledPatternSchema>()
                for ((pattern, prop) in patternProperties.propertyMap.entries) {
                    runCatching { Regex(pattern) }
                        .onSuccess { regex ->
                            validEntries.add(CompiledPatternSchema(regex, subschema("patternProperties", pattern)))
                        }
                        .onFailure { messageSink.error(prop.propName.location, SCHEMA_INVALID_REGEX.create("patternProperties", pattern)) }
                }
                validEntries
            } else {
                messageSink.error(patternProperties.location, SCHEMA_OBJECT_REQUIRED.create("patternProperties"))
                null
            }
        }

        val additionalPropertiesValidator = schemaProperties["additionalProperties"]?.let {
            when (val schema = subschema("additionalProperties")) {
                is JsonBooleanSchema -> AdditionalPropertiesBooleanValidator(
                    schema.valid,
                    title,
                    propertySchemas.orEmpty().keys.map { it.value },
                    compiledPatterns.orEmpty().map { it.regex.pattern })
                else -> AdditionalPropertiesSchemaValidator(schema)
            }
        }

        return if (propertySchemas != null || compiledPatterns != null || additionalPropertiesValidator != null) {
            PropertiesValidator(propertySchemas, compiledPatterns, additionalPropertiesValidator)
        } else {
            null
        }
    }

    /**
     * Parses the `pattern` keyword. The value must be a [KsonString] containing a valid regex.
     * An invalid regex is reported as [SCHEMA_INVALID_REGEX]; a non-string value as
     * [SCHEMA_STRING_REQUIRED].
     */
    private fun parsePatternValidator(): JsonSchemaValidator? {
        val pattern = schemaProperties["pattern"] ?: return null
        if (pattern !is KsonString) {
            messageSink.error(pattern.location, SCHEMA_STRING_REQUIRED.create("pattern"))
            return null
        }
        return runCatching { Regex(pattern.value) }
            .onFailure { messageSink.error(pattern.location, SCHEMA_INVALID_REGEX.create("pattern", pattern.value)) }
            .getOrNull()
            ?.let(::PatternValidator)
    }

    /**
     * Parses the `enum` keyword. The value must be a [KsonList]; non-list values are reported as
     * [SCHEMA_ARRAY_REQUIRED].
     */
    private fun parseEnumValidator(): JsonSchemaValidator? {
        val enum = schemaProperties["enum"] ?: return null
        if (enum !is KsonList) {
            messageSink.error(enum.location, SCHEMA_ARRAY_REQUIRED.create("enum"))
            return null
        }
        return EnumValidator(enum)
    }

    /**
     * Parses the `uniqueItems` keyword. The value must be a [KsonBoolean]; non-boolean values are
     * reported as [SCHEMA_BOOLEAN_REQUIRED].
     */
    private fun parseUniqueItemsValidator(): JsonSchemaValidator? {
        val uniqueItems = schemaProperties["uniqueItems"] ?: return null
        if (uniqueItems !is KsonBoolean) {
            messageSink.error(uniqueItems.location, SCHEMA_BOOLEAN_REQUIRED.create("uniqueItems"))
            return null
        }
        return UniqueItemsValidator(uniqueItems.value)
    }

    /**
     * Parses the `items` keyword. A [KsonList] value defines a tuple schema; any other value is
     * treated as a single schema applied to every item. Both paths pair with `additionalItems`
     * via [parseAdditionalItemsValidator] to build one [ItemsValidator].
     */
    private fun parseItemsValidator(): JsonSchemaValidator? {
        val itemsValue = schemaProperties["items"] ?: return null
        if (itemsValue is KsonList) {
            val tupleSchemas = itemsValue.elements.indices.map { subschema("items", it.toString()) }
            val additionalItems = parseAdditionalItemsValidator(tupleSchemas.size)
            return ItemsValidator(LeadingItemsTupleValidator(tupleSchemas), additionalItems)
        }
        val itemsSchema = subschema("items")
        // `additionalItems` is not read beside an `items` value that is no schema
        val additionalItems = if (itemsSchema.isNoSchema) null else parseAdditionalItemsValidator(0)
        return ItemsValidator(LeadingItemsSchemaValidator(itemsSchema), additionalItems)
    }

    /**
     * Parses the `required` keyword. The value must be a [KsonList] of [KsonString] property
     * names; non-string entries are reported as [SCHEMA_STRING_ARRAY_ENTRY_ERROR], a non-list
     * value as [SCHEMA_ARRAY_REQUIRED].
     */
    private fun parseRequiredValidator(): JsonSchemaValidator? {
        val required = schemaProperties["required"] ?: return null
        if (required !is KsonList) {
            messageSink.error(required.location, SCHEMA_ARRAY_REQUIRED.create("required"))
            return null
        }
        val requiredArrayEntries = ArrayList<KsonString>()
        for (element in required.elements) {
            if (element is KsonString) {
                requiredArrayEntries.add(element)
            } else {
                messageSink.error(element.location, SCHEMA_STRING_ARRAY_ENTRY_ERROR.create("required"))
            }
        }
        return RequiredValidator(requiredArrayEntries)
    }

    /**
     * Parses the coordinated `if` / `then` / `else` trio. A missing `if` short-circuits (no validator is
     * added); `then` and `else` are optional and may be absent.
     */
    private fun parseIfThenElseValidator(): JsonSchemaValidator? {
        if ("if" !in schemaProperties) return null
        val ifSchema = subschema("if")
        val thenSchema = if ("then" in schemaProperties) subschema("then") else null
        val elseSchema = if ("else" in schemaProperties) subschema("else") else null
        return IfValidator(ifSchema, thenSchema, elseSchema)
    }

    /**
     * Parses the `dependencies` keyword. Each entry in the dependencies object is either a list of
     * property names (array form) or a sub-schema; non-string entries in the array form are
     * reported as [SCHEMA_DEPENDENCIES_ARRAY_STRING_REQUIRED]. A non-object `dependencies` value
     * is reported as [SCHEMA_OBJECT_REQUIRED].
     */
    private fun parseDependenciesValidator(): JsonSchemaValidator? {
        val dependencies = schemaProperties["dependencies"] ?: return null
        if (dependencies !is KsonObject) {
            messageSink.error(dependencies.location, SCHEMA_OBJECT_REQUIRED.create("dependencies"))
            return null
        }
        val dependencyMap = dependencies.propertyLookup.mapValues { (key, value) -> parseSingleDependency(key, value) }
        return DependenciesValidator(dependencyMap)
    }

    /**
     * Parses the `dependencies` entry for [key]: a [KsonList] of property names produces a
     * [DependencyValidatorArray]; any other value is read as a sub-schema and wrapped in a
     * [DependencyValidatorSchema].
     */
    private fun parseSingleDependency(key: String, value: KsonValue): DependencyValidator {
        if (value is KsonList) {
            val dependencyArrayEntries = mutableSetOf<KsonString>()
            for (element in value.elements) {
                if (element is KsonString) {
                    dependencyArrayEntries.add(element)
                } else {
                    messageSink.error(element.location, SCHEMA_DEPENDENCIES_ARRAY_STRING_REQUIRED.create())
                }
            }
            return DependencyValidatorArray(dependencyArrayEntries)
        }
        return DependencyValidatorSchema(subschema("dependencies", key))
    }

    private fun parseAdditionalItemsValidator(tupleLength: Int): AdditionalItemsValidator? {
        return schemaProperties["additionalItems"]?.let { additionalItems ->
            when (additionalItems) {
                is KsonBoolean -> AdditionalItemsBooleanValidator(additionalItems.value, tupleLength)
                else -> AdditionalItemsSchemaValidator(subschema("additionalItems"))
            }
        }
    }

    /** Reports an `$id` that isn't a string, as JSON Schema requires it to be one */
    private fun reportNonStringId() {
        val idValue = schemaProperties[$$"$id"] ?: return
        if (idValue !is KsonString) {
            messageSink.error(idValue.location, SCHEMA_STRING_REQUIRED.create($$"$id"))
        }
    }
}

/** Adds [element] to the receiver only when it is non-null. */
private fun <T : Any> MutableCollection<T>.addIfNotNull(element: T?) {
    if (element != null) add(element)
}
