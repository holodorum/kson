package org.kson.schema

import org.kson.parser.Location

/**
 * A region of a document where more input may still go, such as a scalar being typed.  More input there may still
 * change each value the region lies in.
 *
 * @param location where the region is
 */
internal class AuthoringRegion(val location: Location) {
    /** Whether more input here may still change the value at [valueLocation] */
    fun mayChange(valueLocation: Location): Boolean = location in valueLocation
}
