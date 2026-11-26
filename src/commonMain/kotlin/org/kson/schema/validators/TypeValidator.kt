package org.kson.schema.validators

import org.kson.parser.LoggedMessage
import org.kson.parser.messages.MessageType
import org.kson.schema.asSchemaInteger
import org.kson.value.*

/**
 * Json Schema `type:` validator
 */
internal class TypeValidator(private val allowedTypes: List<String>, private val propertyName: String? = null) : SchemaAssertion {
  constructor(type: String, propertyName: String? = null) : this(listOf(type), propertyName)

  override val whenUnfinished = WhenUnfinished.VERDICT

  override fun failures(value: KsonValue): List<LoggedMessage> {
    val nodeType = typeOf(value)

    // if our node is an integer, this type is valid if the more-general "number" is an allowedType
    val integerAcceptedAsNumber = nodeType == "integer" && allowedTypes.contains("number")
    // embed blocks are strings, but also validate as objects so schemas can constrain their tag/content
    val embedAcceptedAsObject = value is EmbedBlock && allowedTypes.contains("object")
    if (!allowedTypes.contains(nodeType) && !integerAcceptedAsNumber && !embedAcceptedAsObject) {
      return listOf(
        LoggedMessage(
          value.location,
          MessageType.SCHEMA_VALUE_TYPE_MISMATCH.create(propertyName ?: "", allowedTypes.joinToString(), nodeType)
        )
      )
    }

    return emptyList()
  }

  private fun typeOf(value: KsonValue): String = when (value) {
    is KsonBoolean -> "boolean"
    is KsonNull -> "null"
    is KsonNumber -> {
      if (asSchemaInteger(value) != null) {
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
}
