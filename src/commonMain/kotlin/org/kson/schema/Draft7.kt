package org.kson.schema

import org.kson.parser.messages.MessageType.*
import org.kson.schema.keywords.*
import org.kson.schema.keywords.Enum
import org.kson.uri.UriReference
import org.kson.value.*

/** JSON Schema Draft 7 */
internal object Draft7 : Draft {
    /**
     * The readers of Draft 7's keywords.  Their order matters three ways: it is the order of a schema's
     * [keywords][JsonSchema.keywords] and so, `type` aside, the order in which validation applies them; it is the
     * order in which the errors in a schema are reported; and a reader may use the keywords read before it.
     */
    private val readers: List<KeywordReader> = listOf(
        KeywordReader(::readRef),
        KeywordReader(::reportNonStringId),
        KeywordReader(::readTitle),
        stringOrEmbedBlock("description", ::Description),
        stringOrEmbedBlock($$"$comment", ::Comment),
        KeywordReader { reading -> listOfNotNull(reading["default"]?.let(::Default)) },
        schemaMap("definitions") { schemas -> Defs(schemas.mapKeys { (name, _) -> name.value }) },
        KeywordReader(::readType),
        number("minimum", ::Minimum),
        number("maximum", ::Maximum),
        number("multipleOf", ::MultipleOf),
        number("exclusiveMinimum", ::ExclusiveMinimum),
        number("exclusiveMaximum", ::ExclusiveMaximum),
        integer("minLength", ::MinLength),
        integer("maxLength", ::MaxLength),
        KeywordReader(::readPattern),
        KeywordReader(::readEnum),
        schemaHolder(::readItems, ::itemsPaths),
        schema("contains") { Contains(it) },
        integer("minItems", ::MinItems),
        integer("maxItems", ::MaxItems),
        KeywordReader(::readUniqueItems),
        schemaMap("properties", ::Properties),
        schemaHolder(::readPatternProperties) { schemasByName(it, "patternProperties") },
        schema("additionalProperties", ::additionalProperties),
        KeywordReader(::readRequired),
        integer("minProperties", ::MinProperties),
        integer("maxProperties", ::MaxProperties),
        KeywordReader { reading -> listOfNotNull(reading["const"]?.let(::Const)) },
        schemaList("allOf", ::AllOf),
        schemaList("anyOf", ::AnyOf),
        schemaList("oneOf", ::OneOf),
        schema("not") { Not(it) },
        schemaHolder(::readIf) { schemaAt(it, "if") + schemaAt(it, "then") + schemaAt(it, "else") },
        schemaHolder(::readDependencies, ::dependenciesPaths),
        schema("propertyNames") { PropertyNames(it) },
    )

    /** A string `$ref` alone, as Draft 7 ignores the keywords beside it, or else all the properties of [schema] */
    override fun keywordsOf(schema: KsonValue): Map<String, KsonValue> {
        val properties = (schema as? KsonObject)?.propertyLookup.orEmpty()
        val ref = properties[$$"$ref"]
        return if (ref is KsonString) mapOf($$"$ref" to ref) else properties
    }

    /**
     * The keywords of the properties beside a string `$ref` are the schema's [JsonSchema.keywordsBesideRef], read
     * only when something asks for them, and what is wrong with them is not among the schema's errors.
     */
    override fun read(
        place: SchemaPlace,
        schemaObject: KsonObject,
        baseUri: UriReference,
        indexedDocuments: IndexedSchemaDocuments
    ): JsonObjectSchema {
        val properties = keywordsOf(schemaObject)
        val reading = SchemaReading(place, schemaObject, properties, baseUri, indexedDocuments)
        reading.read(readers)
        val keywordsBesideRef = if (properties.size == schemaObject.propertyLookup.size) {
            lazyOf(emptyList())
        } else {
            lazy {
                val propertiesBesideRef = schemaObject.propertyLookup - properties.keys
                SchemaReading(place, schemaObject, propertiesBesideRef, baseUri, indexedDocuments).read(readers)
            }
        }
        return reading.schema(keywordsBesideRef)
    }

    override fun subschemaPaths(schema: KsonValue): List<List<String>> {
        val properties = keywordsOf(schema)
        return readers.flatMap { it.subschemaPaths(properties) }
    }

