package org.kson.schema.validators

import org.kson.schema.JsonSchema

internal class IfValidator(internal val ifSchema: JsonSchema, internal val thenSchema: JsonSchema?, internal val elseSchema: JsonSchema?) :
    SchemaApplicator
