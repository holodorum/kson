package org.kson.schema

import org.kson.schema.keywords.*
import org.kson.schema.keywords.Enum
import org.kson.schema.readers.*
import org.kson.uri.UriReference

internal object Draft202012 : Draft() {
    override val keywords: Map<String, ValueReader<Keyword>> = mapOf(
        $$"$ref" to reference.into(::Ref),
        $$"$id" to string.into(::Id),
        "title" to string.into(::Title),
        "description" to stringOrEmbedBlock.into(::Description),
        $$"$comment" to stringOrEmbedBlock.into(::Comment),
        "default" to any.into(::Default),
        $$"$defs" to objectOf(schema).into(::Defs),
        "type" to typeNames.into(::Type),
        "minimum" to number.into(::Minimum),
        "maximum" to number.into(::Maximum),
        "multipleOf" to number.into(::MultipleOf),
        "exclusiveMinimum" to number.into(::ExclusiveMinimum),
        "exclusiveMaximum" to number.into(::ExclusiveMaximum),
        "minLength" to integer.into(::MinLength),
        "maxLength" to integer.into(::MaxLength),
        "pattern" to regex.into(::Pattern),
        "enum" to list(any).into(::Enum),
        "prefixItems" to list(schemaOrError).into(::PrefixItems),
        "items" to schema.into(::Items),
        "contains" to schema.into(::Contains),
        "minItems" to integer.into(::MinItems),
        "maxItems" to integer.into(::MaxItems),
        "uniqueItems" to boolean.into(::UniqueItems),
        "properties" to objectOf(schemaOrError).into(::Properties),
        "patternProperties" to objectEntries(regex, schemaOrError).into(::PatternProperties),
        "additionalProperties" to schema.into(::AdditionalProperties),
        "required" to requiredNames.into(::Required),
        "minProperties" to integer.into(::MinProperties),
        "maxProperties" to integer.into(::MaxProperties),
        "const" to any.into(::Const),
        "allOf" to list(schema).into(::AllOf),
        "anyOf" to list(schema).into(::AnyOf),
        "oneOf" to list(schema).into(::OneOf),
        "not" to schema.into(::Not),
        "if" to schema.into(::If),
        "then" to schema.into(::Then),
        "else" to schema.into(::Else),
        "dependencies" to dependencies.into(::Dependencies),
        "dependentSchemas" to objectOf(schema).into(::DependentSchemas),
        "dependentRequired" to dependentNames.into(::DependentRequired),
        "propertyNames" to schema.into(::PropertyNames),
    )

    override val uri: UriReference = UriReference.parse("https://json-schema.org/draft/2020-12/schema")

    override val metaSchemas: List<SchemaDocument> = emptyList()
}