    /** Reads [name], whose value must be a number */
    private fun number(name: String, keyword: (Double) -> Keyword) = KeywordReader { reading ->
        when (val value = reading[name]) {
            null -> emptyList()
            is KsonNumber -> listOf(keyword(value.value.asDouble))
            else -> {
                reading.error(value.location, SCHEMA_NUMBER_REQUIRED.create(name))
                emptyList()
            }
        }
    }

    /** Reads [name], whose value must be an integer.  A number that is no integer gives no keyword and no error. */
    private fun integer(name: String, keyword: (Long) -> Keyword) = KeywordReader { reading ->
        when (val value = reading[name]) {
            null -> emptyList()
            is KsonNumber -> listOfNotNull(asSchemaInteger(value)?.let(keyword))
            else -> {
                reading.error(value.location, SCHEMA_INTEGER_REQUIRED.create(name))
                emptyList()
            }
        }
    }

    /** A reader that reads with [read] and whose subschemas are at [paths] */
    private fun schemaHolder(
        read: (SchemaReading) -> List<Keyword>,
        paths: (Map<String, KsonValue>) -> List<List<String>>
    ) = object : KeywordReader {
        override fun read(reading: SchemaReading) = read(reading)
        override fun subschemaPaths(properties: Map<String, KsonValue>) = paths(properties)
    }

    /** Reads [name], whose value is a schema.  [keyword] may use what the reading has read before it. */
    private fun schema(name: String, keyword: SchemaReading.(JsonSchema) -> Keyword) = schemaHolder(
        { reading -> if (name in reading) listOf(reading.keyword(reading.subschema(name))) else emptyList() },
        { schemaAt(it, name) }
    )

    /** Reads [name], whose value must be an object of schemas */
    private fun schemaMap(name: String, keyword: (Map<KsonString, JsonSchema>) -> Keyword) = schemaHolder(
        { reading ->
            when (val value = reading[name]) {
                null -> emptyList()
                is KsonObject -> listOf(keyword(value.propertyMap.entries.associate { (token, property) ->
                    property.propName to reading.subschema(name, token)
                }))
                else -> {
                    reading.error(value.location, SCHEMA_OBJECT_REQUIRED.create(name))
                    emptyList()
                }
            }
        },
        { schemasByName(it, name) }
    )

    /** Reads [name], whose value must be a list of schemas */
    private fun schemaList(name: String, keyword: (List<JsonSchema>) -> Keyword) = schemaHolder(
        { reading ->
            when (val value = reading[name]) {
                null -> emptyList()
                is KsonList -> listOf(keyword(value.elements.indices.map { reading.subschema(name, it.toString()) }))
                else -> {
                    reading.error(value.location, SCHEMA_ARRAY_REQUIRED.create(name))
                    emptyList()
                }
            }
        },
        { schemasInList(it, name) }
    )

    /** Reads [name], whose value must be a string or an embed block */
    private fun stringOrEmbedBlock(name: String, keyword: (String) -> Keyword) = KeywordReader { reading ->
        when (val value = reading[name]) {
            null -> emptyList()
            is KsonString -> listOf(keyword(value.value))
            is EmbedBlock -> listOf(keyword(value.embedContent.value))
            else -> {
                reading.error(value.location, SCHEMA_STRING_OR_EMBED_BLOCK_REQUIRED.create(name))
                emptyList()
            }
        }
    }

    /** `$ref` must be a string, which then is the only property that applies ([keywordsOf]) */
    private fun readRef(reading: SchemaReading): List<Keyword> {
        val ref = reading[$$"$ref"] ?: return emptyList()
        if (ref !is KsonString) {
            reading.error(ref.location, SCHEMA_STRING_REQUIRED.create($$"$ref"))
            return emptyList()
        }
        return listOf(reading.ref(ref))
    }

    /** `$id` gives no keyword: the index has read it already.  One that is no string is an error. */
    private fun reportNonStringId(reading: SchemaReading): List<Keyword> {
        val id = reading[$$"$id"]
        if (id != null && id !is KsonString) reading.error(id.location, SCHEMA_STRING_REQUIRED.create($$"$id"))
        return emptyList()
    }

