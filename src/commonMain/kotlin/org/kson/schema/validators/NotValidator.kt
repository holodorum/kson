package org.kson.schema.validators

import org.kson.schema.JsonSchema

internal class NotValidator(internal val notSchema: JsonSchema) : SchemaApplicator
