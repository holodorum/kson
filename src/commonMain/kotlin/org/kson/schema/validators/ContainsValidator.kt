package org.kson.schema.validators

import org.kson.schema.JsonSchema

internal class ContainsValidator(internal val containsSchema: JsonSchema) : SchemaApplicator