    private fun readTitle(reading: SchemaReading): List<Keyword> {
        val title = reading["title"] ?: return emptyList()
        if (title !is KsonString) {
            reading.error(title.location, SCHEMA_STRING_REQUIRED.create("title"))
            return emptyList()
        }
        return listOf(Title(title.value))
    }

    /** `type` is one type name or a list of them.  An entry of the list that is no string is left out. */
    private fun readType(reading: SchemaReading): List<Keyword> {
        return when (val type = reading["type"]) {
            null -> emptyList()
            is KsonString -> listOf(Type(listOf(type.value)))
            is KsonList -> listOf(Type(type.elements.mapNotNull { element ->
                if (element !is KsonString) reading.error(element.location, SCHEMA_TYPE_ARRAY_ENTRY_ERROR.create())
                (element as? KsonString)?.value
            }))
            else -> {
                reading.error(type.location, SCHEMA_TYPE_TYPE_ERROR.create())
                emptyList()
            }
        }
    }

    private fun readPattern(reading: SchemaReading): List<Keyword> {
        val pattern = reading["pattern"] ?: return emptyList()
        if (pattern !is KsonString) {
            reading.error(pattern.location, SCHEMA_STRING_REQUIRED.create("pattern"))
            return emptyList()
        }
        val regex = runCatching { Regex(pattern.value) }
            .onFailure { reading.error(pattern.location, SCHEMA_INVALID_REGEX.create("pattern", pattern.value)) }
            .getOrNull()
        return listOfNotNull(regex?.let(::Pattern))
    }

    private fun readEnum(reading: SchemaReading): List<Keyword> {
        val enum = reading["enum"] ?: return emptyList()
        if (enum !is KsonList) {
            reading.error(enum.location, SCHEMA_ARRAY_REQUIRED.create("enum"))
            return emptyList()
        }
        return listOf(Enum(enum))
    }

    /**
     * An `items` list gives the schemas for the leading items, and `additionalItems` the schema for the items after
     * them.  An `items` schema is for every item, and `additionalItems` beside it applies to nothing.  Without
     * `items`, `additionalItems` is not read.
     */
    private fun readItems(reading: SchemaReading): List<Keyword> {
        val itemsValue = reading["items"] ?: return emptyList()
        if (itemsValue is KsonList) {
            val prefixItems = PrefixItems(itemsValue.elements.indices.map { reading.subschema("items", it.toString()) })
            val items = if ("additionalItems" !in reading) null else {
                Items(reading.subschema("additionalItems"), prefixItems)
            }
            return listOfNotNull(prefixItems, items)
        }
        val itemsSchema = reading.subschema("items")
        // read for its errors only, and not beside an `items` value that is no schema
        if (!itemsSchema.isNoSchema && "additionalItems" in reading) reading.subschema("additionalItems")
        return listOf(Items(itemsSchema, prefixItems = null))
    }

    private fun readUniqueItems(reading: SchemaReading): List<Keyword> {
        val uniqueItems = reading["uniqueItems"] ?: return emptyList()
        if (uniqueItems !is KsonBoolean) {
            reading.error(uniqueItems.location, SCHEMA_BOOLEAN_REQUIRED.create("uniqueItems"))
            return emptyList()
        }
        return listOf(UniqueItems(uniqueItems.value))
    }

    /** A pattern that is no regex is an error, and its schema is not read */
    private fun readPatternProperties(reading: SchemaReading): List<Keyword> {
        val patternProperties = reading["patternProperties"] ?: return emptyList()
        if (patternProperties !is KsonObject) {
            reading.error(patternProperties.location, SCHEMA_OBJECT_REQUIRED.create("patternProperties"))
            return emptyList()
        }
        val byPattern = mutableListOf<Pair<Regex, JsonSchema>>()
        for ((pattern, property) in patternProperties.propertyMap.entries) {
            runCatching { Regex(pattern) }
                .onSuccess { regex -> byPattern.add(regex to reading.subschema("patternProperties", pattern)) }
                .onFailure {
                    reading.error(property.propName.location, SCHEMA_INVALID_REGEX.create("patternProperties", pattern))
                }
        }
        return listOf(PatternProperties(byPattern))
    }

