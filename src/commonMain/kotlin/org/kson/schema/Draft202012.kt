package org.kson.schema

import org.kson.schema.keywords.*
import org.kson.schema.keywords.Enum
import org.kson.schema.readers.*
import org.kson.uri.UriReference

internal object Draft202012 : Draft() {
    override val keywords: Map<String, KeywordReader> = mapOf(
        "title" to string(::Title),
        "description" to stringOrEmbedBlock(::Description),
        $$"$comment" to stringOrEmbedBlock(::Comment),
        "default" to anyValue(::Default),
        $$"$defs" to schemaMap(::Defs),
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
        "prefixItems" to PrefixItemsReader,
        "items" to schema(::Items),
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
        "dependentSchemas" to schemaMap(::DependentSchemas),
        "dependentRequired" to DependentRequiredReader,
        "propertyNames" to schema(::PropertyNames),
    )

    override val uri: UriReference = UriReference.parse("https://json-schema.org/draft/2020-12/schema")

    override val metaSchemas: List<SchemaDocument> = emptyList()
}
