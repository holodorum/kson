package org.kson.schema.validators

import org.kson.schema.JsonSchema

internal class AllOfValidator(val allOf: List<JsonSchema>) : SchemaApplicator