    /**
     * `additionalProperties` is given the `properties` and `patternProperties` read before it, which decide the
     * properties it applies to.  It is also given the `title`: `additionalProperties: false` names the title in
     * its error.
     */
    private fun additionalProperties(reading: SchemaReading, schema: JsonSchema) = AdditionalProperties(
        schema,
        reading.keywords.keyword<Properties>(),
        reading.keywords.keyword<PatternProperties>(),
        reading.keywords.keyword<Title>()?.value
    )

    /** An entry of `required` that is no string is left out */
    private fun readRequired(reading: SchemaReading): List<Keyword> {
        val required = reading["required"] ?: return emptyList()
        if (required !is KsonList) {
            reading.error(required.location, SCHEMA_ARRAY_REQUIRED.create("required"))
            return emptyList()
        }
        return listOf(Required(required.elements.mapNotNull { element ->
            if (element !is KsonString) {
                reading.error(element.location, SCHEMA_STRING_ARRAY_ENTRY_ERROR.create("required"))
            }
            element as? KsonString
        }))
    }

    /** `then` and `else` are read with their `if`.  Without an `if` they are not read. */
    private fun readIf(reading: SchemaReading): List<Keyword> {
        if ("if" !in reading) return emptyList()
        val condition = reading.subschema("if")
        val then = if ("then" in reading) reading.subschema("then") else null
        val `else` = if ("else" in reading) reading.subschema("else") else null
        return listOf(If(condition, then, `else`))
    }

    /**
     * Each entry of `dependencies` is a list of property names or a schema.  The schemas become
     * [DependentSchemas] and the lists [DependentRequired].
     */
    private fun readDependencies(reading: SchemaReading): List<Keyword> {
        val dependencies = reading["dependencies"] ?: return emptyList()
        if (dependencies !is KsonObject) {
            reading.error(dependencies.location, SCHEMA_OBJECT_REQUIRED.create("dependencies"))
            return emptyList()
        }
        val dependentSchemas = mutableMapOf<String, JsonSchema>()
        val dependentRequired = mutableMapOf<String, Set<KsonString>>()
        dependencies.propertyLookup.forEach { (name, value) ->
            if (value is KsonList) {
                dependentRequired[name] = requiredDependencies(value, reading)
            } else {
                dependentSchemas[name] = reading.subschema("dependencies", name)
            }
        }
        return listOf(DependentSchemas(dependentSchemas), DependentRequired(dependentRequired))
    }

    /** The property names in [names], the list form of a `dependencies` entry.  One that is no string is left out. */
    private fun requiredDependencies(names: KsonList, reading: SchemaReading): Set<KsonString> =
        names.elements.mapNotNullTo(mutableSetOf()) { element ->
            if (element !is KsonString) {
                reading.error(element.location, SCHEMA_DEPENDENCIES_ARRAY_STRING_REQUIRED.create())
            }
            element as? KsonString
        }
}

/** The path to the value of the property [name] among [properties], if there is one */
private fun schemaAt(properties: Map<String, KsonValue>, name: String): List<List<String>> =
    if (name in properties) listOf(listOf(name)) else emptyList()

/** The paths to the values of the object that is the value of the property [name] among [properties] */
private fun schemasByName(properties: Map<String, KsonValue>, name: String): List<List<String>> =
    (properties[name] as? KsonObject)?.propertyLookup.orEmpty().keys.map { listOf(name, it) }

/** The paths to the elements of the list that is the value of the property [name] among [properties] */
private fun schemasInList(properties: Map<String, KsonValue>, name: String): List<List<String>> =
    (properties[name] as? KsonList)?.elements.orEmpty().indices.map { listOf(name, it.toString()) }

/** The schemas of `items`, one or a list, and the one of `additionalItems`, which is a schema even without `items` */
private fun itemsPaths(properties: Map<String, KsonValue>): List<List<String>> {
    val items = if (properties["items"] is KsonList) {
        schemasInList(properties, "items")
    } else {
        schemaAt(properties, "items")
    }
    return items + schemaAt(properties, "additionalItems")
}

/** The entries of `dependencies` that are no list of property names */
private fun dependenciesPaths(properties: Map<String, KsonValue>): List<List<String>> =
    (properties["dependencies"] as? KsonObject)?.propertyLookup.orEmpty()
        .filterValues { it !is KsonList }.keys.map { listOf("dependencies", it) }
