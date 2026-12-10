package org.kson.schema.keywords

import org.kson.validation.SourceContext
import org.kson.parser.MessageSink
import org.kson.parser.messages.MessageType
import org.kson.schema.asSchemaInteger
import org.kson.value.*

/** The `type` keyword: the instance must be of one of its [allowedTypes] */
internal class Type(val allowedTypes: List<String>) : Assertion {
  override fun validate(ksonValue: KsonValue, messageSink: MessageSink, sourceContext: SourceContext) {
    validate(ksonValue, messageSink, propertyName = null)
  }

  /**
   * Validates whether the given [ksonValue] is valid according to this [Type].
   * If [ksonValue] is invalid, validation errors are written to [messageSink] and this method returns false.
   * [propertyName] is the name of the property that [ksonValue] is the value of, if any, and the error message
   * includes it.
   *
   * @return true if [ksonValue] is valid, [false otherwise]
   */
  internal fun validate(ksonValue: KsonValue, messageSink: MessageSink, propertyName: String?): Boolean {
    val nodeType = when (ksonValue) {
      is KsonBoolean -> "boolean"
      is KsonNull -> "null"
      is KsonNumber -> {
        if (asSchemaInteger(ksonValue) != null) {
          "integer"
        } else {
          "number"
        }
      }
      is KsonString -> "string"
      is KsonList -> "array"
      is KsonObject -> "object"
      is EmbedBlock -> "string"
    }

    // if our node is an integer, this type is valid if the more-general "number" is an allowedType
    val integerAcceptedAsNumber = nodeType == "integer" && allowedTypes.contains("number")
    // embed blocks are strings, but also validate as objects so schemas can constrain their tag/content
    val embedAcceptedAsObject = ksonValue is EmbedBlock && allowedTypes.contains("object")
    if (!allowedTypes.contains(nodeType) && !integerAcceptedAsNumber && !embedAcceptedAsObject) {
      messageSink.error(ksonValue.location, MessageType.SCHEMA_VALUE_TYPE_MISMATCH.create(propertyName ?: "", allowedTypes.joinToString(), nodeType))
      return false
    }

    return true
  }
}
