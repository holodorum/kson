package org.kson.schema

import org.kson.schema.keywords.*
import org.kson.schema.keywords.Enum
import org.kson.schema.readers.*
import org.kson.uri.UriReference
import org.kson.value.KsonString
import org.kson.value.KsonValue

internal object Draft7 : Draft() {
    override val keywords: Map<String, KeywordReader> = mapOf(
        "title" to string(::Title),
        "description" to stringOrEmbedBlock(::Description),
        $$"$comment" to stringOrEmbedBlock(::Comment),
        "default" to anyValue(::Default),
        "definitions" to schemaMap(::Defs),
        "type" to TypeReader,
        "minimum" to number(::Minimum),
        "maximum" to number(::Maximum),
        "multipleOf" to number(::MultipleOf),
        "exclusiveMinimum" to number(::ExclusiveMinimum),
        "exclusiveMaximum" to number(::ExclusiveMaximum),
        "minLength" to integer(::MinLength),
        "maxLength" to integer(::MaxLength),
        "pattern" to PatternReader,
        "enum" to list(::Enum),
        "items" to SchemaOrPrefixItemsReader,
        "additionalItems" to schema(::AdditionalItems),
        "contains" to schema(::Contains),
        "minItems" to integer(::MinItems),
        "maxItems" to integer(::MaxItems),
        "uniqueItems" to boolean(::UniqueItems),
        "properties" to PropertiesReader,
        "patternProperties" to PatternPropertiesReader,
        "additionalProperties" to schema(::AdditionalProperties),
        "required" to RequiredReader,
        "minProperties" to integer(::MinProperties),
        "maxProperties" to integer(::MaxProperties),
        "const" to anyValue(::Const),
        "allOf" to schemaList(::AllOf),
        "anyOf" to schemaList(::AnyOf),
        "oneOf" to schemaList(::OneOf),
        "not" to schema(::Not),
        "if" to schema(::If),
        "then" to schema(::Then),
        "else" to schema(::Else),
        "dependencies" to DependenciesReader,
        "propertyNames" to schema(::PropertyNames),
    )

    override val uri: UriReference = UriReference.parse(KsonDraft7MetaSchema.ID)

    override val metaSchemas: List<SchemaDocument> = listOf(SchemaDocument(KsonDraft7MetaSchema.value, uri))

    /** Draft 7 ignores the keywords beside a `$ref` */
    override fun propertiesThatApply(properties: Map<String, KsonValue>): Map<String, KsonValue> {
        val ref = properties[$$"$ref"]
        return if (ref is KsonString) mapOf($$"$ref" to ref) else properties
    }
}
