package org.kson

/**
 * A `shape` that is a circle, a square or a tri: closed branches, each pinning `kind`.  [union] holds them
 * directly, [nestedUnion] one union further down.
 */
internal object ShapeSchemas {
    private const val branches = $$"""[{ "$ref": "#/$defs/circle" }, { "$ref": "#/$defs/square" }, { "$ref": "#/$defs/tri" }]"""

    private const val definitions = $$"""
        "$defs": {
          "base": { "properties": { "kind": { "type": "string" } } },
          "circle": {
            "title": "Circle", "description": "round",
            "type": "object", "additionalProperties": false, "required": ["kind", "radius"],
            "properties": {
              "kind": { "const": "circle", "description": "circle kind" },
              "radius": { "type": "number", "description": "Radius in mm" }
            }
          },
          "square": {
            "title": "Square", "description": "boxy",
            "type": "object", "additionalProperties": false, "required": ["kind", "side"],
            "properties": {
              "kind": { "const": "square", "description": "square kind" },
              "side": { "type": "number", "description": "Side in mm" }
            }
          },
          "tri": {
            "title": "Tri", "description": "pointy",
            "type": "object", "additionalProperties": false, "required": ["kind", "base"],
            "properties": {
              "kind": { "const": "tri", "description": "tri kind" },
              "base": { "type": "number", "description": "Base in mm" }
            }
          }
        }
    """

    const val union = $$"""
        {
          "type": "object",
          "properties": { "shape": { "oneOf": $$branches } },
          $$definitions
        }
    """

    const val nestedUnion = $$"""
        {
          "type": "object",
          "properties": {
            "shape": { "anyOf": [{ "allOf": [{ "$ref": "#/$defs/base" }, { "oneOf": $$branches }] }] }
          },
          $$definitions
        }
    """

    const val openCircle = """
        {
          "properties": {
            "kind": { "const": "circle" },
            "radius": { "type": "number", "description": "Radius in mm" }
          }
        }
    """

    const val openSquare = """
        {
          "properties": {
            "kind": { "const": "square" },
            "side": { "type": "number", "description": "Side in mm" }
          }
        }
    """

    const val closedCircle = """
        {
          "additionalProperties": false,
          "properties": {
            "kind": { "const": "circle" },
            "radius": { "type": "number", "description": "Radius in mm" }
          }
        }
    """

    const val closedSquare = """
        {
          "additionalProperties": false,
          "properties": {
            "kind": { "const": "square" },
            "side": { "type": "number", "description": "Side in mm" }
          }
        }
    """

    /** An `anyOf` branch pinning nothing and open to anything, that also declares a `note`. */
    const val catchAll = """{ "properties": { "note": { "type": "string", "description": "A free note" } } }"""

    /** Unions where `kind: circel` rules out `circle` and `square`, and the branch that leaves rejects the document too. */
    val rejectingBesidePinnedBranches = mapOf(
        "a null branch" to """{ "anyOf": [$openCircle, $openSquare, { "type": "null" }] }""",
        "a string branch" to """{ "oneOf": [{ "type": "string" }, $openCircle, $openSquare] }""",
        "a closed branch" to """
            {
              "oneOf": [
                $closedCircle,
                $closedSquare,
                { "additionalProperties": false, "properties": { "note": { "type": "string" } } }
              ]
            }
        """,
        "a null branch inside an outer union" to """
            { "oneOf": [{ "type": "string" }, { "anyOf": [$openCircle, $openSquare, { "type": "null" }] }] }
        """
    )
}
